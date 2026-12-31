package dev.avery.muon

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal enum class OfflineStep { Away, Asking, NoAccess }

/** Why Tauon can't be reached, and the one thing to do about it: ask again, stop asking, or allow it. */
internal class OfflineNote(val step: OfflineStep, val text: String = "", val act: () -> Unit)

/** [error] in the note's few words. Any other message says something the note can't, and stays whole. */
internal fun offlineReason(error: String?): String = if (error == null || error == OFFLINE_NOTE) TAUON_AWAY else error

/** A quiet line while Tauon is away, a short pill while it is asked, and a card once only the user can help. */
@Composable
internal fun OfflineNoteRow(note: OfflineNote, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(if (note.step == OfflineStep.NoAccess) colors.surfaceContainerHigh else Color.Transparent, motionMedium(), label = "note fill")
    val dashes by animateFloatAsState(if (note.step == OfflineStep.Away) 1f else 0f, motionMedium(), label = "note dashes")
    val rim = colors.outline
    Box(modifier.fillMaxWidth()) {
        AnimatedContent(note, Modifier.drawBehind {
            val corner = CornerRadius(26.dp.toPx())
            drawRoundRect(fill, cornerRadius = corner)
            if (dashes > 0f) dashedRim(rim, corner, dashes)
        }, contentKey = { it.step }, transitionSpec = {
            fadeIn(motionMedium()) togetherWith fadeOut(motionShort()) using SizeTransform(clip = false) { _, _ -> motionSpatialFull() }
        }, label = "offline note") { shown ->
            when (shown.step) {
                OfflineStep.Away -> Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    MuonIcon("desktop-off", Modifier.size(22.dp))
                    Text(shown.text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp).announced())
                    TextButton(onClick = shown.act, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding) { Text("Retry", maxLines = 1, softWrap = false) }
                }
                OfflineStep.Asking -> Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                    Row(Modifier.background(colors.surfaceContainerHigh, RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp, topEnd = 8.dp, bottomEnd = 8.dp))
                        .heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("Reconnecting…", style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.padding(start = 10.dp).announced())
                    }
                    Button(onClick = shown.act, modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(start = 16.dp, end = 18.dp),
                        shapes = ButtonDefaults.shapes(RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 24.dp, bottomEnd = 24.dp), RoundedCornerShape(8.dp))) { Text("Stop", maxLines = 1, softWrap = false) }
                }
                OfflineStep.NoAccess -> Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    NetworkBadge()
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp).announced()) {
                        Text("Allow local network access", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text("Needed to reach Tauon", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Button(onClick = shown.act, shapes = ButtonDefaults.shapes(), contentPadding = PaddingValues(horizontal = 16.dp)) { Text("Allow", maxLines = 1, softWrap = false) }
                }
            }
        }
    }
}

/** Dashed as the big shape is while Tauon is away. */
internal fun DrawScope.dashedRim(color: Color, corner: CornerRadius, alpha: Float = 1f) {
    val line = 1.5.dp.toPx()
    drawRoundRect(color, Offset(line / 2f, line / 2f), Size(size.width - line, size.height - line), corner, alpha = alpha,
        style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))))
}

internal fun Modifier.announced(): Modifier = semantics { liveRegion = LiveRegionMode.Polite }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NetworkBadge() = Surface(shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(48.dp)) {
    Box(contentAlignment = Alignment.Center) { MuonIcon("wifi", Modifier.size(22.dp)) }
}
