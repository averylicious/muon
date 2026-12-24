package dev.avery.muon

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics

// Of Now Playing's own cover.
internal const val HELD_COVER = 0.74f
internal const val HELD_TITLES = 0.84f
// How much of the library's dimming and blur a whole gesture lifts.
private const val HELD_REVEAL = 0.85f

/** The mini player's own titles and buttons, once the card is close to its shape. */
internal fun heldFaceAlpha(closed: Float): Float = ((closed - 0.55f) / 0.35f).coerceIn(0f, 1f)

/** The sheet's position as the library behind it should see it: what is in hand hides less of it. */
internal fun libraryPosition(position: Float, held: Float): Float = 1f - (1f - HELD_REVEAL * held) * (1f - position)

/** Now Playing's [titles] while Back holds the player, over its panel as [MorphingCover] is. */
@Composable
internal fun MorphingTitles(morph: PlayerMorph, titles: @Composable () -> Unit) {
    val room = with(LocalDensity.current) { morph.titlesRoom.toDp() }
    Box(Modifier.fillMaxSize().clearAndSetSemantics {}.drawWithContent {
        val panel = morph.held()?.panel ?: return@drawWithContent
        clipRect(panel.left, panel.top, panel.right, panel.bottom) { this@drawWithContent.drawContent() }
    }, contentAlignment = AbsoluteAlignment.TopLeft) {
        Box(Modifier.widthIn(max = room).onSizeChanged { morph.titlesSize = it }.graphicsLayer {
            val held = morph.held()
            if (held == null) { alpha = 0f; return@graphicsLayer }
            transformOrigin = TransformOrigin(0f, 0f)
            translationX = held.titles.x
            translationY = held.titles.y
            scaleX = held.titleScale
            scaleY = held.titleScale
            alpha = held.titleAlpha
        }) { titles() }
    }
}
