package dev.avery.muon

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request

// Finished-cache size does not bound simultaneous encoded bodies or native decode/scale work.
// Acquire before disk/HTTP bytes, retain through decode/publication/write, cancel queued requests.
private val artworkLoads = Semaphore(2)

internal const val ARTWORK_MEMORY_BYTES = 12 * 1024 * 1024
private const val ARTWORK_MEMORY_ENTRY_FLOOR = 32 * 1024

/**
 * A bitmap-byte LRU alone can retain millions of tiny images' URL/identity keys, so their UTF-16 payload,
 * a conservative allowance and a per-entry floor are charged too. Never recycle a bitmap on eviction: a
 * visible/crossfading component may still hold it, including a value shared by several keys.
 */
internal fun artworkMemoryCache(maxBytes: Int = ARTWORK_MEMORY_BYTES): LruCache<ArtworkMemoryKey, Bitmap> {
    require(maxBytes in 1..ARTWORK_MEMORY_BYTES)
    return object : LruCache<ArtworkMemoryKey, Bitmap>(maxBytes) {
        override fun sizeOf(key: ArtworkMemoryKey, value: Bitmap): Int {
            val weight = maxOf(value.byteCount, value.allocationByteCount).toLong() +
                key.url.length.toLong() * 2 + (key.identity?.length ?: 0).toLong() * 2 + 128
            // An over-budget value need only cost budget+1. Avoid overflowing LruCache's Int
            // accounting when it adds this weight to the existing (at most budget) contents.
            return weight.coerceAtLeast(ARTWORK_MEMORY_ENTRY_FLOOR.toLong()).coerceAtMost(maxBytes.toLong() + 1).toInt()
        }
    }
}

private val artCache = artworkMemoryCache()

/**
 * Pixels along the shorter side. A few steps keep the memory cache from holding a copy for every pixel a
 * layout might measure. The largest is the server's own medium picture.
 */
internal val ARTWORK_SIZES = intArrayOf(64, 128, 192, 256, 384, 512, 768, 1024)

/**
 * At or above this size the server's own bytes are kept on disk; below it, the smaller decode, so a list's
 * pictures do not each cost the full cover.
 */
internal const val ARTWORK_ORIGINAL_SIZE = 1024

/** [px] is the drawn shorter side; 0 until it is measured. */
internal fun artworkSize(px: Int): Int =
    if (px <= 0) 0 else ARTWORK_SIZES.firstOrNull { it >= px } ?: ARTWORK_SIZES.last()

/**
 * A power of two that leaves the shorter side at least [target] pixels, so the final scale down is at most
 * a halving and stays sharp. A picture far longer than it is wide is subsampled further, to bound its long
 * side by [ARTWORK_MAX_SIDE].
 */
internal fun artworkSampleSize(width: Int, height: Int, target: Int): Int {
    val shorter = minOf(width, height)
    val longer = maxOf(width, height)
    var sample = 1
    while (shorter / (sample * 2) >= target) sample *= 2
    while (longer / sample > ARTWORK_MAX_SIDE) sample *= 2
    return sample
}

internal const val ARTWORK_MAX_SIDE = 2048

private fun decodeArtwork(bytes: ByteArray, target: Int): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = artworkSampleSize(options.outWidth, options.outHeight, target)
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    // Filtered, to keep edges clean where a list row draws it.
    val shorter = minOf(decoded.width, decoded.height)
    if (shorter <= target) return decoded
    val scale = target.toFloat() / shorter
    val scaled = Bitmap.createScaledBitmap(decoded,
        (decoded.width * scale).roundToInt().coerceAtLeast(1), (decoded.height * scale).roundToInt().coerceAtLeast(1), true)
    if (scaled !== decoded) decoded.recycle()
    return scaled
}

private fun encodeArtwork(art: Bitmap): ByteArray = ByteArrayOutputStream().use { out ->
    art.compress(if (art.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, out)
    out.toByteArray()
}

/** The mini player's size, so it is usually already in memory. */
private const val MINI_PLAYER_ARTWORK_SIZE = 128

internal suspend fun artworkBitmap(context: android.content.Context, request: ArtworkRequest): Bitmap? =
    ArtworkIdentities.ifCurrent(request) { artCache.get(request.memoryKey(MINI_PLAYER_ARTWORK_SIZE)) }
        ?: fetchArtwork(request, MINI_PLAYER_ARTWORK_SIZE, ArtworkStore.disk(context))

private class LoadedArtwork(val bitmap: Bitmap, val size: Int)

private fun cachedArtwork(request: ArtworkRequest): LoadedArtwork? {
    for (i in ARTWORK_SIZES.indices.reversed()) {
        val size = ARTWORK_SIZES[i]
        artCache.get(request.memoryKey(size))?.let { return LoadedArtwork(it, size) }
    }
    return null
}

/**
 * The caller checks memory first. Only a picture that decodes is stored, so a broken response is never
 * kept to be served again; a stored file that no longer decodes is fetched afresh and replaced.
 */
private suspend fun fetchArtwork(request: ArtworkRequest, size: Int, disk: ArtworkDiskCache): Bitmap? = artworkLoads.withPermit {
    withContext(Dispatchers.IO) {
        val url = request.url
        val key = request.memoryKey(size)
        val identity = request.identity
        val diskKey = if (size >= ARTWORK_ORIGINAL_SIZE) url else "$url#$size"
        fun keep(art: Bitmap): Bitmap? = ArtworkIdentities.ifCurrent(request) { artCache.put(key, art); art }
        // A saved copy's own cover is read from that entry's file and nowhere else, never fetched.
        // A live song's picture never comes from a saved copy: one kept under its number may be another song's.
        savedArtRequest(url)?.let { requestId ->
            return@withContext OfflineStore.current()?.art?.forEntry(requestId)?.let { decodeArtwork(it, size) }?.let(::keep)
        }
        if (url.startsWith("$SAVED_ART_SCHEME:")) return@withContext null
        if (identity != null) disk.read(diskKey, identity)?.let { decodeArtwork(it, size) }?.let { art ->
            return@withContext keep(art)
        }
        try {
            val bytes = Transport.metadataClient.newCall(Request.Builder().url(url).build()).readCancellable { response ->
                if (!response.isSuccessful) return@readCancellable null
                val body = response.body ?: return@readCancellable null
                val source = body.source()
                if (source.request(4 * 1024 * 1024 + 1L)) return@readCancellable null
                source.readByteArray()
            } ?: return@withContext null
            decodeArtwork(bytes, size)?.let { art ->
                keep(art)?.also {
                    // A late disk write uses its captured identity, never the replacement's.
                    if (identity != null) disk.write(diskKey, identity,
                        if (size >= ARTWORK_ORIGINAL_SIZE) bytes else encodeArtwork(art))
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }
}

/** Touches files: call it off the main thread. */
internal fun forgetArtwork(disk: ArtworkDiskCache) {
    artCache.evictAll()
    disk.clear()
}

/**
 * What an [Artwork] shows, and what it is fading from. Only drawing reads it, so a picture arriving, a fade
 * or a resize redraws the cover without composing it again. Generic so its transitions test without Android.
 */
@Stable
internal class CoverFrames<T : Any> {
    /** A null picture is the placeholder. */
    class Frame<T : Any>(val art: T?)

    var shown by mutableStateOf(Frame<T>(null))
    var leaving by mutableStateOf<Frame<T>?>(null)
    var progress by mutableFloatStateOf(1f)
    /** The decoded size of [shown]; 0 for the placeholder. */
    var size = 0

    /**
     * With [fade], the frame on screen now fades out as [art] fades in, as a crossfade does. Before a fade's
     * midpoint the frame it is leaving is still the more visible one, so that one stays as the outgoing frame.
     */
    fun show(art: T?, size: Int, fade: Boolean) {
        this.size = size
        if (art === shown.art) return
        leaving = if (!fade) null else if (leaving != null && progress < 0.5f) leaving else shown
        shown = Frame(art)
        progress = if (fade) 0f else 1f
    }

    suspend fun settle(spec: AnimationSpec<Float>) {
        if (progress < 1f) animate(progress, 1f, animationSpec = spec) { value, _ -> progress = value }
        leaving = null
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Artwork(url: String?, modifier: Modifier = Modifier) {
    val request = url?.let { ArtworkIdentities.request(it) }
    val frames = remember { CoverFrames<ImageBitmap>() }
    // Seeded from the cache during composition so art already decoded draws in the same frame
    // instead of flashing the placeholder every time a row scrolls back into view. Only a picture
    // that wasn't in memory fades, from whatever was showing.
    // Unobserved: show() reads the frame on screen, and a picture arriving later must not recompose this.
    val cached = remember(request) {
        request?.let(::cachedArtwork).also {
            Snapshot.withoutReadObservation { frames.show(it?.bitmap?.asImageBitmap(), it?.size ?: 0, fade = it == null) }
        }
    }
    // Read by the load alone: measuring the cover must not compose it again.
    val side = remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val disk = remember(context) { ArtworkStore.disk(context) }
    LaunchedEffect(request) {
        val effect = this
        var fading = launch { frames.settle(motionMedium()) }
        if (request == null) return@LaunchedEffect
        snapshotFlow { artworkSize(side.intValue) }.collectLatest { size ->
            if (size == 0 || frames.size >= size) return@collectLatest
            // A picture growing into a page passes through every size on the way: only the size it
            // settles at is worth decoding.
            if (frames.size > 0) delay(ARTWORK_SETTLE_MS)
            val art = fetchArtwork(request, size, disk) ?: return@collectLatest
            // A larger copy of the same picture replaces it in place.
            val fade = frames.shown.art == null
            frames.show(art.asImageBitmap(), size, fade)
            // A fade still running would otherwise lighten a picture that replaced it without one.
            fading.cancel()
            if (fade) fading = effect.launch { frames.settle(motionMedium()) }
        }
    }
    val look = placeholderLook()
    val cookie = if (cached == null) MaterialShapes.Cookie9Sided.toShape() else null
    val ground = MaterialTheme.colorScheme.surfaceVariant
    Box(modifier.fillMaxSize().onSizeChanged { side.intValue = minOf(it.width, it.height) }.drawWithCache {
        val outline = cookieOutline(cookie)
        val note = placeholderNote()
        onDrawBehind {
            drawRect(ground)
            val progress = frames.progress
            frames.leaving?.let { drawFrame(it.art, 1f - progress, look, outline, note) }
            drawFrame(frames.shown.art, progress, look, outline, note)
        }
    })
}

private const val ARTWORK_SETTLE_MS = 150L

private fun DrawScope.drawFrame(art: ImageBitmap?, alpha: Float, look: PlaceholderLook, cookie: Outline?, note: NoteGlyph) {
    if (alpha <= 0f) return
    if (art == null) { drawCoverPlaceholder(look, cookie, note, alpha); return }
    val width = size.width.roundToInt()
    val height = size.height.roundToInt()
    val crop = centerCrop(art.width, art.height, width, height)
    drawImage(art, IntOffset(crop.left, crop.top), IntSize(crop.width, crop.height),
        dstSize = IntSize(width, height), alpha = alpha)
}

/** The part of a picture that fills the destination at one scale, centred, as `ContentScale.Crop` shows. */
internal fun centerCrop(sourceWidth: Int, sourceHeight: Int, destWidth: Int, destHeight: Int): IntRect {
    if (sourceWidth <= 0 || sourceHeight <= 0 || destWidth <= 0 || destHeight <= 0)
        return IntRect(0, 0, sourceWidth.coerceAtLeast(0), sourceHeight.coerceAtLeast(0))
    val scale = maxOf(destWidth.toFloat() / sourceWidth, destHeight.toFloat() / sourceHeight)
    val width = (destWidth / scale).roundToInt().coerceIn(1, sourceWidth)
    val height = (destHeight / scale).roundToInt().coerceIn(1, sourceHeight)
    val left = (sourceWidth - width) / 2
    val top = (sourceHeight - height) / 2
    return IntRect(left, top, left + width, top + height)
}

private class PlaceholderLook(val ground: Color, val cookie: Color, val note: Color)

@Composable
private fun placeholderLook(): PlaceholderLook {
    val colors = MaterialTheme.colorScheme
    return remember(colors) {
        val dark = colors.background.luminance() < 0.5f
        PlaceholderLook(colors.surfaceContainerHighest, colors.primary.copy(alpha = if (dark) 0.2f else 0.14f), colors.primary)
    }
}

// Each cover keeps its own shape: a material shape rewrites one shared path for every new size it outlines.
private fun CacheDrawScope.cookieOutline(shape: Shape?): Outline? {
    shape ?: return null
    val width = (size.width * PLACEHOLDER_COOKIE).roundToInt()
    val height = (size.height * PLACEHOLDER_COOKIE).roundToInt()
    return shape.createOutline(Size(width.toFloat(), height.toFloat()), layoutDirection, this)
}

// Each part fades on its own, so where they overlap a fade differs slightly from a layer's.
private fun DrawScope.drawCoverPlaceholder(look: PlaceholderLook, cookie: Outline?, note: NoteGlyph, alpha: Float) {
    drawRect(look.ground, alpha = alpha)
    if (cookie != null) centred(PLACEHOLDER_COOKIE) { drawOutline(cookie, look.cookie, alpha = alpha) }
    centred(PLACEHOLDER_NOTE) { note.draw(this, look.note, alpha) }
}

// Where `Modifier.fillMaxSize(fraction)` puts a child centred in a box.
private inline fun DrawScope.centred(fraction: Float, block: DrawScope.() -> Unit) {
    val width = (size.width * fraction).roundToInt()
    val height = (size.height * fraction).roundToInt()
    val left = ((size.width - width) / 2f).roundToInt().toFloat()
    val top = ((size.height - height) / 2f).roundToInt().toFloat()
    inset(left, top, size.width - left - width, size.height - top - height, block)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CoverPlaceholder(modifier: Modifier = Modifier) {
    val look = placeholderLook()
    val cookie = MaterialShapes.Cookie9Sided.toShape()
    Box(modifier.fillMaxSize().clearAndSetSemantics {}.drawWithCache {
        val outline = cookieOutline(cookie)
        val note = placeholderNote()
        onDrawBehind { drawCoverPlaceholder(look, outline, note, 1f) }
    })
}

private const val PLACEHOLDER_COOKIE = 0.66f
private const val PLACEHOLDER_NOTE = 0.36f

/**
 * In [NoteGlyph]'s grid units: the icon set's 2 while the note is about icon-sized, thinner on a large
 * cover, so Now Playing doesn't show a blown-up icon.
 */
internal fun placeholderNoteStroke(noteDp: Float): Float = if (noteDp > 40f) 1.5f else 2f

// The same box [centred] gives the note.
private fun CacheDrawScope.placeholderNote(): NoteGlyph {
    val side = minOf((size.width * PLACEHOLDER_NOTE).roundToInt(), (size.height * PLACEHOLDER_NOTE).roundToInt()).toFloat()
    return NoteGlyph(side, placeholderNoteStroke(side.toDp().value))
}

/**
 * An eighth note on a 24-unit grid [side] wide; [stroke] is in grid units. At 2 the stem's outer edge is
 * flush with the head's, so they join without a bump. Built on its first draw: most covers never show it.
 */
private class NoteGlyph(side: Float, stroke: Float) {
    private val u = side / 24f
    private val width = stroke * u
    private var stem: Path? = null
    private var line: Stroke? = null

    fun draw(scope: DrawScope, color: Color, alpha: Float) {
        val path = stem ?: Path().apply {
            moveTo(11.7f * u, 17f * u)
            lineTo(11.7f * u, 4.8f * u)
            cubicTo(12.4f * u, 7.2f * u, 14.4f * u, 8.4f * u, 16.9f * u, 8.6f * u)
        }.also { stem = it }
        val style = line ?: Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round).also { line = it }
        scope.drawPath(path, color, alpha = alpha, style = style)
        scope.drawCircle(color, 3.2f * u, Offset(9.5f * u, 17f * u), alpha = alpha)
    }
}
