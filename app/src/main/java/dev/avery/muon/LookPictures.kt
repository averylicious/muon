package dev.avery.muon

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** A choice shown as pictures. The chosen one has a ring and a bold name. */
@Composable
internal fun <T> PictureChoices(options: List<T>, chosen: T, label: (T) -> String, enabled: (T) -> Boolean = { true },
    choose: (T) -> Unit, picture: DrawScope.(T) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            val on = option == chosen
            val ring by animateDpAsState(if (on) 3.dp else 0.dp, motionSpatialFull(), label = "picture ring")
            Column(Modifier.weight(1f).clip(PictureShape).selectable(on, enabled = enabled(option), role = Role.RadioButton) { choose(option) }
                .alpha(if (enabled(option)) 1f else 0.38f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(84.dp).then(if (ring > 0.dp) Modifier.border(ring, colors.primary, PictureShape) else Modifier)
                    .padding(PictureInset).clip(RoundedCornerShape(15.dp))) {
                    Canvas(Modifier.fillMaxSize()) { picture(option) }
                }
                Text(label(option), style = MaterialTheme.typography.labelLarge, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 6.dp))
            }
        }
    }
}

private val PictureShape = RoundedCornerShape(20.dp)
private val PictureInset = 5.dp

@Composable
internal fun BarSurfacePictures(appearance: AppearanceSettings, options: List<BarSurface>, shown: BarSurface, frosted: Boolean) {
    val colors = MaterialTheme.colorScheme
    val floating = appearance.navBar == NavBarStyle.Floating
    PictureChoices(options, shown, ::barSurfaceLabel, enabled = { it != BarSurface.Frosted && it != BarSurface.Liquid || frosted },
        choose = appearance::chooseBarSurface) { surface ->
        drawRect(colors.surfaceContainerLowest)
        val stripe = size.height / 4f
        listOf(colors.primary, colors.tertiaryContainer, colors.secondary, colors.primaryContainer).forEachIndexed { i, color ->
            drawRoundRect(color, Offset(0f, stripe * i), Size(size.width, stripe - 2.dp.toPx()), CornerRadius(4.dp.toPx()))
        }
        val inset = if (floating) 6.dp.toPx() else 0f
        val at = Offset(inset, size.height - inset - BAR_PICTURE.toPx())
        val bar = Size(size.width - 2 * inset, BAR_PICTURE.toPx())
        val corner = CornerRadius(if (floating) bar.height / 2f else 0f)
        drawRoundRect(colors.surface, at, bar, corner, alpha = when (surface) {
            BarSurface.Liquid -> 0.35f
            BarSurface.Frosted -> 0.62f
            BarSurface.Tinted -> 0.86f
            BarSurface.Solid -> 1f
        })
        if (surface == BarSurface.Liquid) drawRoundRect(Color.White, at, bar, corner, alpha = 0.9f, style = Stroke(1.5.dp.toPx()))
    }
}

private val BAR_PICTURE = 26.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BackdropPictures(appearance: AppearanceSettings) {
    val colors = MaterialTheme.colorScheme
    val hills = rememberHillColors()
    val nine = MaterialShapes.Cookie9Sided.toShape()
    val four = MaterialShapes.Clover4Leaf.toShape()
    PictureChoices(BackdropStyle.entries, appearance.backdropStyle, ::backdropStyleLabel, choose = appearance::chooseBackdropStyle) { style ->
        val line = Stroke(1.5.dp.toPx())
        when (style) {
            BackdropStyle.Hills -> drawHills(hills, seed = 0, missing = 1f)
            BackdropStyle.Static -> drawRect(Brush.verticalGradient(listOf(colors.primaryContainer, colors.surfaceContainerLowest)))
            BackdropStyle.Topographic -> {
                drawRect(colors.surfaceContainerLowest)
                for ((x, y, rings) in listOf(Triple(0.3f, 0.36f, 4), Triple(0.84f, 0.86f, 3))) for (ring in 1..rings) {
                    val wide = Size(size.minDimension * 0.24f * ring, size.minDimension * 0.19f * ring)
                    drawOval(colors.primary, Offset(size.width * x - wide.width / 2f, size.height * y - wide.height / 2f), wide, style = line)
                }
            }
            BackdropStyle.Shapes -> {
                drawRect(colors.surfaceContainerLowest)
                for ((shape, x, y) in listOf(Triple(nine, -0.3f, -0.2f), Triple(four, 0.45f, 0.4f))) {
                    val side = Size(size.minDimension * 0.9f, size.minDimension * 0.9f)
                    translate(size.width * x, size.height * y) { drawOutline(shape.createOutline(side, layoutDirection, this), colors.primary, style = line) }
                }
            }
        }
    }
}
