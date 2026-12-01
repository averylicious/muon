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

@OptIn(ExperimentalSharedTransitionApi::class)
internal class SharedMotion(val transition: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

/** Null outside the Library's pages and while Back previews one; nothing is shared then. */
internal val LocalSharedMotion = compositionLocalOf<SharedMotion?> { null }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun sharedPicture(key: String): Modifier {
    val motion = LocalSharedMotion.current ?: return Modifier
    return with(motion.transition) {
        Modifier.sharedElement(rememberSharedContentState(key), motion.visibility)
    }
}

internal fun albumPictureKey(albumKey: String) = "picture:$albumKey"
internal fun artistPictureKey(artistKey: String) = "picture:$artistKey"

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
