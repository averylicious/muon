package dev.avery.muon

import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Where a row stands from the one playing: the row just above it is -1, and just below is 1. Anything else is 0. */
internal fun besidePlaying(index: Int, playing: Int): Int = if (playing < 0) 0 else (index - playing).takeIf { it == 1 || it == -1 } ?: 0

private val RowHeight = 72.dp
private val PlayingRowHeight = 84.dp
// Rounds off a group's end, or a side the playing row has moved away from. RowJoin is between rows.
private val RowEnd = 26.dp
private val RowJoin = 7.dp

private val SongMotion = spring<Float>(dampingRatio = 0.62f, stiffness = 340f)

@Composable
private fun songShare(on: Boolean): Float = settledFloat(if (on) 1f else 0f, SongMotion)

private const val COOKIE_LOBES = 9
private const val COOKIE_POINTS = 180

/**
 * How far a cover's edge is from its center in the direction [turn] (radians, clockwise from the top), where half
 * its side is 1. It goes from a square whose corner there has the radius [corner] to a cookie as [share] goes from 0 to 1.
 */
internal fun coverEdge(turn: Float, corner: Float, share: Float): Float {
    val across = abs(sin(turn))
    val down = abs(cos(turn))
    val straight = 1f / max(across, down)
    val from = 1f - corner
    val square = if (straight * across <= from || straight * down <= from) straight else {
        val along = from * (across + down)
        along + sqrt(max(0f, along * along - 2f * from * from + corner * corner))
    }
    return lerp(square, 0.948f + 0.058f * cos(COOKIE_LOBES * turn), share)
}

// Every point goes straight from the row's own corners to the cookie. Material's Morph matches corners to lobes, which turns the cover on its way.
private data class CookieCover(private val top: Dp, private val bottom: Dp, private val inner: Dp, private val share: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val half = size.minDimension / 2f
        val start = if (layoutDirection == LayoutDirection.Rtl) 1f else -1f
        val path = Path()
        for (i in 0 until COOKIE_POINTS) {
            val turn = 2f * PI.toFloat() * i / COOKIE_POINTS
            val x = sin(turn)
            val y = -cos(turn)
            val corner = with(density) { (if (x * start <= 0f) inner else if (y < 0f) top else bottom).toPx() }
            val edge = half * coverEdge(turn, corner / half, share)
            if (i == 0) path.moveTo(size.width / 2f + x * edge, size.height / 2f + y * edge) else path.lineTo(size.width / 2f + x * edge, size.height / 2f + y * edge)
        }
        path.close()
        return Outline.Generic(path)
    }
}

/** A song of a joined list. [modifier] carries what a screen reader hears. */
@Composable
internal fun JoinedTrackRow(t: TauonTrack, endpoint: ServerEndpoint?, current: Boolean, playing: Boolean, ready: Boolean,
    place: GroupPlace, beside: Int, modifier: Modifier, subtitle: String, actions: (() -> Unit)?, play: () -> Unit) =
    SongRowFrame(t.title.ifBlank { "Untitled" }, t.artist, current, playing, t.playable && ready, place, beside, modifier, actions, play,
        cover = { Artwork(endpoint?.url("/api1/pic/medium/${t.id}"), Modifier.fillMaxSize(), t.coverSeed()) }) { soft ->
        Text(subtitle, color = soft, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 12.dp))
        SongLength(t.durationMs, soft)
    }

@Composable
internal fun SongLength(durationMs: Long, ink: Color) = Text(formatTime(durationMs), color = ink,
    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"), maxLines = 1, softWrap = false)

/** The row of a song, of Tauon's or kept on the phone. [line] stands under the title, and [beforeMenu] beside both. */
@Composable
internal fun SongRowFrame(title: String, artist: String, current: Boolean, playing: Boolean, enabled: Boolean,
    place: GroupPlace, beside: Int, modifier: Modifier, actions: (() -> Unit)?, play: () -> Unit,
    cover: @Composable () -> Unit, beforeMenu: @Composable () -> Unit = {}, line: @Composable RowScope.(soft: Color) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val at = songShare(current)
    val top = songShare(place.startsGroup || beside == 1)
    val bottom = songShare(place.endsGroup || beside == -1)
    val share = at.coerceIn(0f, 1f)
    val height = lerp(RowHeight, PlayingRowHeight, at)
    val pill = height / 2
    fun corner(ends: Float) = lerp(lerp(RowJoin, RowEnd, ends), pill, share).coerceAtLeast(0.dp)
    val upper = corner(top)
    val lower = corner(bottom)
    val rtl = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val ink = lerp(colors.onSurface, colors.onSecondaryContainer, share)
    val soft = lerp(colors.onSurfaceVariant, colors.onSecondaryContainer.copy(alpha = 0.8f), share)
    val shape = RoundedCornerShape(upper, upper, lower, lower)
    Row(modifier.fillMaxWidth().padding(start = GROUP_INSET, end = GROUP_INSET,
            top = (if (place.startsGroup) 0.dp else 5.dp * at).coerceAtLeast(0.dp), bottom = (7.dp * at).coerceAtLeast(0.dp))
        .heightIn(min = height).clip(shape)
        .background(lerp(colors.surfaceContainerLow, colors.secondaryContainer, share))
        .combinedClickable(enabled = enabled, onLongClick = actions, onClick = play),
        verticalAlignment = Alignment.CenterVertically) {
        // At rest it keeps a plain rounded shape, which costs less to clip for every row of the list.
        val coverShape = if (at != 0f) CookieCover(lerp(RowJoin, RowEnd, top), lerp(RowJoin, RowEnd, bottom), RowJoin, at)
            else RoundedCornerShape(upper.coerceAtMost(RowHeight / 2), RowJoin, RowJoin, lower.coerceAtMost(RowHeight / 2))
        Box(Modifier.size(RowHeight).graphicsLayer {
            translationX = 6.dp.toPx() * at * rtl
            this.shape = coverShape
            clip = true
        }, contentAlignment = Alignment.Center) {
            cover()
            if (share > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = share }.background(Color.Black.copy(alpha = 0.42f)),
                contentAlignment = Alignment.Center) { NowPlayingBars(playing, color = Color.White) }
        }
        // The shift is padding on the other side as well, so the length stays clear of the menu button.
        val shift = (8.dp * at).coerceAtLeast(0.dp)
        Column(Modifier.weight(1f).padding(start = 15.dp + shift, end = if (actions == null) 16.dp else 0.dp, top = 8.dp, bottom = 8.dp)) {
            Text(title, color = ink, fontSize = 18.sp, lineHeight = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (current) FontWeight.Bold else FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) { line(soft) }
        }
        beforeMenu()
        actions?.let { SongMenuButton(title, artist, soft, it) }
    }
}
