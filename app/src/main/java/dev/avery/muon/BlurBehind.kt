package dev.avery.muon

import android.os.Build
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Under a fully open player. The dim stays on top, so text under the player still loses contrast. */
internal val BLUR_BEHIND_RADIUS: Dp = 28.dp

// Behind the song menu, as a share of [BLUR_BEHIND_RADIUS]: enough to set the menu off, with the list still recognizable.
private const val MENU_BLUR = 0.36f

/** How far the song menu has come up, 0 to 1. The menu sets it from where it stands, so the blur follows a finger too. */
@Stable
internal class MenuRise { var share by mutableFloatStateOf(0f) }

/**
 * [sheetPosition] runs from 0 (open) to 1 (closed); [menu] from 0 to 1.
 *
 * The player's share is squared because a blur reads far stronger than the dim it accompanies: in
 * proportion, it jumps to a heavy blur while the panel is still small.
 */
internal fun blurBehindAmount(sheetPosition: Float, menu: Float): Float {
    val risen = 1f - sheetPosition.coerceIn(0f, 1f)
    return maxOf(risen * risen, MENU_BLUR * menu.coerceIn(0f, 1f))
}

/**
 * Both the sheet and [menu] (0 to 1, the song actions sheet) are read in the draw phase, so a moving sheet
 * only redraws the layer. Android 12 is the first to apply a render effect; older phones keep the dimming
 * alone.
 */
internal fun Modifier.blurBehind(sheet: PlayerSheet, menu: () -> Float): Modifier =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) this else graphicsLayer {
        val amount = if (Expressive.blur) blurBehindAmount(libraryPosition(sheet.position.value, sheet.held.value), menu()) else 0f
        val radius = amount * BLUR_BEHIND_RADIUS.toPx()
        // Under half a pixel the blur cannot be seen, and leaving it off spares the GPU its pass.
        renderEffect = if (radius < 0.5f) null else BlurEffect(radius, radius, TileMode.Clamp)
    }
