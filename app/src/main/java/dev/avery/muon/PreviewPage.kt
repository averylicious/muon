package dev.avery.muon

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

/** Choices tried out before they are kept: the [stage] shows them, over their [controls] or, sideways, beside them. [behind] is under all of it. */
@Composable
internal fun PreviewPage(title: String, changed: Boolean, close: () -> Unit, apply: () -> Unit, stage: @Composable (Modifier) -> Unit,
    behind: @Composable () -> Unit = {}, controls: @Composable (Modifier) -> Unit) {
    // Not LocalUnderBars, which goes with the bars.
    val under = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val header = @Composable { PreviewHeader(title, changed, close, apply) }
    behind()
    BoxWithConstraints(Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = under + 12.dp)) {
        if (maxWidth > maxHeight) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            stage(Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.weight(1f).fillMaxHeight()) {
                header()
                // Large text can need more than the height there is.
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(Modifier.verticalScroll(rememberScrollState())) { controls(Modifier.fillMaxWidth()) }
                }
            }
        } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            header()
            // Over the controls, which the bars cross on their way.
            stage(Modifier.weight(1f).fillMaxWidth().zIndex(1f))
            controls(Modifier.fillMaxWidth())
        }
    }
}

/** [close] leaves everything as it was; [apply] can only be reached once something has [changed]. */
@Composable
private fun PreviewHeader(title: String, changed: Boolean, close: () -> Unit, apply: () -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(onClick = close, shapes = IconButtonDefaults.shapes(), modifier = Modifier.semantics { contentDescription = "Cancel" }) { MuonIcon("close") }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(horizontal = 14.dp).semantics { heading() })
        Button(onClick = apply, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.ContentPadding, enabled = changed) { Text("Apply", maxLines = 1, softWrap = false) }
    }

@Composable
internal fun PreviewCard(modifier: Modifier, body: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier, shape = RoundedCornerShape(30.dp), color = colors.surfaceContainerHigh) {
        CompositionLocalProvider(LocalRowGround provides colors.surface) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = body)
        }
    }
}

/** Shares the width evenly, up to where wide screens would leave the labels lost. */
@Composable
internal fun <T> PreviewTabs(pages: List<T>, page: T, label: (T) -> String, turn: (T) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = 480.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            pages.forEach {
                ToggleButton(checked = it == page, onCheckedChange = { _ -> turn(it) }, shapes = ButtonGroupDefaults.connectedMiddleButtonShapes(),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    colors = ToggleButtonDefaults.colors(containerColor = Color.Transparent, contentColor = colors.onSurfaceVariant,
                        checkedContainerColor = colors.secondaryContainer, checkedContentColor = colors.onSecondaryContainer),
                    modifier = Modifier.weight(1f).semantics { role = Role.Tab }) { FittedLabel(label(it), LocalTextStyle.current) }
            }
        }
    }
}

/** A line of text that is not there: placeholders are for what differs from song to song. */
@Composable
internal fun PlaceholderLine(width: Dp, height: Dp, alpha: Float, modifier: Modifier = Modifier) =
    Box(modifier.widthIn(max = width).fillMaxWidth().height(height).background(LocalContentColor.current.copy(alpha = alpha), RoundedCornerShape(50)))
