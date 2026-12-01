package dev.avery.muon

import android.content.SharedPreferences
import androidx.media3.common.Player

/** Deliberately not kept: the queue, its shuffled order, the track and the position. */
internal data class PlaybackModes(val shuffle: Boolean = false, val repeat: Int = Player.REPEAT_MODE_OFF)

internal fun repeatModeFrom(stored: Int?): Int = when (stored) {
    Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ONE
    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ALL
    else -> Player.REPEAT_MODE_OFF
}

internal interface PlaybackModeStore {
    fun read(): PlaybackModes
    fun saveShuffle(enabled: Boolean)
    fun saveRepeat(mode: Int)
}

internal interface PlaybackModeTarget {
    fun restore(modes: PlaybackModes)
    fun listen(onShuffle: (Boolean) -> Unit, onRepeat: (Int) -> Unit)
}

/**
 * Call before the media session exists, so no controller sees the defaults. Restoring before listening
 * keeps the restore from being mistaken for a user change; Media3 may still deliver its events once
 * the listener is attached, which writes back what was already stored. Each event must save only its
 * own mode: writing both could store one mode's default over the other's saved value.
 */
internal fun restoreAndPersistPlaybackModes(store: PlaybackModeStore, target: PlaybackModeTarget) {
    target.restore(store.read())
    target.listen(onShuffle = store::saveShuffle, onRepeat = store::saveRepeat)
}

/**
 * A value of the wrong type (an older build, a damaged file) reads as the default rather than crashing
 * the playback service. A process killed before `apply()` reaches disk loses the last change.
 */
internal class PlaybackModePreferences(private val prefs: SharedPreferences) : PlaybackModeStore {
    override fun read(): PlaybackModes = PlaybackModes(
        shuffle = orNull { prefs.getBoolean(KEY_SHUFFLE, false) } ?: false,
        repeat = repeatModeFrom(orNull { prefs.getInt(KEY_REPEAT, Player.REPEAT_MODE_OFF) }),
    )

    override fun saveShuffle(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHUFFLE, enabled).apply()
    }

    override fun saveRepeat(mode: Int) {
        prefs.edit().putInt(KEY_REPEAT, repeatModeFrom(mode)).apply()
    }

    private inline fun <T> orNull(read: () -> T): T? = try { read() } catch (e: ClassCastException) { null }

    companion object {
        const val FILE = "playback"
        private const val KEY_SHUFFLE = "shuffle"
        private const val KEY_REPEAT = "repeat"
    }
}
