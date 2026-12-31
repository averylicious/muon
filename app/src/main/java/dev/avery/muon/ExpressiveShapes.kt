package dev.avery.muon

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.rectangle

/**
 * [morph]'s polygons must be normalized (a unit square): the path is scaled to the size asked for.
 * [rotation] is in degrees about the centre.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal class MorphShape(private val morph: Morph, private val progress: () -> Float,
    private val rotation: () -> Float = { 0f }) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val value = progress()
        val angle = rotation()
        val path = morph.toPath(value, Path())
        // Turned before it is stretched, or a button that has grown wider turns taller.
        if (angle != 0f) {
            path.translate(-path.getBounds().center)
            path.transform(Matrix().apply { rotateZ(angle) })
        }
        path.transform(Matrix().apply { scale(size.width, size.height) })
        path.translate(size.center - path.getBounds().center)
        return Outline.Generic(path)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun playButtonShape(playing: Boolean, press: InteractionSource? = null): Shape {
    val morph = remember { Morph(MaterialShapes.Cookie9Sided, MaterialShapes.Square) }
    val tighter = remember { Morph(MaterialShapes.Square, HeldSquare) }
    val held = press?.collectIsPressedAsState()?.value == true
    val rest = if (playing) 1f else 0f
    // The spring overshoots, and Morph accepts progress a little outside 0 to 1. Read in
    // createOutline (draw/layer phase) so the 60-frame morph never recomposes its caller.
    val bounce = spring<Float>(dampingRatio = 0.6f, stiffness = 800f)
    val progress = animateFloatAsState(if (held) 2f else rest, bounce, label = "play morph")
    val turn = animateFloatAsState(rest * PLAY_MORPH_TURN_DEGREES, bounce, label = "play turn")
    // From 1 on it is the square whose corners tighten.
    return remember(morph, progress, turn) {
        val toSquare = MorphShape(morph, { progress.value }, { turn.value })
        val toHeld = MorphShape(tighter, { progress.value - 1f }, { turn.value })
        PickedShape { if (progress.value <= 1f) toSquare else toHeld }
    }
}

private val HeldSquare by lazy { RoundedPolygon.rectangle(1f, 1f, CornerRounding(0.15f), centerX = 0.5f, centerY = 0.5f) }

private class PickedShape(private val pick: () -> Shape) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        pick().createOutline(size, layoutDirection, density)
}

/** Anything but a multiple of 90 leaves the square tilted. */
private const val PLAY_MORPH_TURN_DEGREES = 90f

/** Play on a cover or beside one. */
@Composable
internal fun CookiePlay(label: String, enabled: Boolean, modifier: Modifier, icon: Dp = 20.dp, play: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    FilledIconButton(onClick = play, enabled = enabled, shape = playButtonShape(playing = false, press), interactionSource = press,
        modifier = modifier.semantics { contentDescription = label }) { MuonIcon("play", Modifier.size(icon)) }
}

/**
 * Round, and squarer while [press] is held, as Material's own buttons are given their `shapes`. For what takes only one
 * shape: a chip, a floating button, or glass, whose blur and rim must follow the button's edge.
 */
@Composable
internal fun heldShape(press: InteractionSource): Shape {
    val held by press.collectIsPressedAsState()
    val squared = animateFloatAsState(if (held) 1f else 0f, motionMedium(), label = "held shape")
    return remember(squared) { HeldShape { squared.value } }
}

private val HELD_CORNER = 8.dp

private class HeldShape(private val squared: () -> Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val round = size.minDimension / 2f
        val corner = lerp(round, minOf(round, with(density) { HELD_CORNER.toPx() }), squared())
        return Outline.Rounded(RoundRect(size.toRect(), CornerRadius(corner)))
    }
}
