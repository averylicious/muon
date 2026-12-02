package dev.avery.muon

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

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
