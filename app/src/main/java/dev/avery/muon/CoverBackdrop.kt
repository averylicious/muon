package dev.avery.muon

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.pow

private const val BACKDROP_SIDE = 40
/** In pixels of the [BACKDROP_SIDE] copy. */
private const val BACKDROP_RADIUS = 4
private const val BACKDROP_PASSES = 3

/**
 * The blur is worked out once per song on a tiny copy of the cover and drawn stretched with filtering;
 * nothing is blurred per frame, so it costs the same as a picture and works on every Android version.
 */
@Composable
internal fun CoverBackdrop(url: String?, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val image = rememberCoverWash(url, vibrant = false, dark = dark)
    Box(modifier.fillMaxSize().clearAndSetSemantics {}) {
        Crossfade(image, animationSpec = motionAmbient(), label = "cover backdrop") { shown ->
            if (shown != null) Image(shown, contentDescription = null, contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.High, modifier = Modifier.fillMaxSize())
        }
        // Strong enough that the controls read on any cover, light enough that its colours show.
        Box(Modifier.fillMaxSize().background(colors.background.copy(alpha = if (dark) 0.62f else 0.7f)))
    }
}

/** Lighter than [CoverBackdrop]'s: a [vibrantCoverPixels] wash already keeps its luminance clear of text. */
internal fun vibrantScrimAlpha(dark: Boolean): Float = if (dark) 0.28f else 0.34f

/** The blurred cover, passed through [vibrantCoverPixels] when [vibrant]; [dark] matters only then. */
@Composable
internal fun rememberCoverWash(url: String?, vibrant: Boolean, dark: Boolean): ImageBitmap? {
    val context = LocalContext.current
    val request = url?.let { ArtworkIdentities.request(it) }
    var wash by remember { mutableStateOf<ImageBitmap?>(null) }
    var washRequest by remember { mutableStateOf<ArtworkRequest?>(null) }
    LaunchedEffect(request, vibrant, vibrant && dark) {
        if (request == null) { wash = null; washRequest = null; return@LaunchedEffect }
        blurredCover(context, request, if (vibrant) dark else null)?.let { image ->
            ArtworkIdentities.ifCurrent(request) { wash = image; washRequest = request }
        }
    }
    // See [ArtworkTheme].
    return wash.takeUnless { washRequest?.url == url && washRequest != request }
}

private suspend fun blurredCover(context: android.content.Context, request: ArtworkRequest, vibrantDark: Boolean?): ImageBitmap? =
    withContext(Dispatchers.Default) {
        val cover = artworkBitmap(context, request) ?: return@withContext null
        runCatching {
            val small = Bitmap.createScaledBitmap(cover, BACKDROP_SIDE, BACKDROP_SIDE, true)
            val pixels = IntArray(BACKDROP_SIDE * BACKDROP_SIDE)
            small.getPixels(pixels, 0, BACKDROP_SIDE, 0, 0, BACKDROP_SIDE, BACKDROP_SIDE)
            val blurred = boxBlur(pixels, BACKDROP_SIDE, BACKDROP_SIDE, BACKDROP_RADIUS, BACKDROP_PASSES)
            val shown = if (vibrantDark == null) blurred
                else vibrantCoverPixels(blurred, coverSeed(pixels) ?: NEUTRAL_SEED, vibrantDark)
            Bitmap.createBitmap(shown, BACKDROP_SIDE, BACKDROP_SIDE, Bitmap.Config.ARGB_8888).asImageBitmap()
        }.getOrNull()
    }

private val NEUTRAL_SEED = 0xFF808080.toInt()

private const val VIBRANT_SATURATION_BOOST = 1.45f
// Below this saturation a pixel counts as grey and is pulled toward the seed's hue.
private const val VIBRANT_GREY_SATURATION = 0.22f
// What a fully grey pixel's saturation is lifted to under a vivid seed; a muted seed lifts it less.
private const val VIBRANT_GREY_FLOOR = 0.42f
private const val VIBRANT_SEED_VIVID = 0.3f

/** Lightness bands for the wash: well apart from the artwork scheme's primary (0.78 dark, 0.28 light). */
internal const val VIBRANT_DARK_MIN = 0.10f
internal const val VIBRANT_DARK_MAX = 0.28f
internal const val VIBRANT_LIGHT_MIN = 0.64f
internal const val VIBRANT_LIGHT_MAX = 0.80f
/**
 * Relative luminance limits that keep onSurfaceVariant at 4.5:1 over the wash and its scrim: lightness
 * alone lets a dark yellow glow and a light blue sink.
 */
internal const val VIBRANT_DARK_LUMINANCE_MAX = 0.06f
internal const val VIBRANT_LIGHT_LUMINANCE_MIN = 0.48f
/** Light washes keep less chroma, so saturated blues stay bright enough behind dark text. */
internal const val VIBRANT_DARK_SATURATION_MAX = 0.9f
internal const val VIBRANT_LIGHT_SATURATION_MAX = 0.7f

/**
 * [blurred] are opaque ARGB, and so is the result; [seedArgb] is the cover's [coverSeed]. Saturation is
 * boosted, greys and whites take on the seed's hue, and each pixel's lightness is mapped into the band for
 * [dark], then nudged until its luminance clears text; so a white-margined cover tints rather than washing
 * out to taupe. Run once per song, not per frame.
 */
internal fun vibrantCoverPixels(blurred: IntArray, seedArgb: Int, dark: Boolean): IntArray {
    val (seedHue, seedSaturation) = hueAndSaturation(seedArgb)
    val floor = VIBRANT_GREY_FLOOR * (seedSaturation / VIBRANT_SEED_VIVID).coerceIn(0f, 1f)
    val (low, high) = if (dark) VIBRANT_DARK_MIN to VIBRANT_DARK_MAX else VIBRANT_LIGHT_MIN to VIBRANT_LIGHT_MAX
    val ceiling = if (dark) VIBRANT_DARK_SATURATION_MAX else VIBRANT_LIGHT_SATURATION_MAX
    return IntArray(blurred.size) { i ->
        val p = blurred[i]
        val (hue, saturation) = hueAndSaturation(p)
        val r = (p shr 16 and 0xFF) / 255f
        val g = (p shr 8 and 0xFF) / 255f
        val b = (p and 0xFF) / 255f
        val light = (maxOf(r, g, b) + minOf(r, g, b)) / 2f
        val grey = (1f - saturation / VIBRANT_GREY_SATURATION).coerceIn(0f, 1f)
        val boosted = minOf(1f, saturation * VIBRANT_SATURATION_BOOST)
        val lifted = boosted + (maxOf(boosted, floor) - boosted) * grey
        guardLuminance(mixHue(hue, seedHue, grey), minOf(lifted, ceiling), low + (high - low) * light, dark)
    }
}

private fun guardLuminance(hue: Float, saturation: Float, lightness: Float, dark: Boolean): Int {
    var l = lightness
    var colour = hsl(hue, saturation, l)
    if (dark) {
        while (relativeLuminance(colour) > VIBRANT_DARK_LUMINANCE_MAX && l > 0f) {
            l -= 0.01f
            colour = hsl(hue, saturation, l)
        }
    } else {
        while (relativeLuminance(colour) < VIBRANT_LIGHT_LUMINANCE_MIN && l < 1f) {
            l += 0.01f
            colour = hsl(hue, saturation, l)
        }
    }
    return colour
}

/** WCAG relative luminance of an opaque sRGB colour. */
internal fun relativeLuminance(argb: Int): Float {
    fun linear(channel: Int): Double {
        val c = channel / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    return (0.2126 * linear(argb shr 16 and 0xFF) + 0.7152 * linear(argb shr 8 and 0xFF) + 0.0722 * linear(argb and 0xFF)).toFloat()
}

/** [fraction] of the way from hue [from] to [to] the short way round, in degrees. */
internal fun mixHue(from: Float, to: Float, fraction: Float): Float {
    val delta = ((to - from + 540f) % 360f) - 180f
    return (from + delta * fraction).mod(360f)
}

/**
 * [pixels] are opaque ARGB, and so is the result. The passes together approach a Gaussian, and edges
 * repeat their outermost pixel, so the border does not darken.
 */
internal fun boxBlur(pixels: IntArray, width: Int, height: Int, radius: Int, passes: Int): IntArray {
    var current = pixels.copyOf()
    if (radius <= 0 || width <= 0 || height <= 0) return current
    val scratch = IntArray(current.size)
    repeat(passes) {
        blurLine(current, scratch, width, height, radius, horizontal = true)
        blurLine(scratch, current, width, height, radius, horizontal = false)
    }
    return current
}

private fun blurLine(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int, horizontal: Boolean) {
    val lines = if (horizontal) height else width
    val length = if (horizontal) width else height
    val span = radius * 2 + 1
    for (line in 0 until lines) {
        fun at(i: Int): Int {
            val c = i.coerceIn(0, length - 1)
            return if (horizontal) src[line * width + c] else src[c * width + line]
        }
        var r = 0; var g = 0; var b = 0
        for (i in -radius..radius) { val p = at(i); r += p shr 16 and 0xFF; g += p shr 8 and 0xFF; b += p and 0xFF }
        for (i in 0 until length) {
            val out = (0xFF shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
            if (horizontal) dst[line * width + i] = out else dst[i * width + line] = out
            val leaving = at(i - radius); val entering = at(i + radius + 1)
            r += (entering shr 16 and 0xFF) - (leaving shr 16 and 0xFF)
            g += (entering shr 8 and 0xFF) - (leaving shr 8 and 0xFF)
            b += (entering and 0xFF) - (leaving and 0xFF)
        }
    }
}

/** A pure black ground stays black. */
internal fun showCoverBackdrop(blur: Boolean, background: Color): Boolean = blur && background != Color.Black
