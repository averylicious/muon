package dev.avery.muon

import android.annotation.SuppressLint
import android.graphics.BlendMode
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SnackbarData
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Android 17 QPR2 (API 37.2) lets a RenderNode blur whatever its window drew behind it, live
 * (`setBackdropRenderEffect`). `SDK_INT_FULL` only exists from Android 16, so it is read behind that check.
 */
@get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.BAKLAVA)
internal val backdropOnThisPhone: Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
        Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.CINNAMON_BUN_2

/** The material of a small floating surface; the bars have [BarSurface]. */
internal enum class GlassLook { Glass, Tinted, Solid }

/**
 * Frosted needs the backdrop: these surfaces float over content Frost records or never sees, so Frost
 * can't draw behind them.
 */
internal fun glassLook(surface: BarSurface, backdrop: Boolean): GlassLook = when (surface) {
    BarSurface.Frosted, BarSurface.Liquid -> if (backdrop) GlassLook.Glass else GlassLook.Solid
    BarSurface.Tinted -> GlassLook.Tinted
    BarSurface.Solid -> GlassLook.Solid
}

/**
 * Adds nothing without [backdropOnThisPhone]. Put it before the element's own background, which then
 * tints the blur. [saturation] 1 leaves the colour as it is.
 *
 * The backdrop only sees this window, so it does nothing inside a dialog, sheet or menu, and an ancestor
 * drawn offscreen (a fade in progress, the library blurred behind the song menu) blanks it while that lasts.
 * It re-blurs every frame, so keep it to small surfaces.
 */
internal fun Modifier.backdropBlur(blur: BlurRadiusSpec, shape: Shape, enabled: Boolean = true, saturation: Float = 1f): Modifier =
    if (!enabled || !backdropOnThisPhone) this else drawWithCache {
        val backdrop = Backdrop(blur.createRenderEffect(size, this).asAndroidRenderEffect(), saturation)
        val outline = shape.createOutline(size, layoutDirection, this)
        val edge = Path().apply { addOutline(outline) }
        onDrawBehind { backdrop.draw(this, outline, edge) }
    }

/**
 * Uniform backdrop blur faded out downwards by [searchFadeStops], or upwards [fromBottom], keeping Skia's
 * downsampled blur where [BlurRadiusSpec.verticalGradient] runs full-resolution shader passes. Crossfades
 * over the sharp page rather than narrowing the blur radius.
 */
internal fun Modifier.fadedBackdropBlur(radius: Dp, holdUntil: Float, enabled: Boolean = true,
    fromBottom: Boolean = false): Modifier =
    if (!enabled || !backdropOnThisPhone) this else drawWithCache {
        val px = radius.toPx()
        if (px <= 0f || size.width <= 0f || size.height <= 0f) return@drawWithCache onDrawBehind {}
        val (colors, positions) = searchFadeStops(holdUntil)
        val (start, end) = if (fromBottom) size.height to 0f else 0f to size.height
        val fade = RenderEffect.createShaderEffect(LinearGradient(0f, start, 0f, end, colors, positions, Shader.TileMode.CLAMP))
        // DST_IN keeps the blur (dst) where the gradient (src) is opaque.
        val backdrop = Backdrop(RenderEffect.createBlendModeEffect(
            RenderEffect.createBlurEffect(px, px, Shader.TileMode.CLAMP), fade, BlendMode.DST_IN), 1f)
        val outline = RectangleShape.createOutline(size, layoutDirection, this)
        val edge = Path().apply { addOutline(outline) }
        onDrawBehind { backdrop.draw(this, outline, edge) }
    }

/**
 * Black at full alpha from the top to [holdUntil] (a share of the height, strictly inside 0 to 1), then
 * eased out to transparent at the bottom.
 */
internal fun searchFadeStops(holdUntil: Float): Pair<IntArray, FloatArray> {
    require(holdUntil > 0f && holdUntil < 1f) { "holdUntil $holdUntil is outside (0, 1)" }
    val fade = (1..SEARCH_FADE_STEPS).map { it.toFloat() / SEARCH_FADE_STEPS }
    val positions = floatArrayOf(0f, holdUntil) + fade.map { holdUntil * (1f - it) + it }
    val alphas = floatArrayOf(1f, 1f) + fade.map { 1f - it * it * (3f - 2f * it) }
    return IntArray(alphas.size) { (alphas[it] * 255f).roundToInt() shl 24 } to positions
}

private const val SEARCH_FADE_STEPS = 5

/**
 * Several shapes behind one backdrop node: the window is copied and blurred once a frame for all of them,
 * where a node each copies it once each. Members ([backdropMember]) are positioned inside the host
 * ([backdropGroup]), which draws before them.
 */
internal class BackdropGroup {
    internal var host: DrawModifierNode? = null
    internal val members = mutableListOf<BackdropMemberNode>()
    internal var pill: BackdropPillNode? = null

    fun invalidate() {
        host?.invalidateDraw()
    }
}

internal fun Modifier.backdropMember(group: BackdropGroup?, shape: Shape): Modifier = backdropMember(group, FixedShape(shape))

// A lambda would never equal the last one, so every recomposition would redraw the group.
private data class FixedShape(val shape: Shape) : () -> Shape {
    override fun invoke() = shape
}

/** [shape] is read while drawing. */
internal fun Modifier.backdropMember(group: BackdropGroup?, shape: () -> Shape): Modifier =
    if (group == null || !backdropOnThisPhone) this else then(BackdropMemberElement(group, shape))

/** A lens inside a member, for glass only: it moves over the group's one pane and adds none. [corner] and [strength],
 * a [GlassPill]'s, are read while drawing. */
internal fun Modifier.backdropPill(group: BackdropGroup?, corner: () -> Dp, strength: () -> Float): Modifier =
    if (group == null || !backdropOnThisPhone) this else then(BackdropPillElement(group, corner, strength))

private data class BackdropPillElement(val group: BackdropGroup, val corner: () -> Dp, val strength: () -> Float) : ModifierNodeElement<BackdropPillNode>() {
    override fun create() = BackdropPillNode(group, corner, strength)
    override fun update(node: BackdropPillNode) = node.update(group, corner, strength)
}

internal class BackdropPillNode(private var group: BackdropGroup, corner: () -> Dp, strength: () -> Float) : Modifier.Node(), GlobalPositionAwareModifierNode {
    var corner = corner
        private set
    var strength = strength
        private set
    var coordinates: LayoutCoordinates? = null
        private set

    override fun onAttach() { group.pill = this }

    override fun onDetach() {
        leave()
        coordinates = null
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        group.invalidate()
    }

    fun update(group: BackdropGroup, corner: () -> Dp, strength: () -> Float) {
        if (group !== this.group) {
            leave()
            this.group = group
            if (isAttached) group.pill = this
        }
        this.corner = corner
        this.strength = strength
        group.invalidate()
    }

    private fun leave() {
        if (group.pill === this) group.pill = null
        group.invalidate()
    }
}

/** With [glass] its lens replaces the plain blur of [radius]; [dark] is for the lens only. */
internal fun Modifier.backdropGroup(group: BackdropGroup?, radius: Dp, saturation: Float = 1f, glass: LiquidGlass? = null,
    dark: Boolean = false): Modifier =
    if (group == null || !backdropOnThisPhone) this else then(BackdropGroupElement(group, radius, saturation, glass, dark))

/** The smallest rect holding every rect with an area, or null when none has one. */
internal fun unionOf(rects: List<Rect>): Rect? = rects.filter { it.width > 0f && it.height > 0f }
    .reduceOrNull { a, b -> Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }

/**
 * Single rounded rect matching [placed] when one bar stands alone or two joined bars meet flush with
 * square inner corners. Returning a single rect lets Skia clip analytically on the GPU instead of
 * rasterizing a compound path mask.
 */
internal fun singleJoinedRoundRect(placed: List<Pair<Rect, RoundRect>>): RoundRect? {
    if (placed.size == 1) {
        val (rect, rr) = placed[0]
        return RoundRect(
            Rect(rect.left + rr.left, rect.top + rr.top, rect.left + rr.right, rect.top + rr.bottom),
            rr.topLeftCornerRadius, rr.topRightCornerRadius, rr.bottomRightCornerRadius, rr.bottomLeftCornerRadius,
        )
    }
    if (placed.size != 2) return null
    val sorted = placed.sortedBy { it.first.top }
    val (upperRect, upper) = sorted[0]
    val (lowerRect, lower) = sorted[1]
    if (lowerRect.top - upperRect.bottom >= 0.5f || upperRect.left != lowerRect.left || upperRect.right != lowerRect.right) return null
    if (upper.bottomLeftCornerRadius != CornerRadius.Zero || upper.bottomRightCornerRadius != CornerRadius.Zero ||
        lower.topLeftCornerRadius != CornerRadius.Zero || lower.topRightCornerRadius != CornerRadius.Zero) return null
    return RoundRect(
        Rect(upperRect.left + upper.left, upperRect.top + upper.top, upperRect.left + upper.right, lowerRect.top + lower.bottom),
        upper.topLeftCornerRadius, upper.topRightCornerRadius, lower.bottomRightCornerRadius, lower.bottomLeftCornerRadius,
    )
}

/** Bounds in host coordinates covering a shadow blurred by [blurRadiusPx] and shifted by [offsetYPx]. */
internal fun shadowLayerBounds(union: Rect, blurRadiusPx: Float, offsetYPx: Float): IntRect {
    val pad = ceil(blurRadiusPx * 2.5f).toInt()
    val dyTop = minOf(0, floor(offsetYPx).toInt())
    val dyBottom = maxOf(0, ceil(offsetYPx).toInt())
    return IntRect(
        floor(union.left).toInt() - pad,
        floor(union.top).toInt() - pad + dyTop,
        ceil(union.right).toInt() + pad,
        ceil(union.bottom).toInt() + pad + dyBottom,
    )
}

private data class BackdropMemberElement(val group: BackdropGroup, val shape: () -> Shape) : ModifierNodeElement<BackdropMemberNode>() {
    override fun create() = BackdropMemberNode(group, shape)
    override fun update(node: BackdropMemberNode) = node.update(group, shape)
}

internal class BackdropMemberNode(private var group: BackdropGroup, shape: () -> Shape) : Modifier.Node(), GlobalPositionAwareModifierNode {
    var shape = shape
        private set
    var coordinates: LayoutCoordinates? = null
        private set

    override fun onAttach() {
        group.members += this
    }

    override fun onDetach() {
        group.members -= this
        coordinates = null
        group.invalidate()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        group.invalidate()
    }

    fun update(group: BackdropGroup, shape: () -> Shape) {
        if (group !== this.group) {
            this.group.members -= this
            this.group.invalidate()
            this.group = group
            if (isAttached) group.members += this
        }
        this.shape = shape
        group.invalidate()
    }
}

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
private data class BackdropGroupElement(val group: BackdropGroup, val radius: Dp, val saturation: Float, val glass: LiquidGlass?,
    val dark: Boolean) : ModifierNodeElement<BackdropGroupNode>() {
    override fun create() = BackdropGroupNode(group, radius, saturation, glass, dark)
    override fun update(node: BackdropGroupNode) = node.update(group, radius, saturation, glass, dark)
}

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
private class BackdropGroupNode(private var group: BackdropGroup, private var radius: Dp, private var saturation: Float,
    private var glass: LiquidGlass?, private var dark: Boolean) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private data class ShadowKey(val panes: List<GlassPane>, val dark: Boolean, val density: Float, val outlines: List<Pair<Rect, Outline>>)

    private var coordinates: LayoutCoordinates? = null
    private var backdrop: Backdrop? = null
    private var backdropDensity = 0f
    private var lens: LiquidLens? = null
    private var lensKey: LensKey? = null
    private val shadow = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var shadowNode: RenderNode? = null
    private var shadowKey: ShadowKey? = null
    private var shadowOrigin = IntOffset.Zero
    private var cachedOutlines: List<Pair<Rect, Outline>>? = null
    private val edge = Path()
    private val outline = Path()
    private val shape = android.graphics.Path()

    override fun onAttach() {
        group.host = this
    }

    override fun onDetach() {
        if (group.host === this) group.host = null
        coordinates = null
        shadowNode?.discardDisplayList()
        shadowNode = null
        shadowKey = null
        cachedOutlines = null
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        invalidateDraw()
    }

    fun update(group: BackdropGroup, radius: Dp, saturation: Float, glass: LiquidGlass?, dark: Boolean) {
        var changed = glass != this.glass || dark != this.dark
        if ((glass == null) != (this.glass == null)) {
            backdrop = null; lensKey = null
            shadowNode?.discardDisplayList(); shadowNode = null; shadowKey = null
        }
        this.glass = glass
        this.dark = dark
        if (group !== this.group) {
            if (this.group.host === this) this.group.host = null
            this.group = group
            if (isAttached) group.host = this
            changed = true
        }
        if (radius != this.radius || saturation != this.saturation) {
            this.radius = radius
            this.saturation = saturation
            backdrop = null
            changed = true
        }
        if (changed) invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        val host = coordinates?.takeIf { it.isAttached }
        val placed = if (host == null) emptyList() else group.members.mapNotNull { member ->
            member.coordinates?.takeIf { it.isAttached }?.let { coords ->
                val rect = host.localBoundingBoxOf(coords, clipBounds = false)
                if (rect.width > 0f && rect.height > 0f) rect to member.shape() else null
            }
        }
        val union = unionOf(placed.map { it.first })
        if (union != null) {
            val outlines = placed.map { (rect, memberShape) -> rect to memberShape.createOutline(rect.size, layoutDirection, this) }
            val cacheable = outlines.all { it.second !is Outline.Generic }
            if (!cacheable || outlines != cachedOutlines) {
                edge.rewind()
                val single = if (outlines.all { it.second is Outline.Rounded }) {
                    singleJoinedRoundRect(outlines.map { (rect, memberOutline) -> rect to (memberOutline as Outline.Rounded).roundRect })
                } else null
                if (single != null) edge.addOutline(Outline.Rounded(single))
                else for ((rect, memberOutline) in outlines) {
                    outline.rewind()
                    outline.addOutline(memberOutline)
                    edge.addPath(outline, rect.topLeft)
                }
                // The node's outline is in its own coordinates, which start at the union's corner.
                shape.set(edge.asAndroidPath())
                shape.offset(-union.left, -union.top)
                cachedOutlines = if (cacheable) outlines else null
            }
            val liquid = glass
            if (liquid != null) {
                val panes = placed.map { (rect, shape) -> GlassPane(rect.translate(-union.topLeft), cornerRadius(rect, shape)) }
                val whole = panes.joined()
                castShadow(union, whole.map { it.copy(bounds = it.bounds.translate(union.topLeft)) }, outlines, cacheable)
                val key = LensKey(liquid, whole, pill(host, union), density, dark)
                if (backdrop == null || key != lensKey) {
                    val effect = (lens ?: LiquidLens().also { lens = it }).effect(key)
                    backdrop?.replace(effect) ?: run { backdrop = Backdrop(effect, 1f) }
                    lensKey = key
                }
            } else if (backdrop == null || backdropDensity != density) {
                backdrop = Backdrop(BlurRadiusSpec.uniform(radius).createRenderEffect(size, this).asAndroidRenderEffect(), saturation)
                backdropDensity = density
            }
            backdrop?.draw(this, union, edge, shape)
        }
        drawContent()
    }

    private fun ContentDrawScope.pill(host: LayoutCoordinates?, union: Rect): GlassPill? {
        val node = group.pill?.takeIf { it.strength() > 0f } ?: return null
        val coords = node.coordinates?.takeIf { it.isAttached } ?: return null
        val rect = host?.localBoundingBoxOf(coords, clipBounds = false)?.takeIf { it.width > 0f && it.height > 0f } ?: return null
        return GlassPill(GlassPane(rect.translate(-union.topLeft), node.corner().toPx().coerceAtMost(rect.minDimension / 2f)), node.strength())
    }

    // Only around the bars: under them it would darken the glass. Cached in a compositing layer so static bars
    // do not re-blur and upload the shadow mask on every frame.
    private fun ContentDrawScope.castShadow(union: Rect, panes: List<GlassPane>, outlines: List<Pair<Rect, Outline>>, cacheable: Boolean) {
        val key = if (cacheable) ShadowKey(panes, dark, density, outlines) else null
        val node = shadowNode ?: RenderNode("bars-shadow").apply { setUseCompositingLayer(true, null) }.also { shadowNode = it }
        if (key == null || key != shadowKey || !node.hasDisplayList()) {
            val blurPx = 24.dp.toPx()
            val offsetYPx = 8.dp.toPx()
            val bounds = shadowLayerBounds(union, blurPx, offsetYPx)
            node.setPosition(0, 0, bounds.width, bounds.height)
            val canvas = node.beginRecording()
            canvas.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
            canvas.clipOutPath(edge.asAndroidPath())
            shadow.setShadowLayer(blurPx, 0f, offsetYPx, Color(0xFF280C06).copy(alpha = if (dark) 0.5f else 0.2f).toArgb())
            for ((pane, radius) in panes) canvas.drawRoundRect(pane.left, pane.top, pane.right, pane.bottom, radius, radius, shadow)
            node.endRecording()
            shadowKey = key
            shadowOrigin = bounds.topLeft
        }
        translate(shadowOrigin.x.toFloat(), shadowOrigin.y.toFloat()) {
            drawContext.canvas.nativeCanvas.drawRenderNode(node)
        }
    }

    private fun ContentDrawScope.cornerRadius(rect: Rect, shape: Shape): Float =
        ((shape.createOutline(rect.size, layoutDirection, this) as? Outline.Rounded)?.roundRect
            ?.let { maxOf(it.topLeftCornerRadius.x, it.bottomLeftCornerRadius.x) } ?: 0f)
            .coerceAtMost(rect.minDimension / 2f)
}

// The backdrop effect is 37.2, a minor release lint can't tell from 36; only code behind
// backdropOnThisPhone builds this.
@SuppressLint("NewApi")
@RequiresApi(Build.VERSION_CODES.BAKLAVA)
private class Backdrop(blur: RenderEffect, saturation: Float) {
    private val node = RenderNode("backdrop").apply {
        setBackdropRenderEffect(if (saturation == 1f) blur else RenderEffect.createChainEffect(
            RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(saturation) })), blur))
        setClipToOutline(true)
    }
    private val clip = android.graphics.Outline()

    fun replace(effect: RenderEffect) { node.setBackdropRenderEffect(effect) }

    fun draw(scope: DrawScope, outline: Outline, edge: Path) {
        when (outline) {
            is Outline.Rectangle -> clip.setRect(0, 0, scope.size.width.toInt(), scope.size.height.toInt())
            is Outline.Rounded -> outline.roundRect.let {
                clip.setRoundRect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt(), it.topLeftCornerRadius.x)
            }
            is Outline.Generic -> clip.setPath(outline.path.asAndroidPath())
        }
        drawAt(scope, Rect(Offset.Zero, scope.size), edge)
    }

    /**
     * Over [bounds] of the scope. [edge] is in the scope's coordinates, [shape] the same outline in
     * [bounds]' own: an offscreen ancestor replays the backdrop by the node's outline, not by [edge].
     */
    fun draw(scope: DrawScope, bounds: Rect, edge: Path, shape: android.graphics.Path) {
        clip.setPath(shape)
        drawAt(scope, bounds, edge)
    }

    private fun drawAt(scope: DrawScope, bounds: Rect, edge: Path) {
        val width = ceil(bounds.width).toInt()
        val height = ceil(bounds.height).toInt()
        if (width <= 0 || height <= 0) return
        node.setPosition(0, 0, width, height)
        node.setOutline(clip)
        // One recorded op, so the node is not dropped as empty before its backdrop is drawn.
        node.beginRecording().drawColor(android.graphics.Color.TRANSPARENT)
        node.endRecording()
        // The node's own outline clip does not hold the blurred backdrop, which spreads in a full-width
        // band, so it is clipped again where it is drawn.
        scope.clipPath(edge) { translate(bounds.left, bounds.top) { drawContext.canvas.nativeCanvas.drawRenderNode(node) } }
    }
}

/**
 * Over the surface's own colours rather than Material's inverse ones: the inverse is pale in dark mode,
 * and at these tints turns into a murky grey slab.
 */
private const val NOTICE_GLASS_TINT = 0.78f
private val NOTICE_BLUR = 22.dp
private val NOTICE_SHAPE = RoundedCornerShape(16.dp)

/**
 * See-through notices are drawn here because Material's snackbar always casts a shadow, which shows
 * through them as a darker box.
 */
@Composable
internal fun SurfaceSnackbar(data: SnackbarData, surface: BarSurface) {
    val look = glassLook(surface, backdropOnThisPhone)
    if (look == GlassLook.Solid) { Snackbar(data); return }
    val colors = MaterialTheme.colorScheme
    val tint = if (look == GlassLook.Glass) NOTICE_GLASS_TINT else TINTED_TINT
    Surface(shape = NOTICE_SHAPE, color = colors.surfaceContainerHighest.copy(alpha = tint), contentColor = colors.onSurface,
        border = BorderStroke(0.5.dp, colors.onSurface.copy(alpha = 0.12f)),
        modifier = Modifier.padding(12.dp)
            .backdropBlur(BlurRadiusSpec.uniform(NOTICE_BLUR), NOTICE_SHAPE, enabled = look == GlassLook.Glass)) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(data.visuals.message, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(vertical = 12.dp))
            data.visuals.actionLabel?.let { label ->
                TextButton(onClick = data::performAction, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding, colors = ButtonDefaults.textButtonColors(contentColor = colors.primary)) { Text(label) }
            }
            if (data.visuals.withDismissAction) IconButton(onClick = data::dismiss, shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.semantics { contentDescription = "Dismiss" }) { MuonIcon("close") }
        }
    }
}
