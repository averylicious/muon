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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/** Occupies its space whether or not it is showing, so a refresh starting or ending shifts nothing. */
@Composable
internal fun BusyStrip(busy: Boolean) {
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp))
    }
}

@Composable
internal fun ErrorCard(message: String, action: String? = null, quiet: Boolean = false,
    modifier: Modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), retry: () -> Unit = {}) {
    // [quiet] is for a state that is not a failure, such as being offline with downloads to play: a tonal
    // card rather than the error colour.
    val colors = MaterialTheme.colorScheme
    val content = if (quiet) colors.onSecondaryContainer else colors.onErrorContainer
    Surface(color = if (quiet) colors.secondaryContainer else colors.errorContainer, contentColor = content,
        shape = RoundedCornerShape(20.dp), modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 20.dp, end = if (action != null) 8.dp else 20.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (action != null) TextButton(onClick = retry, colors = ButtonDefaults.textButtonColors(contentColor = content),
                modifier = Modifier.padding(start = 8.dp)) { Text(action) }
        }
    }
}

@Composable
internal fun Control(kind: String, label: String, enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, shapes = IconButtonDefaults.shapes(), enabled = enabled,
        modifier = Modifier.semantics { contentDescription = label }) { MuonIcon(kind) }
}

@Composable
internal fun ToggleControl(kind: String, label: String, state: String, active: Boolean, enabled: Boolean, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    // On shows only as shape and colour, so TalkBack hears [state].
    val haptics = LocalHapticFeedback.current
    FilledTonalIconToggleButton(checked = active, onCheckedChange = { on ->
        haptics.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
        action()
    },
        shapes = IconButtonDefaults.toggleableShapes(), enabled = enabled,
        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
            containerColor = Color.Transparent, contentColor = colors.onSurfaceVariant,
            checkedContainerColor = colors.secondaryContainer, checkedContentColor = colors.onSecondaryContainer),
        modifier = Modifier.semantics { contentDescription = label; stateDescription = state }) {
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
 * How tall an expanded large bar may be, or `null` when the window leaves less than [minimumBelow] for
 * the content under it.
 *
 * The bar grows with the font scale, and so does a useful stretch of content, so both sides of the
 * comparison scale together. The scale has no ceiling: reserving space for smaller text than is drawn
 * would defeat the point of asking.
 */
internal fun largeBarHeight(windowHeight: Float, fontScale: Float, minimumBelow: Float): Float? {
    val scale = fontScale.coerceAtLeast(1f)
    val header = LARGE_BAR_HEIGHT * scale
    return header.takeIf { windowHeight - it >= minimumBelow * scale }
}

/**
 * A list of one full-height item rather than a plain box: an empty library is exactly when a refresh
 * is wanted, and a pull gesture needs something scrollable to pull.
 */
@Composable
internal fun EmptyMessageList(message: String) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalUnderBars.current)) {
        item {
            Box(Modifier.fillParentMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
