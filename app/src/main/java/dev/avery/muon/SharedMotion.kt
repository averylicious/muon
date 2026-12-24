package dev.avery.muon

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalSharedTransitionApi::class)
internal data class SharedMotion(val transition: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

/** Null outside the Library's pages and while Back previews one; nothing is shared then. */
internal val LocalSharedMotion = compositionLocalOf<SharedMotion?> { null }

/** On a picture that stands both on a page and on the tile that opens it. [corner] is the tile's. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun sharedPicture(key: String, corner: Dp = 0.dp): Modifier {
    val page = LocalFlightPage.current
    val flying = remember(page, key, corner) { page?.picture(key, corner) ?: Modifier }
    val motion = LocalSharedMotion.current ?: return flying
    return with(motion.transition) {
        flying.sharedElement(rememberSharedContentState(key), motion.visibility)
    }
}

internal fun albumPictureKey(albumKey: String) = "picture:$albumKey"
internal fun artistPictureKey(artistKey: String) = "picture:$artistKey"
internal fun playlistPictureKey(id: String) = "picture:playlist:$id"

/** Gives under the finger as well as rippling, so a tile feels pressed rather than only lit. */
@Composable
internal fun springyClick(label: String, shape: androidx.compose.ui.graphics.Shape, onClick: () -> Unit): Modifier {
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium), label = "press")
    return Modifier.graphicsLayer { scaleX = scale; scaleY = scale }.clip(shape)
        .clickable(interactionSource = press, indication = LocalIndication.current, onClickLabel = label, onClick = onClick)
}
