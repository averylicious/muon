package dev.avery.muon

import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Under a fully open player. The dim stays on top, so text under the player still loses contrast. */
internal val BLUR_BEHIND_RADIUS: Dp = 28.dp

/**
 * [sheetPosition] runs from 0 (open) to 1 (closed); [menu] from 0 to 1.
 *
 * The player's share is squared because a blur reads far stronger than the dim it accompanies: in
 * proportion, it jumps to a heavy blur while the panel is still small. With [playerEdgeBlurOn] the player
 * has none: only a band above its edge is blurred, and the rest of the library stays sharp.
 */
internal fun blurBehindAmount(sheetPosition: Float, menu: Float, edgeBand: Boolean = false): Float {
    val risen = if (edgeBand) 0f else 1f - sheetPosition.coerceIn(0f, 1f)
    return maxOf(risen * risen, menu.coerceIn(0f, 1f))
}

/** Android 17 QPR2's backdrop blurs just the library above the player's edge ([PlayerEdgeBlur]). */
internal fun playerEdgeBlurOn(): Boolean = Expressive.blur && backdropOnThisPhone && Expressive.behindPlayer == BehindPlayer.Band

/**
 * Both the sheet and [menu] (0 to 1, the song actions sheet) are read in the draw phase, so a moving sheet
 * only redraws the layer. Android 12 is the first to apply a render effect; older phones keep the dimming
 * alone.
 */
internal fun Modifier.blurBehind(sheet: PlayerSheet, menu: () -> Float): Modifier =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) this else graphicsLayer {
        val amount = if (Expressive.blur) blurBehindAmount(sheet.position.value, menu(),
            playerEdgeBlurOn() || Expressive.behindPlayer == BehindPlayer.Dim) else 0f
        val radius = amount * BLUR_BEHIND_RADIUS.toPx()
        // Under half a pixel the blur cannot be seen, and leaving it off spares the GPU its pass.
        renderEffect = if (radius < 0.5f) null else BlurEffect(radius, radius, TileMode.Clamp)
    }
