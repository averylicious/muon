@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.avery.muon

import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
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
import androidx.graphics.shapes.Morph

/** How the songs of a list are drawn, tried out in the lab. */
enum class SongLook { Today, Room, Ribbon, Blend }

internal fun songLookLabel(choice: SongLook) = when (choice) {
    SongLook.Today -> "Today"
    SongLook.Room -> "Room"
    SongLook.Ribbon -> "Ribbon"
    SongLook.Blend -> "Blend"
}

internal val LocalSongLook = compositionLocalOf { SongLook.Today }

/** Where a row stands from the one playing: the row just above it is -1, and just below is 1. Anything else is 0. */
internal fun besidePlaying(index: Int, playing: Int): Int = if (playing < 0) 0 else (index - playing).takeIf { it == 1 || it == -1 } ?: 0

// [end] rounds off a group's end or a side the playing row has moved away from; [join] is between rows.
private class SongFrame(val height: Dp, val playing: Dp, val above: Dp, val below: Dp, val cover: Dp, val start: Dp, val end: Dp, val join: Dp,
    val coverShift: Dp, val textShift: Dp, val coverGrowth: Float, val grounded: Boolean)

private fun songFrame(look: SongLook): SongFrame = when (look) {
    SongLook.Room -> SongFrame(70.dp, 82.dp, 6.dp, 8.dp, cover = 56.dp, start = 9.dp, end = 24.dp, join = 7.dp, 5.dp, 12.dp, 1.14f, grounded = true)
    SongLook.Ribbon -> SongFrame(73.dp, 73.dp, 0.dp, 0.dp, cover = 72.dp, start = 0.dp, end = 28.dp, join = 8.dp, 14.dp, 16.dp, 1f, grounded = false)
    else -> SongFrame(72.dp, 84.dp, 5.dp, 7.dp, cover = 72.dp, start = 0.dp, end = 26.dp, join = 7.dp, 6.dp, 8.dp, 1f, grounded = true)
}

private val SongMotion = spring<Float>(dampingRatio = 0.62f, stiffness = 340f)

@Composable
private fun songShare(on: Boolean): Float = settledFloat(if (on) 1f else 0f, SongMotion)

// A rounded square on its way to a cookie, for the cover of the song that plays.
private data class CoverMorph(private val share: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = SquareToCookie.toPath(share)
        path.transform(Matrix().apply { scale(size.width, size.height) })
        return Outline.Generic(path)
    }
}

private val SquareToCookie by lazy { Morph(MaterialShapes.Square, MaterialShapes.Cookie9Sided) }

/** A song of a joined list in one of the lab's looks. [modifier] carries what a screen reader hears. */
@Composable
internal fun LabTrackRow(t: TauonTrack, endpoint: ServerEndpoint?, look: SongLook, current: Boolean, playing: Boolean, ready: Boolean,
    place: GroupPlace, beside: Int, modifier: Modifier, subtitle: String, actions: (() -> Unit)?, play: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val frame = remember(look) { songFrame(look) }
    val at = songShare(current)
    val top = songShare(place.startsGroup || beside == 1)
    val bottom = songShare(place.endsGroup || beside == -1)
    val share = at.coerceIn(0f, 1f)
    val height = lerp(frame.height, frame.playing, at)
    val pill = height / 2
    fun corner(ends: Float) = lerp(lerp(frame.join, frame.end, ends), pill, share).coerceAtLeast(0.dp)
    val upper = corner(top)
    val lower = corner(bottom)
    val rtl = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val ink = if (!frame.grounded) lerp(colors.onSurface, colors.primary, share) else lerp(colors.onSurface, colors.onSecondaryContainer, share)
    val soft = if (!frame.grounded) colors.onSurfaceVariant else lerp(colors.onSurfaceVariant, colors.onSecondaryContainer.copy(alpha = 0.8f), share)
    val shape = if (frame.grounded) RoundedCornerShape(upper, upper, lower, lower) else RoundedCornerShape(frame.end)
    Row(modifier.fillMaxWidth().padding(start = GROUP_INSET, end = GROUP_INSET,
            top = (if (place.startsGroup) 0.dp else frame.above * at).coerceAtLeast(0.dp), bottom = (frame.below * at).coerceAtLeast(0.dp))
        .heightIn(min = height).clip(shape)
        .background(if (frame.grounded) lerp(colors.surfaceContainerLow, colors.secondaryContainer, share) else Color.Transparent)
        .combinedClickable(enabled = t.playable && ready, onLongClick = actions, onClick = play),
        verticalAlignment = Alignment.CenterVertically) {
        val coverShape = when (look) {
            SongLook.Room -> CoverMorph(share)
            else -> {
                val round = frame.cover / 2
                // The ribbon's covers are joined to each other, the others only to their row's edge.
                val inner = if (look == SongLook.Ribbon) null else lerp(frame.join, round, share).coerceAtLeast(0.dp)
                val first = if (look == SongLook.Ribbon) lerp(lerp(frame.join, frame.end, top), round, share).coerceAtLeast(0.dp) else upper.coerceAtMost(round)
                val last = if (look == SongLook.Ribbon) lerp(lerp(frame.join, frame.end, bottom), round, share).coerceAtLeast(0.dp) else lower.coerceAtMost(round)
                RoundedCornerShape(first, inner ?: first, inner ?: last, last)
            }
        }
        Box(Modifier.padding(start = frame.start).size(frame.cover).graphicsLayer {
            translationX = frame.coverShift.toPx() * at * rtl
            scaleX = 1f + (frame.coverGrowth - 1f) * at
            scaleY = scaleX
            this.shape = coverShape
            clip = true
        }, contentAlignment = Alignment.Center) {
            Artwork(endpoint?.url("/api1/pic/medium/${t.id}"), Modifier.fillMaxSize(), t.coverSeed())
            if (share > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = share }.background(Color.Black.copy(alpha = 0.42f)),
                contentAlignment = Alignment.Center) { NowPlayingBars(playing, color = Color.White) }
        }
        // The shift is padding on the other side as well, so the length stays clear of the menu button.
        val shift = (frame.textShift * at).coerceAtLeast(0.dp)
        Column(Modifier.weight(1f).padding(start = 15.dp + shift, end = if (actions == null) 16.dp else 0.dp, top = 8.dp, bottom = 8.dp)) {
            Text(t.title.ifBlank { "Untitled" }, color = ink, fontSize = 18.sp, lineHeight = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (current) FontWeight.Bold else FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(subtitle, color = soft, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 12.dp))
                Text(formatTime(t.durationMs), color = soft, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1, softWrap = false)
            }
        }
        actions?.let { SongMenuButton(t.title, t.artist, soft, it) }
    }
}
