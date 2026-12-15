package dev.avery.muon

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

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

/** Stands in for a page's Save copies while that button is off screen ([showGlobalPill]); View opens On this device. */
@Composable
internal fun SavingPill(visible: Boolean, batch: ActiveSaveBatch?, modifier: Modifier = Modifier, view: () -> Unit) {
    AnimatedVisibility(visible, modifier,
        enter = fadeIn(motionShort()) + slideInVertically(motionSpatial()) { it / 2 },
        exit = fadeOut(motionShort()) + slideOutVertically(motionShort()) { it / 2 },
        label = "saving pill") {
        val colors = MaterialTheme.colorScheme
        val share by animateFloatAsState(batch?.progress ?: 0f, WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "saving pill")
        val stroke = Stroke(width = with(LocalDensity.current) { 2.5.dp.toPx() }, cap = StrokeCap.Round)
        val track = colors.inverseOnSurface.copy(alpha = 0.25f)
        Surface(shape = RoundedCornerShape(50), color = colors.inverseSurface, contentColor = colors.inverseOnSurface,
            shadowElevation = 6.dp) {
            Row(Modifier.heightIn(min = 48.dp).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                // Indeterminate until the first song settles so "Saving 0 of N" doesn't sit on an empty track.
                if ((batch?.doneCount ?: 0) > 0) CircularWavyProgressIndicator(
                    progress = { share }, modifier = Modifier.size(24.dp), color = colors.inverseOnSurface,
                    trackColor = track, stroke = stroke, trackStroke = stroke, gapSize = 2.dp, wavelength = 10.dp)
                else CircularWavyProgressIndicator(
                    modifier = Modifier.size(24.dp), color = colors.inverseOnSurface,
                    trackColor = track, stroke = stroke, trackStroke = stroke, gapSize = 2.dp, wavelength = 10.dp)
                Spacer(Modifier.width(10.dp))
                Text(batch?.let { "Saving ${it.doneCount} of ${it.totalCount}" } ?: "Saving",
                    style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = view, colors = ButtonDefaults.textButtonColors(contentColor = colors.inversePrimary)) {
                    Text("View")
                }
            }
        }
    }
}

/** Ends a finished batch once Save copies has shown its check. Its own scope, so a batch's progress recomposes only this. */
@Composable
internal fun SaveBatchCleanup() {
    val batch = SaveBatches.batch
    LaunchedEffect(batch) {
        if (batch?.justFinished == true) { delay(SAVE_BATCH_DONE_MS); SaveBatches.clear(batch) }
    }
}
