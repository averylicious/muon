package dev.avery.muon

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Only the hue, and up to a limit its saturation, come from the cover: the tones are fixed per role, so
 * text keeps its contrast whatever the cover.
 */
@Composable
internal fun ArtworkTheme(item: MediaItem?, content: @Composable () -> Unit) = CoverTheme(item?.mediaMetadata?.artworkUri?.toString(), content = content)

// So a cover shown in a second place, or again, wears its colours from the first frame.
private object KnownSeeds : LruCache<ArtworkRequest, Int>(256)

internal fun knownCoverSeed(request: ArtworkRequest): Int? = KnownSeeds[request]

/**
 * Scales [bitmap] down to shorter side [target] in halving steps (matching [artworkSampleSize]) so
 * [bitmapSeed] sees the same 128 px sampling whichever decoded size loaded first. Returns [bitmap]
 * itself when already at or below [target]; callers must recycle any newly created copy.
 */
internal fun scaleForSeed(bitmap: Bitmap, target: Int = MINI_PLAYER_ARTWORK_SIZE): Bitmap {
    var current = bitmap
    while (minOf(current.width, current.height) >= target * 2) {
        val next = Bitmap.createScaledBitmap(current, (current.width / 2).coerceAtLeast(1), (current.height / 2).coerceAtLeast(1), true)
        if (current !== bitmap && next !== current) current.recycle()
        current = next
    }
    val shorter = minOf(current.width, current.height)
    if (shorter <= target) return current
    val scale = target.toFloat() / shorter
    val final = Bitmap.createScaledBitmap(current,
        (current.width * scale).roundToInt().coerceAtLeast(1),
        (current.height * scale).roundToInt().coerceAtLeast(1), true)
    if (current !== bitmap && final !== current) current.recycle()
    return final
}

internal fun rememberCoverSeed(request: ArtworkRequest, bitmap: Bitmap) {
    if (KnownSeeds[request] != null) return
    val colour = runCatching {
        val sampled = scaleForSeed(bitmap)
        try { bitmapSeed(sampled) } finally { if (sampled !== bitmap) sampled.recycle() }
    }.getOrNull() ?: return
    ArtworkIdentities.ifCurrent(request) { KnownSeeds.put(request, colour) }
}

internal fun clearKnownCoverSeeds() {
    KnownSeeds.evictAll()
}

/** In the cover's colors, on a [ground] of its own if given. */
@Composable
internal fun CoverTheme(url: String?, ground: Color? = null, content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    val request = url?.let { ArtworkIdentities.request(it) }
    val context = LocalContext.current
    // Kept while the next cover's colour is worked out, so a skip fades rather than flashing the default.
    var seed by remember { mutableStateOf(request?.let { KnownSeeds[it] }) }
    var seededRequest by remember { mutableStateOf(request.takeIf { seed != null }) }
    LaunchedEffect(request) {
        if (request == null) { seed = null; seededRequest = null; return@LaunchedEffect }
        if (seededRequest == request && seed != null) return@LaunchedEffect
        KnownSeeds[request]?.let { colour ->
            seed = colour; seededRequest = request; return@LaunchedEffect
        }
        artworkSeed(context, request)?.let { colour ->
            ArtworkIdentities.ifCurrent(request) { KnownSeeds.put(request, colour); seed = colour; seededRequest = request }
        }
    }
    // Between URLs the old colour fades; a URL reused for another song must not keep the last song's.
    val usableSeed = seed.takeUnless { seededRequest?.url == request?.url && seededRequest != request }
    val dark = base.background.luminance() < 0.5f
    val target = usableSeed?.let { artworkScheme(base, it, dark, pureBlack = base.background == Color.Black).let { own -> if (ground == null) own else own.copy(background = ground) } } ?: base
    MaterialTheme(colorScheme = animated(target), typography = MaterialTheme.typography, content = content)
}

internal fun bitmapSeed(bitmap: Bitmap): Int? = runCatching {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return@runCatching null
    val step = maxOf(1, minOf(width, height) / 48)
    val rows = (height + step - 1) / step
    val cols = (width + step - 1) / step
    val row = IntArray(width)
    val sample = IntArray(rows * cols)
    var i = 0
    for (y in 0 until height step step) {
        bitmap.getPixels(row, 0, width, 0, y, width, 1)
        for (x in 0 until width step step) sample[i++] = row[x]
    }
    coverSeed(sample)
}.getOrNull()

private suspend fun artworkSeed(context: android.content.Context, request: ArtworkRequest): Int? = withContext(Dispatchers.Default) {
    val bitmap = artworkBitmap(context, request) ?: return@withContext null
    bitmapSeed(bitmap)
}

/** Every [step]th pixel of every [step]th row of [pixels], a [width] by [height] image stored row by row. */
internal fun gridSample(pixels: IntArray, width: Int, height: Int, step: Int): IntArray {
    val sample = IntArray(((width + step - 1) / step) * ((height + step - 1) / step))
    var i = 0
    for (y in 0 until height step step) for (x in 0 until width step step) sample[i++] = pixels[y * width + x]
    return sample
}

/**
 * [pixels] are ARGB samples; null only if there are none. Each counts by its saturation, so a small
 * bright accent can outweigh a large grey field. Only the result's hue and saturation are meaningful.
 */
internal fun coverSeed(pixels: IntArray): Int? {
    if (pixels.isEmpty()) return null
    val weight = FloatArray(24)
    val sin = FloatArray(24)
    val cos = FloatArray(24)
    val sat = FloatArray(24)
    var r = 0L; var g = 0L; var b = 0L
    for (p in pixels) {
        r += p shr 16 and 0xFF; g += p shr 8 and 0xFF; b += p and 0xFF
        val (hue, s) = hueAndSaturation(p)
        val light = ((p shr 16 and 0xFF) + (p shr 8 and 0xFF) + (p and 0xFF)) / 765f
        // Near black and near white carry no usable hue, whatever their nominal saturation.
        if (s < 0.25f || light < 0.08f || light > 0.94f) continue
        val bucket = (hue / 15f).toInt().coerceIn(0, 23)
        weight[bucket] += s
        val radians = Math.toRadians(hue.toDouble())
        sin[bucket] += (kotlin.math.sin(radians) * s).toFloat()
        cos[bucket] += (kotlin.math.cos(radians) * s).toFloat()
        sat[bucket] += s * s
    }
    val best = weight.indices.maxByOrNull { weight[it] } ?: return null
    // Too little vivid colour to lead: the cover's average, which reads as its overall cast.
    if (weight[best] < pixels.size * 0.02f) {
        val n = pixels.size
        return (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
    }
    val hue = Math.toDegrees(kotlin.math.atan2(sin[best].toDouble(), cos[best].toDouble())).toFloat().mod(360f)
    return hsl(hue, sat[best] / weight[best], 0.5f)
}

private class SchemeFade(start: ColorScheme) {
    var from by mutableStateOf(start)
    var to by mutableStateOf(start)
    val progress = Animatable(1f)
}

/** One animation drives every role; at rest [target] passes through untouched. */
@Composable
private fun animated(target: ColorScheme): ColorScheme {
    val fade = remember { SchemeFade(target) }
    val latest by rememberUpdatedState(target)
    LaunchedEffect(fade) {
        // ColorScheme has no equals, and a recomposition builds a new one from the same colours.
        snapshotFlow { latest }.distinctUntilChanged(::sameAnimatedRoles).collectLatest { next ->
            if (sameAnimatedRoles(next, fade.to)) return@collectLatest
            // A change mid-fade starts from what is on screen.
            fade.from = lerpColorScheme(fade.from, fade.to, fade.progress.value)
            fade.to = next
            fade.progress.snapTo(0f)
            fade.progress.animateTo(1f, motionAmbient())
        }
    }
    val progress = fade.progress.value
    return if (progress >= 1f && sameAnimatedRoles(target, fade.to)) target
        else lerpColorScheme(fade.from, fade.to, progress, rest = target)
}

private val AnimatedRoles: List<(ColorScheme) -> Color> = listOf(
    ColorScheme::primary, ColorScheme::onPrimary, ColorScheme::primaryContainer, ColorScheme::onPrimaryContainer,
    ColorScheme::secondary, ColorScheme::onSecondary, ColorScheme::secondaryContainer, ColorScheme::onSecondaryContainer,
    ColorScheme::background, ColorScheme::onBackground, ColorScheme::surface, ColorScheme::onSurface,
    ColorScheme::surfaceVariant, ColorScheme::onSurfaceVariant, ColorScheme::surfaceContainerLow, ColorScheme::surfaceContainer, ColorScheme::surfaceContainerHigh, ColorScheme::surfaceContainerHighest,
    ColorScheme::outline, ColorScheme::outlineVariant,
)

internal fun sameAnimatedRoles(a: ColorScheme, b: ColorScheme): Boolean = a === b || AnimatedRoles.all { it(a) == it(b) }

/** [rest] with the roles [artworkScheme] tints taken [fraction] of the way from [from] to [to]. */
internal fun lerpColorScheme(from: ColorScheme, to: ColorScheme, fraction: Float, rest: ColorScheme = to): ColorScheme = rest.copy(
    primary = lerp(from.primary, to.primary, fraction), onPrimary = lerp(from.onPrimary, to.onPrimary, fraction),
    primaryContainer = lerp(from.primaryContainer, to.primaryContainer, fraction),
    onPrimaryContainer = lerp(from.onPrimaryContainer, to.onPrimaryContainer, fraction),
    secondary = lerp(from.secondary, to.secondary, fraction), onSecondary = lerp(from.onSecondary, to.onSecondary, fraction),
    secondaryContainer = lerp(from.secondaryContainer, to.secondaryContainer, fraction),
    onSecondaryContainer = lerp(from.onSecondaryContainer, to.onSecondaryContainer, fraction),
    background = lerp(from.background, to.background, fraction), onBackground = lerp(from.onBackground, to.onBackground, fraction),
    surface = lerp(from.surface, to.surface, fraction), onSurface = lerp(from.onSurface, to.onSurface, fraction),
    surfaceVariant = lerp(from.surfaceVariant, to.surfaceVariant, fraction),
    onSurfaceVariant = lerp(from.onSurfaceVariant, to.onSurfaceVariant, fraction),
    surfaceContainerLow = lerp(from.surfaceContainerLow, to.surfaceContainerLow, fraction),
    surfaceContainer = lerp(from.surfaceContainer, to.surfaceContainer, fraction),
    surfaceContainerHigh = lerp(from.surfaceContainerHigh, to.surfaceContainerHigh, fraction),
    surfaceContainerHighest = lerp(from.surfaceContainerHighest, to.surfaceContainerHighest, fraction),
    outline = lerp(from.outline, to.outline, fraction), outlineVariant = lerp(from.outlineVariant, to.outlineVariant, fraction),
)

/** [base] with its accents and, unless [pureBlack], its surfaces in the hue of [seed] (ARGB). */
internal fun artworkScheme(base: ColorScheme, seed: Int, dark: Boolean, pureBlack: Boolean): ColorScheme {
    val (hue, saturation) = hueAndSaturation(seed)
    fun tone(sat: Float, light: Float) = Color(hsl(hue, minOf(saturation, sat), light))
    val accents = if (dark) base.copy(
        primary = tone(0.60f, 0.78f), onPrimary = tone(0.60f, 0.16f),
        primaryContainer = tone(0.50f, 0.26f), onPrimaryContainer = tone(0.50f, 0.90f),
        secondary = tone(0.30f, 0.76f), onSecondary = tone(0.30f, 0.16f),
        secondaryContainer = tone(0.30f, 0.26f), onSecondaryContainer = tone(0.30f, 0.90f),
    ) else base.copy(
        // Primary also colors small Lyrics/Queue labels; yellow needs normal-text contrast.
        primary = tone(0.60f, 0.28f), onPrimary = Color.White,
        primaryContainer = tone(0.50f, 0.86f), onPrimaryContainer = tone(0.60f, 0.14f),
        secondary = tone(0.30f, 0.38f), onSecondary = Color.White,
        secondaryContainer = tone(0.40f, 0.87f), onSecondaryContainer = tone(0.40f, 0.14f),
    )
    if (pureBlack) return accents
    return if (dark) accents.copy(
        background = tone(0.30f, 0.08f), onBackground = tone(0.10f, 0.92f),
        surface = tone(0.30f, 0.08f), onSurface = tone(0.10f, 0.92f),
        surfaceVariant = tone(0.20f, 0.20f), onSurfaceVariant = tone(0.12f, 0.76f),
        surfaceContainerLow = tone(0.25f, 0.11f), surfaceContainer = tone(0.22f, 0.13f),
        surfaceContainerHigh = tone(0.20f, 0.15f), surfaceContainerHighest = tone(0.20f, 0.19f),
        outline = tone(0.12f, 0.55f), outlineVariant = tone(0.15f, 0.30f),
    ) else accents.copy(
        background = tone(0.35f, 0.95f), onBackground = tone(0.15f, 0.10f),
        surface = tone(0.35f, 0.95f), onSurface = tone(0.15f, 0.10f),
        surfaceVariant = tone(0.30f, 0.89f), onSurfaceVariant = tone(0.12f, 0.30f),
        surfaceContainerLow = tone(0.35f, 0.97f), surfaceContainer = tone(0.30f, 0.92f),
        surfaceContainerHigh = tone(0.30f, 0.90f), surfaceContainerHighest = tone(0.30f, 0.87f),
        outline = tone(0.12f, 0.48f), outlineVariant = tone(0.15f, 0.80f),
    )
}

/** Hue in degrees and HSL saturation (0..1) of an ARGB colour. */
internal fun hueAndSaturation(argb: Int): Pair<Float, Float> {
    val r = (argb shr 16 and 0xFF) / 255f
    val g = (argb shr 8 and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val light = (max + min) / 2f
    if (delta == 0f) return 0f to 0f
    val saturation = delta / (1f - abs(2f * light - 1f))
    val hue = when (max) {
        r -> 60f * (((g - b) / delta).mod(6f))
        g -> 60f * ((b - r) / delta + 2f)
        else -> 60f * ((r - g) / delta + 4f)
    }
    return hue to saturation.coerceIn(0f, 1f)
}

/** An opaque ARGB colour from hue (degrees), saturation and lightness (0..1). */
internal fun hsl(hue: Float, saturation: Float, lightness: Float): Int {
    val c = (1f - abs(2f * lightness - 1f)) * saturation
    val x = c * (1f - abs((hue / 60f).mod(2f) - 1f))
    val m = lightness - c / 2f
    val (r, g, b) = when ((hue.mod(360f) / 60f).toInt()) {
        0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x)
        3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
    }
    fun channel(v: Float) = ((v + m) * 255f).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
}
