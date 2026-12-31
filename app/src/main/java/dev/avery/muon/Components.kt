package dev.avery.muon

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

internal val BUSY_STRIP_HEIGHT = 4.dp

/** Occupies its space whether or not it is showing, so a refresh starting or ending shifts nothing. */
@Composable
internal fun BusyStrip(busy: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(BUSY_STRIP_HEIGHT)) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxSize())
    }
}

@Composable
internal fun ErrorCard(message: String, action: String? = null,
    modifier: Modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), retry: () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val content = colors.onErrorContainer
    Surface(color = colors.errorContainer, contentColor = content,
        shape = RoundedCornerShape(20.dp), modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 20.dp, end = if (action != null) 8.dp else 20.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (action != null) Button(onClick = retry, shapes = ButtonDefaults.shapes(), colors = ButtonDefaults.buttonColors(containerColor = content, contentColor = colors.errorContainer),
                contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.padding(start = 8.dp)) { Text(action) }
        }
    }
}

@Composable
internal fun Control(kind: String, label: String, enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, shapes = IconButtonDefaults.shapes(), enabled = enabled,
        modifier = Modifier.semantics { contentDescription = label }) { MuonIcon(kind) }
}

@Composable
internal fun ToggleControl(kind: String, label: String, state: String, active: Boolean, enabled: Boolean, modifier: Modifier = Modifier,
    filled: Boolean = false, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    // On shows only as shape and colour, so TalkBack hears [state].
    val haptics = LocalHapticFeedback.current
    FilledTonalIconToggleButton(checked = active, onCheckedChange = { on ->
        haptics.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
        action()
    },
        shapes = IconButtonDefaults.toggleableShapes(), enabled = enabled,
        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
            containerColor = if (filled) colors.secondaryContainer else Color.Transparent,
            contentColor = if (filled) colors.onSecondaryContainer else colors.onSurfaceVariant,
            checkedContainerColor = if (filled) colors.secondary else colors.secondaryContainer,
            checkedContentColor = if (filled) colors.onSecondary else colors.onSecondaryContainer),
        modifier = modifier.semantics { contentDescription = label; stateDescription = state }) {
        MuonIcon(kind)
    }
}

@Composable
internal fun MuonIcon(kind: String, modifier: Modifier = Modifier) {
    Icon(painterResource(iconRes(kind)), contentDescription = null, modifier = modifier.size(24.dp))
}

/** Material's large bar asks for this much height when expanded, before any font scaling. */
internal const val LARGE_BAR_HEIGHT = 152f

/**
 * The header grows with the text, and so does a useful stretch of content, so both sides of the
 * comparison scale together.
 */
internal fun largeBarHeight(windowHeight: Float, fontScale: Float, minimumBelow: Float): Float? {
    val scale = fontScale.coerceAtLeast(1f)
    val header = LARGE_BAR_HEIGHT * scale
    return header.takeIf { windowHeight - it >= minimumBelow * scale }
}

/** Why there is nothing to show. Without an [icon] it is a passing state, such as loading. */
internal class Empty(val title: String, val icon: String? = null, val below: String? = null)

/** [tight] where there is little height, as in the panel beside the Library. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EmptyScreen(icon: String, title: String, modifier: Modifier = Modifier, below: String? = null, tight: Boolean = false, action: String? = null, act: () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = if (tight) 8.dp else 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(shape = MaterialShapes.Cookie9Sided.toShape(), color = colors.secondaryContainer, modifier = Modifier.size(if (tight) 56.dp else 96.dp)) {
            Box(contentAlignment = Alignment.Center) { MuonIcon(icon, Modifier.size(if (tight) 24.dp else 36.dp)) }
        }
        Spacer(Modifier.height(if (tight) 8.dp else 18.dp))
        Text(title, style = if (tight) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (below != null) Text(below, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
        if (action != null) FilledTonalButton(onClick = act, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.ContentPadding, modifier = Modifier.padding(top = if (tight) 4.dp else 16.dp)) { Text(action) }
    }
}

/** Full height so the list can still be pulled down to refresh. */
@Composable
internal fun EmptyMessageList(empty: Empty) {
    LazyColumn(Modifier.fillMaxSize().then(quietAtFirst()), contentPadding = PaddingValues(bottom = LocalUnderBars.current)) {
        item {
            Box(Modifier.fillParentMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                if (empty.icon != null) EmptyScreen(empty.icon, empty.title, below = empty.below)
                else Text(empty.title, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
