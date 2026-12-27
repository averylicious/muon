package dev.avery.muon

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private val DIALOG_SHAPE = RoundedCornerShape(34.dp)
private val BUTTON_PRESSED = RoundedCornerShape(14.dp)
private val BUTTON_HEIGHT = 54.dp
private val BUTTON_INSET = 12.dp

/**
 * Material's alert dialog, with an icon and full buttons. Without [other] it only informs. [raw] is text to select, such as
 * an exception's. Tapping outside or Back is [close]; the buttons leave closing to their own actions.
 */
@Composable
internal fun MuonDialog(icon: String, title: String, text: String, close: () -> Unit, confirm: String, onConfirm: () -> Unit,
    other: String? = null, onOther: () -> Unit = close, raw: String? = null) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.isDark()
    AlertDialog(onDismissRequest = close, shape = DIALOG_SHAPE,
        containerColor = if (dark) AlertDialogDefaults.containerColor else colors.surfaceContainer,
        iconContentColor = colors.onPrimary,
        icon = { DialogIcon(icon) },
        title = { Text(title, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(text, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                if (raw != null) Surface(color = if (dark) colors.surfaceContainerLow else colors.surface, shape = RoundedCornerShape(16.dp)) {
                    SelectionContainer(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Text(raw, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { DialogButtons(confirm, onConfirm, other, onOther, dark) })
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DialogIcon(icon: String) {
    Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.primary, MaterialShapes.Cookie9Sided.toShape()), contentAlignment = Alignment.Center) {
        MuonIcon(icon, Modifier.size(30.dp))
    }
}

// Both in the confirm slot: Material's own row gives each button only the width of its word.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DialogButtons(confirm: String, onConfirm: () -> Unit, other: String?, onOther: () -> Unit, dark: Boolean) {
    val colors = MaterialTheme.colorScheme
    val otherColors = ButtonDefaults.filledTonalButtonColors(
        containerColor = if (dark) colors.secondaryContainer else colors.surfaceContainerLow,
        contentColor = if (dark) colors.onSecondaryContainer else colors.onSurface)
    val yes = @Composable { modifier: Modifier, shape: Shape ->
        Button(onClick = onConfirm, shapes = ButtonDefaults.shapes(shape, BUTTON_PRESSED), contentPadding = PaddingValues(horizontal = BUTTON_INSET),
            modifier = modifier.heightIn(min = BUTTON_HEIGHT)) { Text(confirm, textAlign = TextAlign.Center) }
    }
    val no = @Composable { modifier: Modifier, shape: Shape ->
        FilledTonalButton(onClick = onOther, shapes = ButtonDefaults.shapes(shape, BUTTON_PRESSED), colors = otherColors,
            contentPadding = PaddingValues(horizontal = BUTTON_INSET), modifier = modifier.heightIn(min = BUTTON_HEIGHT)) {
            Text(other.orEmpty(), textAlign = TextAlign.Center)
        }
    }
    val whole = RoundedCornerShape(27.dp)
    if (other == null) { yes(Modifier.fillMaxWidth(), whole); return }
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = with(LocalDensity.current) { ((maxWidth - GROUP_GAP) / 2 - BUTTON_INSET * 2).roundToPx() }
        // Half a dialog is too narrow for some words with large text or on a small screen, and they would break in the middle.
        if (listOf(confirm, other).all { measurer.measure(it, style, maxLines = 1).size.width <= room }) Row(horizontalArrangement = Arrangement.spacedBy(GROUP_GAP)) {
            no(Modifier.weight(1f), RoundedCornerShape(topStart = 27.dp, bottomStart = 27.dp, topEnd = 9.dp, bottomEnd = 9.dp))
            yes(Modifier.weight(1f), RoundedCornerShape(topStart = 9.dp, bottomStart = 9.dp, topEnd = 27.dp, bottomEnd = 27.dp))
        } else Column(verticalArrangement = Arrangement.spacedBy(GROUP_GAP)) {
            yes(Modifier.fillMaxWidth(), whole)
            no(Modifier.fillMaxWidth(), whole)
        }
    }
}
