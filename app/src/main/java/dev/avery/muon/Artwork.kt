package dev.avery.muon

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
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
private val artworkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val inFlightLock = Any()
private val inFlight = HashMap<ArtworkMemoryKey, InFlightArtwork>()

private class InFlightArtwork(
    val job: Deferred<Bitmap?>,
    var waiters: Int,
)

internal const val ARTWORK_MEMORY_BYTES = 12 * 1024 * 1024
private const val ARTWORK_MEMORY_MAX_BYTES = 48 * 1024 * 1024
private const val ARTWORK_MEMORY_ENTRY_FLOOR = 32 * 1024

/**
 * A bitmap-byte LRU alone can retain millions of tiny images' URL/identity keys, so their UTF-16 payload,
 * a conservative allowance and a per-entry floor are charged too. Never recycle a bitmap on eviction: a
 * visible/crossfading component may still hold it, including a value shared by several keys.
 */
internal fun artworkMemoryCache(maxBytes: Int = ARTWORK_MEMORY_BYTES): LruCache<ArtworkMemoryKey, Bitmap> {
    require(maxBytes in 1..ARTWORK_MEMORY_MAX_BYTES)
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

/** Room to scroll back over covers already seen, for a phone that lets the app use [appLimit] bytes. */
internal fun artworkMemoryBytes(appLimit: Long): Int =
    (appLimit / 8).coerceIn(ARTWORK_MEMORY_BYTES.toLong(), ARTWORK_MEMORY_MAX_BYTES.toLong()).toInt()

private val artCache = artworkMemoryCache(artworkMemoryBytes(Runtime.getRuntime().maxMemory()))

/** For when Muon is out of sight and may only be playing: the covers used last stay. */
internal fun shrinkArtworkMemory() = artCache.trimToSize(ARTWORK_MEMORY_BYTES)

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
internal const val MINI_PLAYER_ARTWORK_SIZE = 128

internal suspend fun artworkBitmap(context: android.content.Context, request: ArtworkRequest): Bitmap? =
    ArtworkIdentities.ifCurrent(request) { artCache.get(request.memoryKey(MINI_PLAYER_ARTWORK_SIZE)) }
        ?: fetchArtwork(request, MINI_PLAYER_ARTWORK_SIZE, ArtworkStore.disk(context), seedTheme = true)

private class LoadedArtwork(val bitmap: Bitmap, val size: Int)

private fun cachedArtwork(request: ArtworkRequest): LoadedArtwork? {
    for (i in ARTWORK_SIZES.indices.reversed()) {
        val size = ARTWORK_SIZES[i]
        artCache.get(request.memoryKey(size))?.let { return LoadedArtwork(it, size) }
    }
    return null
}

/**
 * Shares an in-flight load for the same URL, identity and size so concurrent composables do not fetch
 * or decode it twice. Cancelling one caller leaves the load running for others; cancelling the last
 * caller cancels the underlying work so nothing is published.
 */
private suspend fun fetchArtwork(request: ArtworkRequest, size: Int, disk: ArtworkDiskCache, seedTheme: Boolean = false): Bitmap? {
    val key = request.memoryKey(size)
    val cached = ArtworkIdentities.ifCurrent(request) { artCache.get(key) }
    if (cached != null) {
        if (seedTheme) seedArtworkTheme(request, cached)
        return cached
    }
    val entry: InFlightArtwork
    val created: Boolean
    synchronized(inFlightLock) {
        val existing = inFlight[key]
        if (existing != null && existing.waiters > 0) {
            existing.waiters++
            entry = existing
            created = false
        } else {
            val job = artworkScope.async(start = CoroutineStart.LAZY) {
                loadArtworkWithPermit(request, size, key, disk)
            }
            entry = InFlightArtwork(job, waiters = 1)
            inFlight[key] = entry
            created = true
        }
    }
    val art = try {
        if (created) {
            entry.job.invokeOnCompletion {
                synchronized(inFlightLock) {
                    if (inFlight[key] === entry) inFlight.remove(key)
                }
            }
            entry.job.start()
        }
        entry.job.await()
    } finally {
        val shouldCancel = synchronized(inFlightLock) {
            entry.waiters--
            if (entry.waiters == 0) {
                if (inFlight[key] === entry) inFlight.remove(key)
                true
            } else false
        }
        if (shouldCancel && entry.job.isActive) {
            withContext(NonCancellable) { entry.job.cancelAndJoin() }
        }
    }
    val current = art?.let { ArtworkIdentities.ifCurrent(request) { it } }
    if (current != null && seedTheme) seedArtworkTheme(request, current)
    return current
}

private suspend fun seedArtworkTheme(request: ArtworkRequest, art: Bitmap) {
    if (knownCoverSeed(request) != null) return
    withContext(Dispatchers.Default) {
        val source = ArtworkIdentities.ifCurrent(request) {
            artCache.get(request.memoryKey(MINI_PLAYER_ARTWORK_SIZE)) ?: art
        } ?: return@withContext
        rememberCoverSeed(request, source)
    }
}

private suspend fun loadArtworkWithPermit(
    request: ArtworkRequest,
    size: Int,
    key: ArtworkMemoryKey,
    disk: ArtworkDiskCache,
): Bitmap? = artworkLoads.withPermit {
    ArtworkIdentities.ifCurrent(request) { artCache.get(key) }?.let { return@withPermit it }
    withContext(Dispatchers.IO) {
        val url = request.url
        val identity = request.identity
        val diskKey = if (size >= ARTWORK_ORIGINAL_SIZE) url else "$url#$size"
        fun keep(art: Bitmap): Bitmap? = ArtworkIdentities.ifCurrent(request) {
            artCache.put(key, art)
            art
        }
        // A saved copy's own cover is read from that entry's file and nowhere else, never fetched.
        // A live song's picture never comes from a saved copy: one kept under its number may be another song's.
        if (isSavedCoverUrl(url)) return@withContext OfflineStore.savedCover(url)?.let { decodeArtwork(it, size) }?.let(::keep)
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
    clearKnownCoverSeeds()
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
    /** 0 while a picture may still come, 1 once it is known there is none ([drawHills]). */
    var missing by mutableFloatStateOf(0f)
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

/** [seed] is the album's [coverSeed], for the hills it shows without a picture. */
@Composable
internal fun Artwork(url: String?, modifier: Modifier = Modifier, seed: Int = url.hashCode(), mask: ShapeMask? = null, seedTheme: Boolean = false) {
    val request = url?.let { ArtworkIdentities.request(it) }
    val frames = remember { CoverFrames<ImageBitmap>() }
    // Seeded from the cache during composition so art already decoded draws in the same frame
    // instead of flashing the placeholder every time a row scrolls back into view. Only a picture
    // that wasn't in memory fades, from whatever was showing.
    // Unobserved: show() reads the frame on screen, and a picture arriving later must not recompose this.
    val cached = remember(request) {
        request?.let(::cachedArtwork).also {
            Snapshot.withoutReadObservation { frames.show(it?.bitmap?.asImageBitmap(), it?.size ?: 0, fade = it == null) }
            frames.missing = if (request == null) 1f else 0f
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
        if (seedTheme && knownCoverSeed(request) == null) {
            val existing = ArtworkIdentities.ifCurrent(request) {
                artCache.get(request.memoryKey(MINI_PLAYER_ARTWORK_SIZE)) ?: cached?.bitmap
            }
            if (existing != null) launch(Dispatchers.Default) { rememberCoverSeed(request, existing) }
        }
        snapshotFlow { artworkSize(side.intValue) }.collectLatest { size ->
            if (size == 0 || frames.size >= size) return@collectLatest
            // A picture growing into a page passes through every size on the way: only the size it
            // settles at is worth decoding.
            if (frames.size > 0) delay(ARTWORK_SETTLE_MS)
            val art = fetchArtwork(request, size, disk, seedTheme = seedTheme)
            if (art == null) {
                if (frames.shown.art == null) animate(frames.missing, 1f, animationSpec = motionMedium()) { value, _ -> frames.missing = value }
                return@collectLatest
            }
            // A larger copy of the same picture replaces it in place.
            val fade = frames.shown.art == null
            frames.show(art.asImageBitmap(), size, fade)
            // A fade still running would otherwise lighten a picture that replaced it without one.
            fading.cancel()
            if (fade) fading = effect.launch { frames.settle(motionMedium()) }
        }
    }
    val hills = rememberHillColors()
    val ground = MaterialTheme.colorScheme.surfaceVariant
    val cover = remember(mask) { mask?.Cover() }
    Box(modifier.fillMaxSize().onSizeChanged { side.intValue = minOf(it.width, it.height) }.drawBehind {
        fun DrawScope.layers() {
            drawRect(ground)
            val progress = frames.progress
            frames.leaving?.let { drawFrame(it.art, 1f - progress, hills, seed, frames.missing) }
            drawFrame(frames.shown.art, progress, hills, seed, frames.missing)
        }
        val art = frames.shown.art
        if (mask == null || cover == null) layers()
        else if (art != null && frames.leaving == null && mask.fits(size)) with(cover) { draw(art) }
        else clipPath(with(mask) { path(size) }) { layers() }
    })
}

private const val ARTWORK_SETTLE_MS = 150L

private fun DrawScope.drawFrame(art: ImageBitmap?, alpha: Float, hills: HillColors, seed: Int, missing: Float) {
    if (alpha <= 0f) return
    if (art == null) { drawHills(hills, seed, missing, alpha); return }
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

/** For what is known to have no cover. */
@Composable
internal fun CoverPlaceholder(modifier: Modifier = Modifier, seed: Int = 0) {
    val hills = rememberHillColors()
    Box(modifier.fillMaxSize().clearAndSetSemantics {}.drawBehind { drawHills(hills, seed, missing = 1f) })
}
