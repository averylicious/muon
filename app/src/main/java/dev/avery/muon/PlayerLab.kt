package dev.avery.muon

import android.content.SharedPreferences

enum class PlayerLayout { Today, New }

/** [Tap]: in the tray until the cover is tapped, then on the cover while the tray shows the next song. */
enum class ClosedLyrics { Tap, Tray, Cover, Off }

/** What stays under an open Lyrics or Up next. */
enum class OpenLayout { Volume, NoVolume, Full }

/** What lyrics on the cover do while it is swiped. */
enum class CoverSwipe { Fade, Stay }

internal fun playerLayoutLabel(choice: PlayerLayout) = when (choice) {
    PlayerLayout.Today -> "Today"
    PlayerLayout.New -> "New"
}

internal fun closedLyricsLabel(choice: ClosedLyrics) = when (choice) {
    ClosedLyrics.Tap -> "Tap cover"
    ClosedLyrics.Tray -> "Tray"
    ClosedLyrics.Cover -> "Cover"
    ClosedLyrics.Off -> "Off"
}

internal fun openLayoutLabel(choice: OpenLayout) = when (choice) {
    OpenLayout.Volume -> "Volume"
    OpenLayout.NoVolume -> "No volume"
    OpenLayout.Full -> "Full screen"
}

internal fun coverSwipeLabel(choice: CoverSwipe) = when (choice) {
    CoverSwipe.Fade -> "Fade away"
    CoverSwipe.Stay -> "Stay"
}

internal val COVER_TEXT_SP = 14f..36f
internal val COVER_NEXT_SCALE = 0.5f..1f
internal val COVER_GAP_DP = 8f..80f
internal const val COVER_LINES_MAX = 3

/** Now Playing's layout choices, tried out in the lab. Everything but [layout] applies to [PlayerLayout.New] only. */
data class PlayerLab(
    val layout: PlayerLayout = PlayerLayout.New,
    val closed: ClosedLyrics = ClosedLyrics.Tap,
    val lyricsOpen: OpenLayout = OpenLayout.Volume,
    val queueOpen: OpenLayout = OpenLayout.Volume,
    val coverSwipe: CoverSwipe = CoverSwipe.Fade,
    val coverLines: Int = 2,
    val coverTextSp: Float = 22f,
    val coverNextScale: Float = 0.76f,
    val coverGapDp: Float = 18f,
    val coverShadow: Float = 0.6f,
    /** In Up next, swiping a song towards the end of the row plays it next instead of removing it. */
    val swipePlaysNext: Boolean = true,
) {
    val new: Boolean get() = layout == PlayerLayout.New

    fun open(view: PlayerView): OpenLayout = if (view == PlayerView.Queue) queueOpen else lyricsOpen

    fun lyricsOnCover(tapped: Boolean): Boolean = closed == ClosedLyrics.Cover || closed == ClosedLyrics.Tap && tapped

    fun lyricsInTray(tapped: Boolean): Boolean = closed == ClosedLyrics.Tray || closed == ClosedLyrics.Tap && !tapped

    fun bounded(): PlayerLab = copy(coverLines = coverLines.coerceIn(1, COVER_LINES_MAX),
        coverTextSp = coverTextSp.coerceIn(COVER_TEXT_SP), coverNextScale = coverNextScale.coerceIn(COVER_NEXT_SCALE),
        coverGapDp = coverGapDp.coerceIn(COVER_GAP_DP), coverShadow = coverShadow.coerceIn(0f, 1f))
}

private inline fun <reified T : Enum<T>> SharedPreferences.choice(key: String, default: T): T =
    enumValues<T>().firstOrNull { it.name == getString(key, null) } ?: default

internal fun SharedPreferences.playerLab(): PlayerLab = PlayerLab().let { d ->
    PlayerLab(choice("lab_layout", d.layout), choice("lab_closed_lyrics", d.closed), choice("lab_lyrics_open", d.lyricsOpen),
        choice("lab_queue_open", d.queueOpen), choice("lab_cover_swipe", d.coverSwipe),
        getInt("lab_cover_lines", d.coverLines), getFloat("lab_cover_text", d.coverTextSp),
        getFloat("lab_cover_next_scale", d.coverNextScale), getFloat("lab_cover_gap", d.coverGapDp),
        getFloat("lab_cover_shadow", d.coverShadow), getBoolean("lab_swipe_plays_next", d.swipePlaysNext)).bounded()
}

internal fun SharedPreferences.savePlayerLab(lab: PlayerLab) = edit()
    .putString("lab_layout", lab.layout.name).putString("lab_closed_lyrics", lab.closed.name)
    .putString("lab_lyrics_open", lab.lyricsOpen.name).putString("lab_queue_open", lab.queueOpen.name)
    .putString("lab_cover_swipe", lab.coverSwipe.name).putInt("lab_cover_lines", lab.coverLines)
    .putFloat("lab_cover_text", lab.coverTextSp).putFloat("lab_cover_next_scale", lab.coverNextScale)
    .putFloat("lab_cover_gap", lab.coverGapDp).putFloat("lab_cover_shadow", lab.coverShadow)
    .putBoolean("lab_swipe_plays_next", lab.swipePlaysNext).apply()
