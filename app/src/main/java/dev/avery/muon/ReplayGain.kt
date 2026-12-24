package dev.avery.muon

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.MediaItem
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.id3.InternalFrame
import org.json.JSONArray
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow

/**
 * A song's ReplayGain track gain, as `rsgain` wrote it into the file on the desktop. Tauon streams the
 * file's own bytes and copies tags into its Opus downloads.
 *
 * Applied as the player's own volume, never the phone's media volume, so it can only lower a song: a
 * quiet song keeps its level rather than being raised past its peak. Album gain is deliberately unused.
 */
internal data class TrackLoudness(val gainDb: Float, val peak: Float? = null)

/** A larger gain is a damaged tag rather than a real song. */
private const val GAIN_LIMIT_DB = 51f

/** "-12.62 dB", "+1.5 dB" or a bare number; null for anything else. */
internal fun parseGainDb(text: String?): Float? =
    text?.trim()?.removeSuffix("dB")?.removeSuffix("DB")?.trim()?.removePrefix("+")?.toFloatOrNull()
        ?.takeIf { it.isFinite() && it in -GAIN_LIMIT_DB..GAIN_LIMIT_DB }

/**
 * [tags] must be keyed in upper case. R128_TRACK_GAIN is Q7.8 relative to -23 LUFS; adding 5 dB moves
 * it to ReplayGain's -18 LUFS reference.
 */
internal fun trackLoudness(tags: Map<String, String>): TrackLoudness? {
    val peak = tags["REPLAYGAIN_TRACK_PEAK"]?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }
    parseGainDb(tags["REPLAYGAIN_TRACK_GAIN"])?.let { return TrackLoudness(it, peak) }
    val r128 = tags["R128_TRACK_GAIN"]?.trim()?.toIntOrNull() ?: return null
    return TrackLoudness(r128 / 256f + 5f).takeIf { it.gainDb in -GAIN_LIMIT_DB..GAIN_LIMIT_DB }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun trackLoudness(metadata: Metadata?): TrackLoudness? {
    metadata ?: return null
    val tags = buildMap<String, String> {
        for (i in 0 until metadata.length()) when (val entry = metadata.get(i)) {
            is VorbisComment -> {
                // Media3 already upper-cases Xiph keys; R128 is Opus-only, hence read here alone.
                val key = entry.key
                if (key == "REPLAYGAIN_TRACK_GAIN" || key == "REPLAYGAIN_TRACK_PEAK" || key == "R128_TRACK_GAIN")
                    put(key, entry.value)
            }
            is InternalFrame -> if (entry.domain == "com.apple.iTunes") {
                // rsgain's M4A namespace.
                val key = entry.description.uppercase(Locale.ROOT)
                if (key == "REPLAYGAIN_TRACK_GAIN" || key == "REPLAYGAIN_TRACK_PEAK") put(key, entry.text)
            }
            is TextInformationFrame -> if (entry.id == "TXXX") {
                val key = entry.description?.uppercase(Locale.ROOT)
                // rsgain writes single-valued user text, so a multi-value frame is ambiguous.
                if (key == "REPLAYGAIN_TRACK_GAIN" || key == "REPLAYGAIN_TRACK_PEAK")
                    entry.values.singleOrNull()?.let { put(key, it) }
            }
        }
    }
    return trackLoudness(tags)
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun selectedTrackLoudness(tracks: Tracks): TrackLoudness? =
    tracks.groups.asSequence().filter { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
        .flatMap { group -> (0 until group.length).asSequence().filter(group::isTrackSelected)
            .map { group.getTrackFormat(it) } }
        .firstNotNullOfOrNull { trackLoudness(it.metadata) }

/** [offsetDb] is measured from ReplayGain's -18 LUFS reference, so these are -18, -14 and -11 LUFS. */
internal enum class LoudnessTarget(val offsetDb: Float) { Quiet(0f), Normal(4f), Loud(7f) }

internal fun loudnessTargetFrom(stored: String?): LoudnessTarget =
    LoudnessTarget.entries.firstOrNull { it.name == stored } ?: LoudnessTarget.Loud

internal fun loudnessTargetLabel(target: LoudnessTarget): String = when (target) {
    LoudnessTarget.Quiet -> "Quiet"
    LoudnessTarget.Normal -> "Normal"
    LoudnessTarget.Loud -> "Loud"
}

/** Never above 0: the player's volume cannot raise a song. */
internal fun appliedGainDb(loudness: TrackLoudness, target: LoudnessTarget): Float {
    val headroom = loudness.peak?.let { -20f * log10(it) } ?: Float.MAX_VALUE
    return minOf(loudness.gainDb + target.offsetDb, headroom, 0f)
}

internal fun typicalGainDb(gains: Collection<Float>): Float? {
    if (gains.isEmpty()) return null
    val sorted = gains.sorted()
    val mid = sorted.size / 2
    // Finite floats can still overflow when added as Float.
    return if (sorted.size % 2 == 1) sorted[mid]
        else ((sorted[mid - 1].toDouble() + sorted[mid].toDouble()) / 2.0).toFloat()
}

internal fun volumeForGain(gainDb: Float): Float = 10f.pow(gainDb / 20f).coerceIn(0f, 1f)

/** Off by default: turning it on makes most modern songs quieter. */
internal class ReplayGainSettings(private val prefs: SharedPreferences) {
    var enabled by mutableStateOf(enabledFromPreferences())
        private set

    var target by mutableStateOf(targetFromPreferences())
        private set

    fun choose(on: Boolean) {
        if (on == enabled) return
        enabled = on
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
    }

    fun chooseTarget(choice: LoudnessTarget) {
        if (choice == target) return
        target = choice
        prefs.edit().putString(KEY_TARGET, choice.name).apply()
    }

    /** For the playback service, whose instance does not see the app's own [choose] and [chooseTarget]. */
    fun reload() {
        enabled = enabledFromPreferences()
        target = targetFromPreferences()
    }

    private val gains: LinkedHashMap<String, Float> by lazy(::loadGains)
    private var legacyKeys: List<String> = emptyList()
    private var typical: Float? = null

    /** [gainDb] is the tag's own gain, not yet offset or capped, so it holds for every [target]. */
    fun remember(mediaId: String, gainDb: Float) {
        if (!gainDb.isFinite()) return
        val map = gains
        val changed = map[mediaId] != gainDb
        if (!changed && legacyKeys.isEmpty()) return
        if (changed) {
            map.remove(mediaId)
            map[mediaId] = gainDb
            while (map.size > MAX_GAINS) map.remove(map.keys.first())
            typical = null
        }
        val edit = prefs.edit().putString(KEY_GAINS, encodeGains(map))
        for (old in legacyKeys) edit.remove(old)
        legacyKeys = emptyList()
        edit.apply()
    }

    private fun loadGains(): LinkedHashMap<String, Float> {
        val map = LinkedHashMap<String, Float>()
        val raw = try { prefs.getString(KEY_GAINS, null) } catch (_: ClassCastException) { null }
        if (raw != null) runCatching {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val pair = array.optJSONArray(i) ?: continue
                val id = pair.opt(0) as? String ?: continue
                val value = (pair.opt(1) as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: continue
                map.remove(id); map[id] = value
            }
        }
        val oldKeys = ArrayList<String>()
        val saved = ArrayList<Pair<String, Float>>()
        val live = ArrayList<Pair<String, Float>>()
        for ((key, value) in prefs.all) {
            if (!key.startsWith(GAIN_PREFIX)) continue
            oldKeys += key
            val gain = (value as? Float)?.takeIf { it.isFinite() } ?: continue
            val id = key.removePrefix(GAIN_PREFIX)
            if (SavedRef.parse(id) != null) saved += id to gain else live += id to gain
        }
        val keepLive = (MAX_GAINS - saved.size).coerceAtLeast(0)
        for ((id, gain) in live.take(keepLive)) if (id !in map) map[id] = gain
        for ((id, gain) in saved.take(MAX_GAINS)) if (id !in map) map[id] = gain
        while (map.size > MAX_GAINS) map.remove(map.keys.first())
        legacyKeys = oldKeys
        return map
    }

    private fun encodeGains(map: Map<String, Float>): String = JSONArray().apply {
        for ((id, gain) in map) put(JSONArray().put(id).put(gain.toDouble()))
    }.toString()

    private fun typicalGain(): Float? = typical ?: typicalGainDb(gains.values).also { typical = it }

    fun gainFor(mediaId: String?): Float? = mediaId?.let { gains[it] }

    // A stored value of the wrong type reads as absent and stays until the next write replaces it.
    private fun enabledFromPreferences(): Boolean = try {
        prefs.getBoolean(KEY_ENABLED, false)
    } catch (_: ClassCastException) { false }

    private fun targetFromPreferences(): LoudnessTarget = loudnessTargetFrom(try {
        prefs.getString(KEY_TARGET, null)
    } catch (_: ClassCastException) { null })

    /** [mediaId] must be a validated saved-copy handle or null. */
    private fun effectiveGainFor(mediaId: String?): Float? = gainFor(mediaId) ?: typicalGain()

    /**
     * Only a saved-copy handle may reuse its exact remembered gain: a live Tauon ID can be reused for
     * different audio, so it gets the library's typical gain while its tags are absent. Returns a gain
     * even when disabled, so the playback notice can explain what the switch would do.
     */
    fun playbackGainFor(mediaId: String?, selected: TrackLoudness?): Float? {
        val loudness = selected
            ?: effectiveGainFor(mediaId?.takeIf { SavedRef.parse(it) != null })?.let { TrackLoudness(it) }
        return loudness?.let { appliedGainDb(it, target) }
    }

    fun volumeFor(mediaId: String?, selected: TrackLoudness? = null): Float =
        if (!enabled) 1f else playbackGainFor(mediaId, selected)?.let(::volumeForGain) ?: 1f

    companion object {
        const val FILE = "loudness"
        const val KEY_ENABLED = "enabled"
        const val KEY_TARGET = "target"
        internal const val KEY_GAINS = "gains"
        internal const val MAX_GAINS = 200
        private const val GAIN_PREFIX = "gain:"
    }
}

@androidx.compose.runtime.Composable
internal fun rememberReplayGainSettings(): ReplayGainSettings {
    val context = androidx.compose.ui.platform.LocalContext.current
    return androidx.compose.runtime.remember(context) {
        ReplayGainSettings(context.getSharedPreferences(ReplayGainSettings.FILE, android.content.Context.MODE_PRIVATE))
    }
}

internal enum class LoudnessSource { Checking, Missing, Tagged, Estimated }
internal data class LoudnessPlayback(val mediaId: String? = null, val source: LoudnessSource = LoudnessSource.Checking,
    val playing: Boolean = false, val noticeKey: LoudnessNoticeKey? = null) {
    val usable: Boolean get() = source == LoudnessSource.Tagged || source == LoudnessSource.Estimated
    val missingTags: Boolean get() = source == LoudnessSource.Missing || source == LoudnessSource.Estimated
}
internal object PlaybackLoudness {
    var current by mutableStateOf(LoudnessPlayback())
}
/**
 * Reminder identity only: labels tell reused IDs apart. Not audio identity, a gain lookup key or a
 * per-occurrence nonce. Never retain the MediaItem.
 */
internal data class LoudnessNoticeKey(val mediaId: String, val title: String? = null,
    val artist: String? = null, val album: String? = null)
internal fun loudnessNoticeKey(item: MediaItem) = LoudnessNoticeKey(item.mediaId,
    item.mediaMetadata.title?.toString(), item.mediaMetadata.artist?.toString(), item.mediaMetadata.albumTitle?.toString())

internal fun loudnessPlayback(mediaId: String?, checked: Boolean, tagged: Boolean, gain: Float?, playing: Boolean,
    noticeKey: LoudnessNoticeKey? = null) =
    LoudnessPlayback(mediaId, when {
        mediaId == null || !checked -> LoudnessSource.Checking
        tagged -> LoudnessSource.Tagged
        gain != null -> LoudnessSource.Estimated
        else -> LoudnessSource.Missing
    }, playing, noticeKey)

internal class LoudnessNoticeHistory(private val capacity: Int = 64) {
    init { require(capacity > 0) }
    private val recent = LinkedHashSet<LoudnessNoticeKey>()
    fun shouldShow(state: LoudnessPlayback): Boolean {
        val id = state.mediaId ?: return false
        val key = state.noticeKey?.takeIf { it.mediaId == id } ?: LoudnessNoticeKey(id)
        if (!state.playing || !state.missingTags || !recent.add(key)) return false
        if (recent.size > capacity) recent.remove(recent.first())
        return true
    }
}
