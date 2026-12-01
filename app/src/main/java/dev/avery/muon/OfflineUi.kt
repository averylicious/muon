package dev.avery.muon

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

/**
 * Shown only on saved copies, never on a live song: a copy saved under a track number does not tell
 * what that number plays now.
 */
@Composable
internal fun DownloadBadge(mark: DownloadMark?) {
    if (mark == null) return
    val colors = MaterialTheme.colorScheme
    Box(Modifier.padding(start = 8.dp).size(20.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        when (mark) {
            DownloadMark.Done -> Box(Modifier.size(20.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalContentColor provides colors.onPrimary) { MuonIcon("check", Modifier.size(14.dp)) }
            }
            DownloadMark.Downloading -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            DownloadMark.Queued -> Canvas(Modifier.size(16.dp)) {
                drawCircle(colors.outline, style = Stroke(1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.5.dp.toPx()))))
            }
        }
    }
}

/**
 * Each press of Save copies saves new ones: whether a copy kept earlier under the same track numbers is
 * still these songs is not known, so this never says they are already saved and never removes anything.
 */
@Composable
internal fun DownloadAll(tracks: List<TauonTrack>, endpoint: ServerEndpoint?) {
    if (endpoint == null) return
    val playable = tracks.filter { it.playable }
    if (playable.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val estimate = "${playable.size} ${if (playable.size == 1) "song" else "songs"}, about ${formatBytes(downloadEstimate(playable))}"
    Text("Saves $estimate on this device.", style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp))
}
