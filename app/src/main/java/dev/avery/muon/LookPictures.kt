package dev.avery.muon

import android.os.Build
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A choice shown as pictures. The chosen one has a ring and a bold name. */
@Composable
internal fun <T> PictureChoices(options: List<T>, chosen: T, label: (T) -> String, enabled: (T) -> Boolean = { true },
    choose: (T) -> Unit, picture: CacheDrawScope.(T) -> DrawResult) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            val on = option == chosen
            val ring by animateDpAsState(if (on) 3.dp else 0.dp, motionSpatialFull(), label = "picture ring")
            Column(Modifier.weight(1f).clip(PictureShape).selectable(on, enabled = enabled(option), role = Role.RadioButton) { choose(option) }
                .alpha(if (enabled(option)) 1f else 0.38f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(84.dp).then(if (ring > 0.dp) Modifier.border(ring, colors.primary, PictureShape) else Modifier)
                    .padding(PictureInset).clip(RoundedCornerShape(15.dp))) {
                    Box(Modifier.fillMaxSize().drawWithCache { picture(option) })
                }
                Text(label(option), style = MaterialTheme.typography.labelLarge, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    textAlign = TextAlign.Center, maxLines = 1, softWrap = false, modifier = Modifier.padding(vertical = 6.dp),
                    autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize))
            }
        }
    }
}

private val PictureShape = RoundedCornerShape(20.dp)
private val PictureInset = 5.dp

/** Each bar over a small album grid, through the same blur and lens as the real one, with the glass as it is tuned. */
@Composable
internal fun BarSurfacePictures(appearance: AppearanceSettings, options: List<BarSurface>, shown: BarSurface, frosted: Boolean) {
    val colors = MaterialTheme.colorScheme
    val floating = appearance.navBar == NavBarStyle.Floating
    val dark = colors.background.luminance() < 0.5f
    val glass = appearance.liquid
    PictureChoices(options, shown, ::barSurfaceLabel, enabled = { it != BarSurface.Frosted && it != BarSurface.Liquid || frosted },
        choose = appearance::chooseBarSurface) { surface ->
        val inset = if (floating) 5.dp.toPx() else 0f
        val bar = Rect(inset, size.height - inset - BAR_PICTURE.toPx(), size.width - inset, size.height - inset)
        val radius = if (floating) bar.height / 2f else 0f
        val edge = Path().apply { addRoundRect(RoundRect(bar, CornerRadius(radius))) }
        val through = obtainGraphicsLayer()
        through.record { drawAlbums(colors) }
        if (surface == BarSurface.Frosted) through.renderEffect = 4.5.dp.toPx().let { BlurEffect(it, it, TileMode.Clamp) }
        if (surface == BarSurface.Liquid && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            through.renderEffect = LiquidLens().effect(LensKey(glass, listOf(GlassPane(bar, radius)), null, density * BAR_SCALE, dark)).asComposeRenderEffect()
        val rim = liquidRim(glass, dark)
        onDrawBehind {
            drawAlbums(colors)
            clipPath(edge) { drawLayer(through) }
            drawPath(edge, colors.surfaceContainerHigh, alpha = when (surface) {
                BarSurface.Liquid -> glass.tint
                // Less than on the real bar, which has room to show its blur through more.
                BarSurface.Frosted -> 0.4f
                BarSurface.Tinted -> 0.8f
                BarSurface.Solid -> 1f
            })
            if (surface == BarSurface.Liquid) translate(bar.left, bar.top) { drawRoundRect(rim.brush, size = bar.size, cornerRadius = CornerRadius(radius), style = Stroke(rim.width.toPx())) }
            val tab = bar.width / 3f
            val gap = 3.dp.toPx()
            drawRoundRect(colors.onSurface, Offset(bar.left + gap, bar.top + gap), Size(tab, bar.height - 2 * gap), CornerRadius(bar.height), alpha = 0.22f)
            for (i in 0..2) drawCircle(colors.onSurface, 3.dp.toPx(), Offset(bar.left + tab * (i + 0.5f) + if (i == 0) gap else 0f, bar.center.y), alpha = if (i == 0) 1f else 0.65f)
        }
    }
}

private val BAR_PICTURE = 26.dp
// A real bar's tabs are 60 dp high, so the glass over this one is that much finer.
private const val BAR_SCALE = 26f / 60f

private fun DrawScope.drawAlbums(colors: ColorScheme) {
    drawRect(colors.background)
    val covers = listOf(colors.primary to colors.primaryContainer, colors.secondaryContainer to colors.secondary, colors.tertiary to colors.tertiaryContainer)
    val gap = 2.5.dp.toPx()
    val side = (size.width - 2 * gap) / 3f
    for (i in 0 until 9) {
        val row = i / 3
        val (ground, mark) = covers[(i + row) % 3]
        val at = Offset(i % 3 * (side + gap), row * (side + gap))
        drawRoundRect(ground, at, Size(side, side), CornerRadius(4.dp.toPx()))
        drawCircle(mark, side * 0.27f, at + Offset(side * if (i % 2 == 0) 0.4f else 0.62f, side * 0.45f))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BackdropPictures(appearance: AppearanceSettings) {
    val colors = MaterialTheme.colorScheme
    val hills = rememberHillColors()
    val nine = MaterialShapes.Cookie9Sided.toShape()
    val four = MaterialShapes.Clover4Leaf.toShape()
    PictureChoices(BackdropStyle.entries, appearance.backdropStyle, ::backdropStyleLabel, choose = appearance::chooseBackdropStyle) { style ->
        onDrawBehind {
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
}
