package dev.avery.muon

import android.content.SharedPreferences
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

internal val LIQUID_BEND_DP = 0f..48f
internal val LIQUID_BLUR_DP = 0f..32f
internal val LIQUID_TINT = 0f..0.9f
internal val LIQUID_SHINE = 0f..1f

/**
 * How [BarSurface.Liquid] looks. [bendDp] is how far in from its place the very edge of a bar looks, [tint]
 * how much of the bar's own colour lies over the glass, and [shine] the light on its rim.
 */
data class LiquidGlass(val bendDp: Float, val blurDp: Float, val tint: Float, val shine: Float) {
    fun bounded() = LiquidGlass(bendDp.within(LIQUID_BEND_DP, Clear.bendDp), blurDp.within(LIQUID_BLUR_DP, Clear.blurDp),
        tint.within(LIQUID_TINT, Clear.tint), shine.within(LIQUID_SHINE, Clear.shine))

    companion object {
        val Clear = LiquidGlass(bendDp = 34f, blurDp = 1f, tint = 0.14f, shine = 0.9f)
        val Soft = LiquidGlass(bendDp = 26f, blurDp = 5f, tint = 0.38f, shine = 0.7f)
        val Deep = LiquidGlass(bendDp = 18f, blurDp = 14f, tint = 0.52f, shine = 0.55f)
    }
}

private fun Float.within(range: ClosedFloatingPointRange<Float>, otherwise: Float) = if (isNaN()) otherwise else coerceIn(range)

internal fun SharedPreferences.liquidGlass(): LiquidGlass = LiquidGlass(getFloat("liquid_bend", LiquidGlass.Clear.bendDp),
    getFloat("liquid_blur", LiquidGlass.Clear.blurDp), getFloat("liquid_tint", LiquidGlass.Clear.tint),
    getFloat("liquid_shine", LiquidGlass.Clear.shine)).bounded()

internal fun SharedPreferences.saveLiquidGlass(glass: LiquidGlass) = edit().putFloat("liquid_bend", glass.bendDp)
    .putFloat("liquid_blur", glass.blurDp).putFloat("liquid_tint", glass.tint).putFloat("liquid_shine", glass.shine).apply()

/** The glass the floating bars are made of; null while they are any other surface. */
internal val LocalLiquidGlass = compositionLocalOf<LiquidGlass?> { null }

private const val GLOW_BELOW_TINT = 0.45f

/** Glass this clear lets a dark cover through, so what is written on it carries a glow of the ground's colour. */
@Composable
internal fun TextStyle.overGlass(): TextStyle {
    val glass = LocalLiquidGlass.current?.takeIf { it.tint < GLOW_BELOW_TINT } ?: return this
    val blur = with(LocalDensity.current) { 6.dp.toPx() }
    return copy(shadow = Shadow(MaterialTheme.colorScheme.background.copy(alpha = 1f - glass.tint / 2f), blurRadius = blur))
}

/** Light from the top left catches the rim there, and again where it leaves. */
internal fun liquidRim(glass: LiquidGlass, dark: Boolean): BorderStroke {
    val full = glass.shine * if (dark) 0.6f else 1f
    return BorderStroke(1.2.dp, Brush.linearGradient(0f to Color.White.copy(alpha = full), 0.25f to Color.White.copy(alpha = 0.35f * full),
        0.5f to Color.White.copy(alpha = 0.1f * full), 0.78f to Color.White.copy(alpha = 0.3f * full), 1f to Color.White.copy(alpha = 0.9f * full)))
}

/** The chosen tab's droplet lies on the bar like a drop, so it is lit along its top and, less, its bottom. */
internal fun pillRim(glass: LiquidGlass, dark: Boolean): BorderStroke {
    val full = glass.shine * if (dark) 0.5f else 1f
    return BorderStroke(1.dp, Brush.verticalGradient(0f to Color.White.copy(alpha = 0.95f * full), 0.3f to Color.White.copy(alpha = 0.3f * full),
        0.7f to Color.White.copy(alpha = 0.2f * full), 1f to Color.White.copy(alpha = 0.6f * full)))
}

internal fun pillFill(ink: Color, dark: Boolean): Brush =
    if (dark) Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.2f), Color.White.copy(alpha = 0.08f)))
    else Brush.verticalGradient(listOf(ink.copy(alpha = 0.2f), ink.copy(alpha = 0.1f)))

/** The droplet, a second lens on top of its bar's. [strength] runs from 0, no lens, to 1. */
internal data class GlassPill(val pane: GlassPane, val strength: Float)

/** One bar in the backdrop node's own pixels, with the [radius] of its corners. */
internal data class GlassPane(val bounds: Rect, val radius: Float)

/** Bars that touch along their whole width bend as one pane, with no rim where they meet. */
internal fun List<GlassPane>.joined(): List<GlassPane> {
    if (size != 2) return this
    val (upper, lower) = sortedBy { it.bounds.top }
    val touching = lower.bounds.top - upper.bounds.bottom < 0.5f && upper.bounds.left == lower.bounds.left && upper.bounds.right == lower.bounds.right
    return if (touching) listOf(GlassPane(Rect(upper.bounds.topLeft, lower.bounds.bottomRight), maxOf(upper.radius, lower.radius))) else this
}

/** Everything the lens is made from, so an unchanged one is not made again. */
internal data class LensKey(val glass: LiquidGlass, val panes: List<GlassPane>, val pill: GlassPill?, val density: Float, val dark: Boolean)

/** Blurs what is behind the panes, then bends it towards their middle near the rim, as a thick edge of glass does. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class LiquidLens {
    private val shader = RuntimeShader(LENS)

    fun effect(key: LensKey): RenderEffect {
        val first = key.panes.first()
        // Two bars at most; one alone stands for both.
        val second = key.panes.getOrElse(1) { first }
        shader.pane("uFirst", first)
        shader.pane("uSecond", second)
        shader.setFloatUniform("uRadius", first.radius, second.radius)
        // Never drawn at a strength of 0, but every uniform must be set.
        shader.pane("uPill", key.pill?.pane ?: first)
        shader.setFloatUniform("uPillShape", key.pill?.pane?.radius ?: 0f, key.pill?.strength ?: 0f)
        shader.setFloatUniform("uDp", key.density)
        shader.setFloatUniform("uBend", key.glass.bendDp * key.density)
        shader.setFloatUniform("uRim", LENS_RIM_DP * key.density)
        shader.setFloatUniform("uShine", key.glass.shine * if (key.dark) 0.35f else 1f)
        // Busy covers lose contrast towards the bar's own light or dark, so the labels on it stay readable.
        if (key.dark) shader.setFloatUniform("uTone", 0.58f, 0.07f) else shader.setFloatUniform("uTone", 0.77f, 0.23f)
        val lens = RenderEffect.createRuntimeShaderEffect(shader, "content")
        val blur = key.glass.blurDp * key.density
        return if (blur < 0.5f) lens
            else RenderEffect.createChainEffect(lens, RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP))
    }

    private fun RuntimeShader.pane(name: String, pane: GlassPane) =
        setFloatUniform(name, pane.bounds.left, pane.bounds.top, pane.bounds.right, pane.bounds.bottom)
}

private const val LENS_RIM_DP = 28f

private const val LENS = """
uniform shader content;
uniform float4 uFirst;
uniform float4 uSecond;
uniform float2 uRadius;
uniform float uBend;
uniform float uRim;
uniform float uShine;
uniform float2 uTone;
uniform float4 uPill;
uniform float2 uPillShape;
uniform float uDp;

// xy: the way out through the nearest edge of the rounded box; z: how deep inside it p is.
float3 depthIn(float2 p, float4 box, float radius) {
    float2 d = p - (box.xy + box.zw) * 0.5;
    float2 q = abs(d) - (box.zw - box.xy) * 0.5 + radius;
    float3 e;
    if (q.x > 0.0 && q.y > 0.0) { float l = length(q); e = float3(q / max(l, 0.001), radius - l); }
    else if (q.x > q.y) e = float3(1.0, 0.0, radius - q.x);
    else e = float3(0.0, 1.0, radius - q.y);
    return float3(e.xy * sign(d), e.z);
}

half4 main(float2 p) {
    float3 a = depthIn(p, uFirst, uRadius.x);
    float3 b = depthIn(p, uSecond, uRadius.y);
    bool first = a.z >= b.z;
    float3 e = first ? a : b;
    float4 box = first ? uFirst : uSecond;
    float rim = min(uRim, (box.w - box.y) * 0.5);
    float t = clamp(1.0 - e.z / rim, 0.0, 1.0);
    float lens = 1.0 - sqrt(max(0.0, 1.0 - t * t));
    float2 at = p - e.xy * lens * uBend;
    float shade = 0.0;
    float glow = 0.0;
    if (uPillShape.y > 0.0) {
        float3 drop = depthIn(p, uPill, uPillShape.x);
        if (drop.z > 0.0) {
            float s = clamp(1.0 - drop.z / (16.0 * uDp), 0.0, 1.0);
            at -= drop.xy * (1.0 - sqrt(max(0.0, 1.0 - s * s))) * uBend * 0.7 * uPillShape.y;
            glow = 0.34 * exp(-drop.z / (5.0 * uDp)) * uPillShape.y;
        } else {
            float away = max(0.0, -depthIn(p - float2(0.0, 2.0 * uDp), uPill, uPillShape.x).z) / (6.0 * uDp);
            shade = 0.2 * exp(-away * away) * uPillShape.y;
        }
    }
    float3 c = content.eval(at).rgb;
    float grey = dot(c, float3(0.2126, 0.7152, 0.0722));
    c = clamp(mix(float3(grey), c, 1.35) * uTone.x + uTone.y, 0.0, 1.0) * (1.0 - shade);
    float down = clamp((p.y - box.y) / (box.w - box.y), 0.0, 1.0);
    float light = 0.4 * (1.0 - smoothstep(0.0, 0.38, down)) + 0.2 * smoothstep(0.7, 1.0, down)
        + 0.45 * t * t * t * abs(dot(e.xy, float2(0.5, 0.866))) + glow;
    return half4(half3(mix(c, float3(1.0), clamp(light * uShine, 0.0, 1.0))), 1.0);
}
"""
