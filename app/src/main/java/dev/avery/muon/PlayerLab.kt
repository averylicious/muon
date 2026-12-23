package dev.avery.muon

import android.content.SharedPreferences
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow

enum class PlayerLayout { Today, New }

/** [Tap]: in the tray until the cover is tapped, then on the cover while the tray shows the next song. */
/** With [Tap], lyrics start in the tray, and a tap on the cover moves them onto it and back. */
enum class ClosedLyrics { Tray, Tap, Cover, Off }

/** What stays under an open Lyrics or Up next. */
enum class OpenLayout { Volume, NoVolume, Full }

/** What lyrics on the cover do while it is swiped. */
enum class CoverSwipe { Fade, Stay }

/** How open synced lyrics set the line being sung apart from the rest. */
enum class LyricsLook { Blur, Spotlight, Sing, Stage, Wheel }

/**
 * [clear] is how many lines on each side of the one being sung are kept nearly as readable as it is. The
 * others shrink to [restScale], fade to [restAlpha] and further with distance, and blur by [restBlurDp] a line.
 */
data class OpenLyrics(val look: LyricsLook, val textSp: Float, val restScale: Float, val restAlpha: Float,
    val restBlurDp: Float, val clear: Int) {
    /** The sung line sits near the middle rather than near the top. */
    val centred: Boolean get() = look == LyricsLook.Stage || look == LyricsLook.Wheel
    val sings: Boolean get() = look == LyricsLook.Sing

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

    fun blurDp(distance: Int): Float = (restBlurDp * (abs(distance) - clear)).coerceIn(0f, 8f)

    fun scale(distance: Int): Float = if (distance == 0) 1f else restScale

    /** The wheel turns lines away from the reader, which flattens them. */
    fun flatten(distance: Int): Float = if (look != LyricsLook.Wheel) 1f
        else cos(Math.toRadians((abs(distance) * WHEEL_TILT_DEG).coerceAtMost(65f).toDouble())).toFloat()
}

private const val REST_FALLOFF = 0.82f
private const val WHEEL_TILT_DEG = 13f

internal fun openLyrics(look: LyricsLook): OpenLyrics = when (look) {
    LyricsLook.Blur -> OpenLyrics(look, textSp = 24f, restScale = 1f, restAlpha = 0.8f, restBlurDp = 1.2f, clear = 0)
    LyricsLook.Spotlight -> OpenLyrics(look, textSp = 27f, restScale = 0.88f, restAlpha = 0.34f, restBlurDp = 0f, clear = 1)
    LyricsLook.Sing -> OpenLyrics(look, textSp = 27f, restScale = 0.9f, restAlpha = 0.4f, restBlurDp = 0.8f, clear = 1)
    LyricsLook.Stage -> OpenLyrics(look, textSp = 38f, restScale = 0.52f, restAlpha = 0.45f, restBlurDp = 0f, clear = 1)
    LyricsLook.Wheel -> OpenLyrics(look, textSp = 28f, restScale = 0.86f, restAlpha = 0.55f, restBlurDp = 0f, clear = 0)
}

/** How much of row [row] is sung, 0..1, when a line's rows of [widths] are sung one after another at an even pace. */
internal fun sungShare(progress: Float, widths: List<Float>, row: Int): Float {
    if (widths[row] <= 0f) return 0f
    return ((progress.coerceIn(0f, 1f) * widths.sum() - widths.take(row).sum()) / widths[row]).coerceIn(0f, 1f)
}

internal fun playerLayoutLabel(choice: PlayerLayout) = when (choice) {
    PlayerLayout.Today -> "Today"
    PlayerLayout.New -> "New"
}

internal fun closedLyricsNote(choice: ClosedLyrics) = when (choice) {
    ClosedLyrics.Tray -> "The current line, under the buttons"
    ClosedLyrics.Tap -> "Tap the cover to move lyrics"
    ClosedLyrics.Cover -> "Always over the cover"
    ClosedLyrics.Off -> "The next song shows instead"
}

internal fun closedLyricsLabel(choice: ClosedLyrics) = when (choice) {
    ClosedLyrics.Tap -> "Both"
    ClosedLyrics.Tray -> "Tray"
    ClosedLyrics.Cover -> "Cover"
    ClosedLyrics.Off -> "Hidden"
}

internal fun openLayoutLabel(choice: OpenLayout) = when (choice) {
    OpenLayout.Volume -> "Volume"
    OpenLayout.NoVolume -> "No volume"
    OpenLayout.Full -> "Full screen"
}

internal fun lyricsLookLabel(choice: LyricsLook) = when (choice) {
    LyricsLook.Blur -> "Blur"
    LyricsLook.Spotlight -> "Spotlight"
    LyricsLook.Sing -> "Sing"
    LyricsLook.Stage -> "Stage"
    LyricsLook.Wheel -> "Wheel"
}

internal fun coverSwipeLabel(choice: CoverSwipe) = when (choice) {
    CoverSwipe.Fade -> "Fade away"
    CoverSwipe.Stay -> "Stay"
}

internal val OPEN_TEXT_SP = 18f..44f
internal val OPEN_REST_SCALE = 0.45f..1f
internal val REST_ALPHA = 0.1f..1f
internal val OPEN_REST_BLUR_DP = 0f..4f
internal val COVER_REST_BLUR_DP = 0f..6f
internal const val OPEN_CLEAR_MAX = 2
internal val COVER_TEXT_SP = 14f..36f
internal val COVER_NEXT_SCALE = 0.5f..1f
internal val COVER_GAP_DP = 8f..80f
internal const val COVER_LINES_MAX = 3

/** Now Playing's layout choices, tried out in the lab. Everything but [layout] applies to [PlayerLayout.New] only. */
data class PlayerLab(
    val layout: PlayerLayout = PlayerLayout.New,
    val closed: ClosedLyrics = ClosedLyrics.Tray,
    val lyricsOpen: OpenLayout = OpenLayout.Volume,
    val queueOpen: OpenLayout = OpenLayout.Volume,
    val coverSwipe: CoverSwipe = CoverSwipe.Fade,
    val coverLines: Int = 2,
    val coverTextSp: Float = 22f,
    val coverNextScale: Float = 0.76f,
    val coverGapDp: Float = 18f,
    val coverShadow: Float = 0.6f,
    val coverRestAlpha: Float = 0.82f,
    val coverRestBlurDp: Float = 0f,
    val opened: OpenLyrics = openLyrics(LyricsLook.Spotlight),
    /** In Up next, swiping a song towards the end of the row plays it next instead of removing it. */
    val swipePlaysNext: Boolean = true,
) {
    val new: Boolean get() = layout == PlayerLayout.New
    val opensFull: Boolean get() = lyricsOpen == OpenLayout.Full && queueOpen == OpenLayout.Full

    fun open(view: PlayerView): OpenLayout = if (view == PlayerView.Queue) queueOpen else lyricsOpen

    /** [sideways] there is no tray, so its lyrics come up on the cover instead. */
    fun tapsCover(sideways: Boolean): Boolean = closed == ClosedLyrics.Tap || closed == ClosedLyrics.Tray && sideways

    fun lyricsOnCover(tapped: Boolean, sideways: Boolean = false): Boolean = closed == ClosedLyrics.Cover || tapped && tapsCover(sideways)

    fun lyricsInTray(tapped: Boolean): Boolean = closed == ClosedLyrics.Tray || closed == ClosedLyrics.Tap && !tapped

    fun bounded(): PlayerLab = copy(coverLines = coverLines.coerceIn(1, COVER_LINES_MAX),
        coverTextSp = coverTextSp.coerceIn(COVER_TEXT_SP), coverNextScale = coverNextScale.coerceIn(COVER_NEXT_SCALE),
        coverGapDp = coverGapDp.coerceIn(COVER_GAP_DP), coverShadow = coverShadow.coerceIn(0f, 1f),
        coverRestAlpha = coverRestAlpha.coerceIn(REST_ALPHA), coverRestBlurDp = coverRestBlurDp.coerceIn(COVER_REST_BLUR_DP),
        opened = opened.copy(textSp = opened.textSp.coerceIn(OPEN_TEXT_SP), restScale = opened.restScale.coerceIn(OPEN_REST_SCALE),
            restAlpha = opened.restAlpha.coerceIn(REST_ALPHA), restBlurDp = opened.restBlurDp.coerceIn(OPEN_REST_BLUR_DP),
            clear = opened.clear.coerceIn(0, OPEN_CLEAR_MAX)))
}

private inline fun <reified T : Enum<T>> SharedPreferences.choice(key: String, default: T): T =
    enumValues<T>().firstOrNull { it.name == getString(key, null) } ?: default

internal fun SharedPreferences.playerLab(): PlayerLab = PlayerLab().let { d ->
    PlayerLab(choice("lab_layout", d.layout), choice("lab_closed_lyrics", d.closed), choice("lab_lyrics_open", d.lyricsOpen),
        choice("lab_queue_open", d.queueOpen), choice("lab_cover_swipe", d.coverSwipe),
        getInt("lab_cover_lines", d.coverLines), getFloat("lab_cover_text", d.coverTextSp),
        getFloat("lab_cover_next_scale", d.coverNextScale), getFloat("lab_cover_gap", d.coverGapDp),
        getFloat("lab_cover_shadow", d.coverShadow), getFloat("lab_cover_rest_alpha", d.coverRestAlpha),
        getFloat("lab_cover_rest_blur", d.coverRestBlurDp),
        openLyrics(choice("lab_open_look", d.opened.look)).let { o ->
            o.copy(textSp = getFloat("lab_open_text", o.textSp), restScale = getFloat("lab_open_rest_scale", o.restScale),
                restAlpha = getFloat("lab_open_rest_alpha", o.restAlpha), restBlurDp = getFloat("lab_open_rest_blur", o.restBlurDp),
                clear = getInt("lab_open_clear", o.clear))
        }, getBoolean("lab_swipe_plays_next", d.swipePlaysNext)).bounded()
}

internal fun SharedPreferences.savePlayerLab(lab: PlayerLab) = edit()
    .putString("lab_layout", lab.layout.name).putString("lab_closed_lyrics", lab.closed.name)
    .putString("lab_lyrics_open", lab.lyricsOpen.name).putString("lab_queue_open", lab.queueOpen.name)
    .putString("lab_cover_swipe", lab.coverSwipe.name).putInt("lab_cover_lines", lab.coverLines)
    .putFloat("lab_cover_text", lab.coverTextSp).putFloat("lab_cover_next_scale", lab.coverNextScale)
    .putFloat("lab_cover_gap", lab.coverGapDp).putFloat("lab_cover_shadow", lab.coverShadow)
    .putFloat("lab_cover_rest_alpha", lab.coverRestAlpha).putFloat("lab_cover_rest_blur", lab.coverRestBlurDp)
    .putString("lab_open_look", lab.opened.look.name).putFloat("lab_open_text", lab.opened.textSp)
    .putFloat("lab_open_rest_scale", lab.opened.restScale).putFloat("lab_open_rest_alpha", lab.opened.restAlpha)
    .putFloat("lab_open_rest_blur", lab.opened.restBlurDp).putInt("lab_open_clear", lab.opened.clear)
    .putBoolean("lab_swipe_plays_next", lab.swipePlaysNext).apply()
