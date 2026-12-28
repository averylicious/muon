package dev.avery.muon

import android.os.Build
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toIntSize
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sin

/** A choice shown as pictures. The chosen one has a ring and a bold name. */
@Composable
internal fun <T> PictureChoices(options: List<T>, chosen: T, label: (T) -> String, height: Dp, enabled: (T) -> Boolean = { true },
    choose: (T) -> Unit, picture: CacheDrawScope.(T) -> DrawResult) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { option ->
            val on = option == chosen
            val ring by animateDpAsState(if (on) 3.dp else 0.dp, motionSpatialFull(), label = "picture ring")
            Column(Modifier.weight(1f).clip(PictureShape).selectable(on, enabled = enabled(option), role = Role.RadioButton) { choose(option) }
                .alpha(if (enabled(option)) 1f else 0.38f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(height).then(if (ring > 0.dp) Modifier.border(ring, colors.primary, PictureShape) else Modifier)
                    .padding(PictureInset).clip(RoundedCornerShape(15.dp))) {
                    Box(Modifier.fillMaxSize().drawWithCache { picture(option) })
                }
                FittedLabel(label(option), MaterialTheme.typography.labelLarge.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.Medium), Modifier.padding(vertical = 6.dp))
            }
        }
    }
}

/** One line that shrinks, rather than being cut off, where large text leaves it no room. */
@Composable
internal fun FittedLabel(text: String, style: TextStyle, modifier: Modifier = Modifier) =
    Text(text, modifier, style = style, textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = style.fontSize))

private val PictureShape = RoundedCornerShape(20.dp)
private val PictureInset = 5.dp

// Every motion in the pictures repeats a whole number of times in this, so the loop has no seam.
private const val LOOP_SEC = 120f

/** Whether Now Playing is over the app's screens, so what moves on them need not. */
internal val LocalCovered = staticCompositionLocalOf<() -> Boolean> { { false } }

// Read only while drawing. Stands still where the system has animations off, and while covered.
@Composable
internal fun pictureClock(): State<Float> {
    val context = LocalContext.current
    val covered = LocalCovered.current
    val seconds = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(context, covered) {
        if (!systemAnimationsOn(context)) return@LaunchedEffect
        while (true) {
            snapshotFlow { covered() }.first { !it }
            var last = withFrameNanos { it }
            while (!covered()) {
                val now = withFrameNanos { it }
                if (now - last < HELD_FRAME_NANOS) continue
                seconds.floatValue = (seconds.floatValue + (now - last) / 1e9f) % LOOP_SEC
                last = now
            }
        }
    }
    return seconds
}

private fun swing(clock: Float, seconds: Float, phase: Float = 0f): Float = sin((clock / seconds + phase) * 2f * PI.toFloat())

private class Tile(val shape: Shape, val ground: Color, val mark: Color)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun rememberTiles(): List<Tile> {
    val colors = MaterialTheme.colorScheme
    val shapes = listOf(MaterialShapes.Cookie9Sided.toShape(), MaterialShapes.Clover4Leaf.toShape(), MaterialShapes.Pentagon.toShape(), MaterialShapes.Cookie12Sided.toShape())
    return remember(colors) {
        listOf(Tile(shapes[0], colors.primary, colors.primaryContainer), Tile(shapes[1], colors.secondaryContainer, colors.secondary),
            Tile(shapes[2], colors.tertiary, colors.tertiaryContainer), Tile(shapes[3], colors.primaryContainer, colors.primary))
    }
}

/** Each bar over tiles that slide past, through the same blur and lens as the real one, with the glass as it is tuned. */
@Composable
internal fun BarSurfacePictures(glass: LiquidGlass, floating: Boolean, options: List<BarSurface>, shown: BarSurface, frosted: Boolean, choose: (BarSurface) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val tiles = rememberTiles()
    val clock = pictureClock()
    PictureChoices(options, shown, ::barSurfaceLabel, height = 116.dp, enabled = { it != BarSurface.Frosted && it != BarSurface.Liquid || frosted },
        choose = choose) { surface ->
        val inset = if (floating) 5.dp.toPx() else 0f
        val bar = Rect(inset, size.height - inset - BAR_PICTURE.toPx(), size.width - inset, size.height - inset)
        val radius = if (floating) bar.height / 2f else 0f
        val edge = Path().apply { addRoundRect(RoundRect(bar, CornerRadius(radius))) }
        val mark = Size(44.dp.toPx(), 44.dp.toPx())
        val outlines = tiles.map { it.shape.createOutline(mark, layoutDirection, this) }
        val through = if (surface == BarSurface.Liquid || surface == BarSurface.Frosted) obtainGraphicsLayer() else null
        if (surface == BarSurface.Frosted) through?.renderEffect = 4.5.dp.toPx().let { BlurEffect(it, it, TileMode.Clamp) }
        if (surface == BarSurface.Liquid && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            through?.renderEffect = LiquidLens().effect(LensKey(glass, listOf(GlassPane(bar, radius)), null, density * BAR_SCALE, dark)).asComposeRenderEffect()
        val rim = liquidRim(glass, dark)
        // Recorded while drawing with the drawing scope's own density, a layer asks that scope for it and never returns.
        val own = Density(density, fontScale)
        onDrawBehind {
            val at = clock.value
            drawTiles(tiles, outlines, mark, colors.background, at)
            if (through != null) {
                through.record(own, layoutDirection, size.toIntSize()) { drawTiles(tiles, outlines, mark, colors.background, at) }
                clipPath(edge) { drawLayer(through) }
            }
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
            for (i in 0..2) drawCircle(colors.onSurface, 2.5.dp.toPx(), Offset(bar.left + tab * (i + 0.5f) + if (i == 0) gap else 0f, bar.center.y), alpha = if (i == 0) 1f else 0.65f)
        }
    }
}

private val BAR_PICTURE = 27.dp
// A real bar's tabs are 60 dp high, so the glass over this one is that much finer.
private const val BAR_SCALE = 27f / 60f
private const val TILES_SEC = 12f

private fun DrawScope.drawTiles(tiles: List<Tile>, outlines: List<Outline>, mark: Size, ground: Color, clock: Float) {
    drawRect(ground)
    val inset = 4.dp.toPx()
    val tall = 62.dp.toPx()
    val step = tall + inset
    val rolled = clock / TILES_SEC % 1f * step * tiles.size
    var n = (rolled / step).toInt()
    var y = inset + n * step - rolled
    while (y < size.height) {
        val tile = tiles[n % tiles.size]
        drawRoundRect(tile.ground, Offset(inset, y), Size(size.width - 2 * inset, tall), CornerRadius(13.dp.toPx()))
        translate((size.width - mark.width) / 2f, y + (tall - mark.height) / 2f) { drawOutline(outlines[n % tiles.size], tile.mark) }
        n++
        y += step
    }
}

// The backdrops are drawn in units of a picture this size, scaled to cover the real one.
private val BACKDROP_PICTURE = Size(72f, 88f)
private const val TOPO_MARGIN = 10f

private class Drifter(val shape: Int, val radius: Float, val x: Float, val y: Float, val turnSec: Float)

// Some leave the frame, so no corner is bare.
private val DRIFTERS = listOf(Drifter(0, 19f, 23f, 27f, 24f), Drifter(1, 17f, 52f, 60f, -40f), Drifter(2, 12f, 64f, 16f, -30f),
    Drifter(3, 13f, 13f, 72f, 30f), Drifter(0, 9f, 74f, 88f, 24f))

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BackdropPictures(chosen: BackdropStyle, height: Dp, choose: (BackdropStyle) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val topo = painterResource(R.drawable.picture_topo)
    val shapes = listOf(MaterialShapes.Cookie9Sided.toShape(), MaterialShapes.Clover4Leaf.toShape(), MaterialShapes.Cookie12Sided.toShape(), MaterialShapes.Pentagon.toShape())
    val clock = pictureClock()
    PictureChoices(BackdropStyle.entries, chosen, ::backdropStyleLabel, height, choose = choose) { style ->
        val ground = Brush.linearGradient(listOf(lerp(colors.surface, colors.primaryContainer, 0.75f), colors.surface))
        val fit = maxOf(size.width / BACKDROP_PICTURE.width, size.height / BACKDROP_PICTURE.height)
        val line = Stroke(1.7f)
        val drifters = DRIFTERS.map { shapes[it.shape].createOutline(Size(it.radius * 2, it.radius * 2), layoutDirection, this) }
        val hill = wavyCircle(60f, 14f, 27f, 2.3f, 9)
        val rings = List(7) { wavyCircle(60f, 14f, 27f + 9.5f * (it + 1), 1.9f - 0.16f * (it + 1), 9, 0.32f * (it + 1)) }
        onDrawBehind {
            val at = clock.value
            drawRect(ground)
            // At its real size: a vector is kept as a bitmap, which scaling up would blur.
            if (style == BackdropStyle.Topographic) translate((-TOPO_MARGIN + 4f * swing(at, 12f)) * fit, (-TOPO_MARGIN + 4f * swing(at, 15f, 0.3f)) * fit) {
                with(topo) { draw(Size(BACKDROP_PICTURE.width + 2 * TOPO_MARGIN, BACKDROP_PICTURE.height + 2 * TOPO_MARGIN) * fit, colorFilter = ColorFilter.tint(colors.primary)) }
            } else withTransform({
                translate((size.width - BACKDROP_PICTURE.width * fit) / 2f, (size.height - BACKDROP_PICTURE.height * fit) / 2f)
                scale(fit, fit, Offset.Zero)
            }) {
                when (style) {
                    BackdropStyle.Static -> {
                        blot(colors.primary, 0.7f, 14f + 9f * swing(at, 10f), 20f + 7f * swing(at, 12f), 46f)
                        blot(colors.tertiary, 0.5f, 60f + 8f * swing(at, 12f, 0.4f), 52f + 9f * swing(at, 8f, 0.2f), 42f)
                        blot(colors.primaryContainer, 0.95f, 18f + 7f * swing(at, 8f, 0.7f), 84f + 6f * swing(at, 10f, 0.5f), 36f)
                    }
                    BackdropStyle.Topographic -> Unit
                    BackdropStyle.Shapes -> DRIFTERS.forEachIndexed { i, shape ->
                        rotate(at / shape.turnSec * 360f, Offset(shape.x, shape.y)) {
                            translate(shape.x - shape.radius, shape.y - shape.radius) {
                                drawOutline(drifters[i], colors.primary, alpha = 0.2f)
                                drawOutline(drifters[i], colors.primary, style = line)
                            }
                        }
                    }
                    BackdropStyle.Hills -> {
                        rings.forEachIndexed { i, ring -> drawPath(ring, colors.primary, alpha = 0.35f + 0.65f * ripple(at / PICTURE_RIPPLE_SEC - 0.1f * i), style = line) }
                        rotate(at / 40f * 360f, Offset(60f, 14f)) { drawPath(hill, colors.primary) }
                    }
                }
            }
        }
    }
}

private const val PICTURE_RIPPLE_SEC = 4f

private fun ripple(phase: Float): Float {
    val t = phase.mod(1f)
    return if (t < 0.18f) t / 0.18f else (1f - (t - 0.18f) / 0.42f).coerceAtLeast(0f)
}

private fun DrawScope.blot(color: Color, alpha: Float, x: Float, y: Float, radius: Float) =
    drawCircle(Brush.radialGradient(0f to color.copy(alpha = alpha), 0.45f to color.copy(alpha = alpha * 0.7f), 1f to color.copy(alpha = 0f), center = Offset(x, y), radius = radius), radius, Offset(x, y))

private const val TAP_SEC = 5f
internal val CLOSED_LYRICS_PICTURE = 124.dp

/** Where lyrics show on the player, acted out: with [ClosedLyrics.Tap], a finger moves them onto the cover and back. */
@Composable
internal fun ClosedLyricsPictures(chosen: ClosedLyrics, choose: (ClosedLyrics) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val clock = pictureClock()
    val ground = lerp(colors.surface, colors.primaryContainer, 0.25f)
    PictureChoices(ClosedLyrics.entries, chosen, ::closedLyricsLabel, CLOSED_LYRICS_PICTURE, choose = choose) { choice ->
        onDrawBehind {
            val at = clock.value / TAP_SEC % 1f
            val moved = when (choice) {
                ClosedLyrics.Tray, ClosedLyrics.Off -> 0f
                ClosedLyrics.Cover -> 1f
                ClosedLyrics.Tap -> ((at - 0.46f) / 0.08f).coerceIn(0f, 1f) - ((at - 0.94f) / 0.06f).coerceIn(0f, 1f)
            }
            drawRect(ground)
            val side = 9.dp.toPx()
            val wide = size.width - 2 * side
            val cover = Rect(Offset(side, 8.dp.toPx()), Size(wide, 50.dp.toPx()))
            val coverEdge = Path().apply { addRoundRect(RoundRect(cover, CornerRadius(9.dp.toPx()))) }
            drawPath(coverEdge, colors.primaryContainer)
            clipPath(coverEdge) {
                drawCircle(colors.primary, 18.dp.toPx(), Offset(cover.right - 10.dp.toPx(), cover.top + 8.dp.toPx()), alpha = 0.4f)
                drawRect(Color.Black, cover.topLeft, cover.size, alpha = 0.45f * moved)
            }
            words(Color.White, cover.left + 6.dp.toPx(), cover.bottom - 17.dp.toPx(), wide - 12.dp.toPx(), moved)
            strip(colors.onSurface, 0.9f, side, 63.dp.toPx(), wide * 0.46f, 3.dp.toPx())
            strip(colors.onSurface, 0.35f, side, 69.dp.toPx(), wide, 3.dp.toPx())
            val middle = size.width / 2f
            for ((x, w, alpha) in listOf(Triple(-15.dp, 9.dp, 0.5f), Triple(0.dp, 14.dp, 1f), Triple(15.dp, 9.dp, 0.5f)))
                strip(colors.primary, alpha, middle + x.toPx() - w.toPx() / 2f, 76.dp.toPx(), w.toPx(), 9.dp.toPx())
            val tray = size.height - 25.dp.toPx()
            drawRoundRect(colors.primaryContainer, Offset(0f, tray), Size(size.width, 40.dp.toPx()), CornerRadius(9.dp.toPx()))
            val sung = if (choice == ClosedLyrics.Off) 0f else 1f - moved
            words(colors.onPrimaryContainer, side, tray + 7.dp.toPx(), wide, sung)
            drawRoundRect(colors.onPrimaryContainer, Offset(side, tray + 7.dp.toPx()), Size(11.dp.toPx(), 11.dp.toPx()), CornerRadius(3.dp.toPx()), alpha = 0.5f * (1f - sung))
            strip(colors.onPrimaryContainer, 0.5f * (1f - sung), side + 16.dp.toPx(), tray + 11.dp.toPx(), wide * 0.45f, 3.dp.toPx())
            if (choice == ClosedLyrics.Tap) {
                val touch = (((at - 0.34f) / 0.06f).coerceIn(0f, 1f) - ((at - 0.46f) / 0.08f).coerceIn(0f, 1f))
                val finger = (9f + 6f * (1f - touch)).dp.toPx()
                drawCircle(Color.White, finger, cover.center, alpha = 0.55f * touch)
                drawCircle(Color.White, finger, cover.center, alpha = touch, style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}

private const val SUNG_SEC = 1.6f
private val SUNG_WIDTHS = floatArrayOf(0.78f, 0.62f, 0.72f, 0.54f, 0.68f)

// How a line looks when it is sung, next to that, and two away.
private class LineSteps(val height: Dp, val away: FloatArray, val wide: FloatArray, val tall: FloatArray, val alpha: FloatArray)

private val STAGE_LINES = LineSteps(17.dp, floatArrayOf(0f, 27f, 40f), floatArrayOf(1f, 0.52f, 0.52f), floatArrayOf(1f, 0.45f, 0.45f), floatArrayOf(1f, 0.45f, 0f))
private val WHEEL_LINES = LineSteps(11.dp, floatArrayOf(0f, 23f, 39f), floatArrayOf(1f, 0.86f, 0.86f), floatArrayOf(1f, 0.75f, 0.45f), floatArrayOf(1f, 0.5f, 0.16f))

private fun FloatArray.between(at: Float): Float = lerp(this[at.toInt().coerceAtMost(2)], this[(at.toInt() + 1).coerceAtMost(2)], at % 1f)

/** Open lyrics moving on a line at a time. */
@Composable
internal fun OpenLyricsPictures(chosen: LyricsLook, choose: (LyricsLook) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val clock = pictureClock()
    val ground = lerp(colors.surface, colors.primaryContainer, 0.25f)
    PictureChoices(listOf(LyricsLook.Stage, LyricsLook.Wheel), chosen, ::lyricsLookLabel, 112.dp, choose = choose) { look ->
        val steps = if (look == LyricsLook.Stage) STAGE_LINES else WHEEL_LINES
        onDrawBehind {
            drawRect(ground)
            val turn = clock.value / SUNG_SEC
            val now = turn.toInt()
            val moved = FastOutSlowInEasing.transform(((turn - now - 0.7f) / 0.3f).coerceIn(0f, 1f))
            for (line in -2..3) {
                val at = line - moved
                val away = abs(at)
                val height = steps.height.toPx() * steps.tall.between(away)
                val y = size.height / 2f + steps.away.between(away).dp.toPx() * at.sign
                val width = size.width * SUNG_WIDTHS[(now + line).mod(SUNG_WIDTHS.size)] * steps.wide.between(away)
                strip(lerp(colors.primary, colors.onSurface, away.coerceAtMost(1f)), steps.alpha.between(away) * (3f - away).coerceIn(0f, 1f), 16.dp.toPx(), y - height / 2f, width, height)
            }
        }
    }
}

private fun DrawScope.strip(color: Color, alpha: Float, x: Float, y: Float, width: Float, height: Float) {
    if (alpha > 0f) drawRoundRect(color, Offset(x, y), Size(width, height), CornerRadius(height / 2f), alpha = alpha)
}

// The line being sung and the one after it.
private fun DrawScope.words(color: Color, x: Float, y: Float, width: Float, alpha: Float) {
    strip(color, alpha, x, y, width * 0.86f, 5.dp.toPx())
    strip(color, alpha * 0.55f, x, y + 9.dp.toPx(), width * 0.58f, 4.dp.toPx())
}
