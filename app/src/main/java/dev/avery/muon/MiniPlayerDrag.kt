package dev.avery.muon

import androidx.compose.ui.input.pointer.util.VelocityTracker1D
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The least a slow release must travel; on a phone [sheetReleaseDistance] asks for more. */
internal val MINI_DRAG_OPEN: Dp = 48.dp

/** [drag] and [velocity] are the finger's own, negative upwards. */
internal fun miniDragOpens(drag: Float, threshold: Float, eligible: Boolean = true, velocity: Float = 0f,
    flick: SheetFlick = SheetFlick.None): Boolean =
    eligible && sheetReleaseCommits(-drag, -velocity, threshold, flick)

/**
 * Negative is upwards. A drag that crosses the touch slop downwards begins no preview, so it shows no scrim
 * and leaves the library in the accessibility tree.
 */
internal fun playerPreviewMayBegin(travel: Float): Boolean = travel < 0f

/**
 * One finger's gesture on the mini player, from touch-down to lift.
 *
 * Android batches movement per frame, and the slop helper hides the events before the one that crossed
 * the touch slop, so a brief flick may arrive as only the touch-down, one slop-crossing event with its
 * historical points, and the lift. `VelocityTracker1D`'s `Impulse` strategy estimates from two samples
 * whatever `ComposeUiFlags.isVelocityTrackerMinSampleSizeFixEnabled` says; the 2D tracker's `Lsq2` does not.
 *
 * The drag helpers hand a gesture over to another pressed finger when the first one lifts. A sample from
 * any other finger abandons the trace, so its absolute position is never read as this finger's travel or
 * speed; an abandoned trace never commits anything.
 *
 * Positions are the mini player's own, which does not move while it carries a preview. Times are pointer
 * event times, including the lift, so a finger that stopped before lifting is judged by when it stopped
 * and when it lifted, not by when the app processed the release.
 */
internal class FlickTrace {
    private val tracker = VelocityTracker1D(isDataDifferential = false)
    private var finger = 0L
    private var downY = 0f
    private var lastY = 0f
    private var lastMoveMillis = 0L

    /** Cleared only by the next [down]. */
    var abandoned = false
        private set

    fun down(finger: Long, timeMillis: Long, y: Float) {
        tracker.resetTracking()
        this.finger = finger
        abandoned = false
        downY = y
        lastY = y
        lastMoveMillis = timeMillis
        tracker.addDataPoint(timeMillis, y)
    }

    /** Returns false, abandoning the trace, for another finger. */
    fun sample(finger: Long, timeMillis: Long, y: Float): Boolean {
        if (abandoned || finger != this.finger) {
            abandoned = true
            return false
        }
        // An unmoved sample, such as a lift where the last move was, would read as a stop.
        if (y != lastY) {
            lastY = y
            lastMoveMillis = timeMillis
            tracker.addDataPoint(timeMillis, y)
        }
        return true
    }

    /** Negative upwards, including the part spent in the slop. */
    val travel: Float get() = if (abandoned) 0f else lastY - downY

    /** In pixels per second, negative upwards; zero if the finger had stopped before the lift. */
    fun releaseVelocity(upMillis: Long): Float =
        if (abandoned) 0f else sheetReleaseVelocity(tracker.calculateVelocity(), lastMoveMillis, upMillis)
}
