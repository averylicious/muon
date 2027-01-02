package dev.avery.muon

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow

/** Where lyrics show before they are opened. With [Tap], they start in the tray, and a tap on the cover moves them onto it and back. */
enum class ClosedLyrics {
    Tray, Tap, Cover, Off;

    /** [sideways] there is no tray, so its lyrics come up on the cover instead. */
    fun tapsCover(sideways: Boolean): Boolean = this == Tap || this == Tray && sideways

    fun onCover(tapped: Boolean, sideways: Boolean = false): Boolean = this == Cover || tapped && tapsCover(sideways)

    fun inTray(tapped: Boolean): Boolean = this == Tray || this == Tap && !tapped
}

internal fun closedLyricsFrom(stored: String?): ClosedLyrics = ClosedLyrics.entries.firstOrNull { it.name == stored } ?: ClosedLyrics.Tap

internal fun closedLyricsLabel(choice: ClosedLyrics) = when (choice) {
    ClosedLyrics.Tap -> "Tap cover"
    ClosedLyrics.Tray -> "Bottom"
    ClosedLyrics.Cover -> "Cover"
    ClosedLyrics.Off -> "Off"
}

/**
 * How open synced lyrics set the line being sung apart from the rest. [clear] is how many lines on each side of it are kept
 * nearly as readable as it is. The others shrink to [restScale] and fade to [restAlpha], and further with distance.
 */
data class OpenLyrics(val textSp: Float, val restScale: Float, val restAlpha: Float, val clear: Int = 0,
    /** The sung line sits near the middle rather than near the top. */
    val centred: Boolean = true,
    /** Lines turn away from the reader as on a wheel, which flattens them. */
    val turns: Boolean = false) {
    fun alpha(distance: Int): Float {
        val away = abs(distance)
        val out = away - clear
        val seen = when {
            away == 0 -> 1f
            out <= 0 -> (1f + restAlpha) / 2f
            else -> restAlpha * REST_FALLOFF.pow(out - 1)
        }
        // Lines already sung are fainter than the ones to come.
        return if (distance < 0) seen * 0.8f else seen
    }

    fun scale(distance: Int): Float = if (distance == 0) 1f else restScale

    fun flatten(distance: Int): Float = if (!turns) 1f
        else cos(Math.toRadians((abs(distance) * WHEEL_TILT_DEG).coerceAtMost(65f).toDouble())).toFloat()
}

private const val REST_FALLOFF = 0.82f
private const val WHEEL_TILT_DEG = 13f

enum class LyricsLook(internal val open: OpenLyrics) {
    Stage(OpenLyrics(textSp = 38f, restScale = 0.52f, restAlpha = 0.45f, clear = 1)),
    Wheel(OpenLyrics(textSp = 28f, restScale = 0.86f, restAlpha = 0.55f, turns = true)),
}

internal fun lyricsLookFrom(stored: String?): LyricsLook = LyricsLook.entries.firstOrNull { it.name == stored } ?: LyricsLook.Wheel

internal fun lyricsLookLabel(choice: LyricsLook) = when (choice) {
    LyricsLook.Stage -> "Spotlight"
    LyricsLook.Wheel -> "Roller"
}
