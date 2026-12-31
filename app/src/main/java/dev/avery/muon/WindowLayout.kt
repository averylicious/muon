package dev.avery.muon

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo

/** In dp: Material's compact height class ends here. */
internal const val SHORT_WINDOW_HEIGHT = 480f

/**
 * Height is what runs out in a short, wide window, so what normally stacks is set side by side instead. A
 * short window that is not wide, such as a small split-screen pane, has no room beside anything either,
 * and keeps the stacked layout, which scrolls.
 */
internal fun sidewaysLayout(widthDp: Float, heightDp: Float): Boolean =
    heightDp < SHORT_WINDOW_HEIGHT && widthDp > heightDp

@Composable
internal fun windowIsSideways(): Boolean {
    val window = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { sidewaysLayout(window.width.toDp().value, window.height.toDp().value) }
}
