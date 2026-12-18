package dev.avery.muon

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.graphics.shapes.Morph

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
        path.transform(Matrix().apply { scale(size.width, size.height) })
        path.translate(size.center - path.getBounds().center)
        if (angle != 0f) {
            val c = size.center
            path.translate(-c)
            path.transform(Matrix().apply { rotateZ(angle) })
            path.translate(c)
        }
        return Outline.Generic(path)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun playButtonShape(playing: Boolean): Shape {
    val morph = remember { Morph(MaterialShapes.Cookie9Sided, MaterialShapes.Square) }
    // The spring overshoots, and Morph accepts progress a little outside 0 to 1. Read in
    // createOutline (draw/layer phase) so the 60-frame morph never recomposes its caller.
    val progress = animateFloatAsState(if (playing) 1f else 0f,
        spring(dampingRatio = 0.6f, stiffness = 800f), label = "play morph")
    return remember(morph, progress) {
        MorphShape(morph, { progress.value }, { progress.value * PLAY_MORPH_TURN_DEGREES })
    }
}

/** Anything but a multiple of 90 leaves the square tilted. */
private const val PLAY_MORPH_TURN_DEGREES = 90f
