package dev.avery.muon

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * What the hills in place of a missing cover are picked by. An album's songs share them wherever they show, so
 * [artist] is the album's, in either spelling of its credits. A song without an album goes by its [title].
 */
internal fun coverSeed(album: String?, artist: String?, title: String? = null): Int {
    val name = album?.trim().orEmpty().ifEmpty { title?.trim().orEmpty() }
    return "$name\n${displayCredits(artist.orEmpty()).trim()}".lowercase(Locale.ROOT).hashCode()
}

internal fun TauonTrack.coverSeed(): Int = coverSeed(album, albumArtistTag(albumArtist, artist), title)

internal fun MediaItem.coverSeed(): Int = with(mediaMetadata) {
    coverSeed(albumTitle?.toString(), (albumArtist?.takeIf { it.isNotBlank() } ?: artist)?.toString(), title?.toString())
}

/** [lobes], [corner] and [tone] index [HILL_LOBES], [HILL_CORNERS] and [HillColors.tones]. */
internal data class HillPick(val lobes: Int, val corner: Int, val tone: Int)

internal fun hillPick(seed: Int): HillPick {
    // String hashes of like names differ in their last bits only, and those alone pick here.
    var h = seed xor (seed ushr 16)
    h *= -0x7a143595
    h = h xor (h ushr 13)
    h *= -0x3d4d51cb
    h = h xor (h ushr 16)
    return HillPick((h ushr 8) and 3, (h ushr 12) and 3, (h ushr 16).mod(3))
}

internal val HILL_LOBES = intArrayOf(9, 12, 7, 8)

/** The hill's centre and radius, in a cover one unit wide. */
internal class HillCorner(val x: Float, val y: Float, val radius: Float)

internal val HILL_CORNERS = listOf(HillCorner(0.74f, 0.30f, 0.34f), HillCorner(0.26f, 0.72f, 0.36f), HillCorner(0.70f, 0.74f, 0.32f), HillCorner(0.28f, 0.28f, 0.33f))

internal const val HILL_LINES = 6

internal fun hillLineRadius(line: Int, radius: Float): Float = radius * (1.22f + 0.24f * line)

internal class HillTone(val ground: Color, val hill: Color, val ink: Color)

internal class HillColors(val waiting: HillTone, val tones: List<HillTone>)

@Composable
internal fun rememberHillColors(): HillColors {
    val colors = MaterialTheme.colorScheme
    return remember(colors) {
        val ground = colors.surfaceContainerHighest
        val dark = colors.background.luminance() < 0.5f
        HillColors(HillTone(ground, colors.primary.copy(alpha = if (dark) 0.2f else 0.14f).compositeOver(ground), colors.primary),
            listOf(colors.primaryContainer to colors.primary, colors.secondaryContainer to colors.secondary, colors.tertiaryContainer to colors.tertiary)
                .map { (container, ink) -> HillTone(container, lerp(container, ink, 0.22f), ink) })
    }
}

/**
 * [missing] is 0 while a cover may still come and 1 once there is none. Until then only the hill shows, in
 * quiet colours, as most covers do come and a list flung past would flicker with lines.
 */
internal fun DrawScope.drawHills(colors: HillColors, seed: Int, missing: Float, alpha: Float = 1f) {
    val pick = hillPick(seed)
    val tone = colors.tones[pick.tone]
    val side = maxOf(size.width, size.height)
    if (side <= 0f) return
    drawRect(lerp(colors.waiting.ground, tone.ground, missing), alpha = alpha)
    val small = side < SMALL_COVER.toPx()
    val paths = HillPaths.of(pick.lobes, pick.corner)
    clipRect {
        withTransform({
            translate((size.width - side) / 2f, (size.height - side) / 2f)
            scale(side, side, Offset.Zero)
        }) {
            if (missing > 0f) {
                val style = Stroke(if (small) 0.018f else minOf(0.01f, 2.dp.toPx() / side))
                for (line in 0 until if (small) SMALL_COVER_LINES else HILL_LINES)
                    drawPath(paths.line(line), tone.ink, alpha = alpha * missing * (0.5f - 0.075f * line), style = style)
            }
            drawPath(paths.hill, lerp(colors.waiting.hill, tone.hill, missing), alpha = alpha)
        }
    }
}

private val SMALL_COVER = 72.dp
private const val SMALL_COVER_LINES = 3

// Drawn from the main thread only. Every cover shares these few, so a list of missing covers builds none while it scrolls.
private class HillPaths(private val lobes: Int, private val at: HillCorner) {
    val hill = wavyCircle(at.x, at.y, at.radius, at.radius * 0.08f, lobes)
    private val lines = arrayOfNulls<Path>(HILL_LINES)

    fun line(n: Int): Path = lines[n] ?: wavyCircle(at.x, at.y, hillLineRadius(n, at.radius), at.radius * 0.07f * (1f - 0.12f * n), lobes, 0.3f * n)
        .also { lines[n] = it }

    companion object {
        private val made = arrayOfNulls<HillPaths>(HILL_LOBES.size * HILL_CORNERS.size)

        fun of(lobes: Int, corner: Int): HillPaths {
            val at = lobes * HILL_CORNERS.size + corner
            return made[at] ?: HillPaths(HILL_LOBES[lobes], HILL_CORNERS[corner]).also { made[at] = it }
        }
    }
}

// [radius] is at the crests and [depth] half the way down to the troughs.
internal fun wavyCircle(x: Float, y: Float, radius: Float, depth: Float, lobes: Int, turn: Float = 0f): Path {
    val points = lobes * 4
    // A curve through the middles of its corners passes each at (previous + 6 corner + next) / 8, so they stand out by that.
    fun reach(waves: Int) = 8f / (6f + 2f * cos(2f * PI.toFloat() * waves / points))
    val mean = (radius - depth) * reach(1)
    val wave = depth * reach(lobes)
    val corners = Array(points) { i ->
        val angle = 2f * PI.toFloat() * i / points
        val r = mean + wave * cos(lobes * angle + turn)
        Offset(x + r * sin(angle), y - r * cos(angle))
    }
    fun middle(i: Int) = (corners[i.mod(points)] + corners[(i + 1).mod(points)]) / 2f
    return Path().apply {
        middle(-1).let { moveTo(it.x, it.y) }
        for (i in 0 until points) middle(i).let { quadraticTo(corners[i].x, corners[i].y, it.x, it.y) }
        close()
    }
}
