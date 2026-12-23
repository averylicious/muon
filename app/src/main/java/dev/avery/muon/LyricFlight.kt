package dev.avery.muon

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp

/** Null where the lyrics open some other way than out of the tray. */
internal val LocalLyricFlight = compositionLocalOf<LyricFlight?> { null }

/**
 * Takes the line being sung from the closed tray to its place in the open lyrics and back. While it is on its
 * way [FlyingLyric] draws it, and both views leave it out.
 */
@Stable
internal class LyricFlight(private val progress: () -> Float?, private val root: () -> LayoutCoordinates?,
    // How far each view's contents are off their places just now, moving with the sheet.
    private val trayRide: () -> Float, private val openRide: () -> Float) {
    /** The tray's lines, so the open view starts with them instead of loading them again. */
    var lines: List<LyricLine>? = null
    private val tray = HashMap<Int, TrayLyric>()
    private val open = HashMap<Int, LayoutCoordinates>()

    class TrayLyric(val text: String, val style: TextStyle) { var at: LayoutCoordinates? = null }

    /** From the tray, 0, to the open lyrics, 1; null when at rest in either. */
    fun way(): Float? = progress()

    fun inTray(line: Int, text: String, style: TextStyle): Modifier {
        val lyric = tray[line]?.takeIf { it.text == text && it.style == style } ?: TrayLyric(text, style).also { new ->
            new.at = tray[line]?.at
            tray[line] = new
        }
        return Modifier.onPlaced { lyric.at = it }
    }

    fun inOpen(line: Int): Modifier = Modifier.onPlaced { open[line] = it }

    fun trayLyric(line: Int): TrayLyric? = tray[line]?.takeIf { it.at?.isAttached == true }

    fun openPlace(line: Int): LayoutCoordinates? = open[line]?.takeIf { it.isAttached }

    /** Where [line] is on its way, or null when it is not. Read this and the rest while drawing: they change with [way]. */
    fun at(line: Int): Offset? {
        val way = way() ?: return null
        return lerp(trayTop(line) ?: return null, openTop(line) ?: return null, way)
    }

    fun carries(line: Int): Boolean = at(line) != null

    /** How far [line] is from where the tray would have it, for the line under it to follow. */
    fun trayShift(line: Int): Float = at(line)?.let { it.y - (trayTop(line) ?: return 0f).y - trayRide() } ?: 0f

    /** As [trayShift], in the open lyrics. */
    fun openShift(line: Int): Float = at(line)?.let { it.y - (openTop(line) ?: return 0f).y - openRide() } ?: 0f

    // Each line's place at rest, without the ride.
    private fun trayTop(line: Int): Offset? = top(trayLyric(line)?.at, trayRide())
    private fun openTop(line: Int): Offset? = top(openPlace(line), openRide())
    private fun top(part: LayoutCoordinates?, ride: Float): Offset? =
        root()?.takeIf { part != null && it.isAttached }?.localPositionOf(part!!, Offset.Zero)?.minus(Offset(0f, ride))
}

@Composable
internal fun openLyricStyle(look: OpenLyrics): TextStyle = MaterialTheme.typography.headlineSmall.copy(fontSize = look.textSp.sp,
    lineHeight = (look.textSp * 1.28f).sp, fontWeight = FontWeight.SemiBold)

/** How much of the open view's wrapping shows, where it differs from the tray's: they change over in mid-flight. */
internal fun openWrapping(way: Float): Float = ((way - 0.3f) / 0.35f).coerceIn(0f, 1f)

private fun rows(text: TextLayoutResult): List<String> = List(text.lineCount) {
    text.layoutInput.text.substring(text.getLineStart(it), text.getLineEnd(it)).trim()
}

@Composable
internal fun FlyingLyric(flight: LyricFlight, line: Int, text: String, openStyle: TextStyle) {
    val measurer = rememberTextMeasurer()
    val color = MaterialTheme.colorScheme.primary
    Spacer(Modifier.fillMaxSize().drawBehind {
        val way = flight.way() ?: return@drawBehind
        val at = flight.at(line) ?: return@drawBehind
        val lyric = flight.trayLyric(line) ?: return@drawBehind
        val place = flight.openPlace(line) ?: return@drawBehind
        val small = measurer.measure(lyric.text, lyric.style, softWrap = false)
        val large = measurer.measure(text, openStyle, constraints = Constraints(maxWidth = place.size.width))
        val growth = openStyle.fontSize.value / lyric.style.fontSize.value
        val shown = if (rows(small) == rows(large)) 1f else openWrapping(way)
        fun DrawScope.draw(laid: TextLayoutResult, grown: Float, alpha: Float) {
            if (alpha > 0f) withTransform({ translate(at.x, at.y); scale(grown, grown, Offset.Zero) }) { drawText(laid, color, alpha = alpha) }
        }
        draw(small, lerp(1f, growth, way), 1f - shown)
        draw(large, lerp(1f / growth, 1f, way), shown)
    })
}
