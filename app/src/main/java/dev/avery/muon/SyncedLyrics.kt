package dev.avery.muon

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.random.Random

/** [atMs] is from the song's start. */
data class LyricLine(val atMs: Long, val text: String)

private val STAMP = Regex("""^\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
private val OFFSET = Regex("""^\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
private const val OFFSET_MAX_MS = 600_000L
private val VOICE_PREFIX = Regex("""^v\d+:\s*""")
private val WORD_STAMP = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")
private val INSTRUMENTAL_TAG = Regex("""^\[instrumental:\s*true\s*]$""", RegexOption.IGNORE_CASE)
private val META_TAG = Regex("""^\[[^\]]+]$""")
// Named keys only, so a section marker such as [Verse 1: Name] stays.
private val FILE_TAGS = Regex("""^(?:\s*\[(?:ti|ar|al|au|lr|by|re|ve|tool|length|offset|la):[^\]]*])+\s*$""", RegexOption.IGNORE_CASE)

/**
 * Parses LRC. Each line starts with `[mm:ss.xx]` stamps; `[offset:±ms]` shifts every line (positive
 * earlier); `v1:` prefixes, inline `<mm:ss.xx>` stamps, and metadata tags are stripped. Lines return
 * in time order, never before 0, keeping blanks as pauses. Null when nothing in [text] is timed.
 */
internal fun parseLrc(text: String): List<LyricLine>? {
    var offset = 0L
    val lines = mutableListOf<LyricLine>()
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        OFFSET.find(line)?.let { offset = it.groupValues[1].toLongOrNull()?.coerceIn(-OFFSET_MAX_MS, OFFSET_MAX_MS) ?: 0L; continue }
        var rest = line
        val starts = mutableListOf<Long>()
        while (true) {
            val stamp = STAMP.find(rest) ?: break
            val (min, sec, frac) = stamp.destructured
            val ms = when (frac.length) { 0 -> 0L; 1 -> frac.toLong() * 100; 2 -> frac.toLong() * 10; else -> frac.toLong() }
            starts += (min.toLong() * 60 + sec.toLong()) * 1000 + ms
            rest = rest.substring(stamp.range.last + 1)
        }
        val words = rest.trim().replaceFirst(VOICE_PREFIX, "").replace(WORD_STAMP, "").trim()
        starts.forEach { lines += LyricLine((it - offset).coerceAtLeast(0), words) }
    }
    return lines.takeIf { it.isNotEmpty() }?.sortedBy { it.atMs }
}

/** True when [text] contains only metadata tags including `[instrumental:true]`. */
internal fun isInstrumentalLrc(text: String): Boolean {
    var tagged = false
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        if (INSTRUMENTAL_TAG.matches(line)) { tagged = true; continue }
        if (!META_TAG.matches(line)) return false
    }
    return tagged
}

/** [text] without the LRC file tags an untimed file can still carry, such as `[ti:Song]`; blank when nothing else is left. */
internal fun withoutFileTags(text: String): String =
    if (text.lineSequence().none(FILE_TAGS::matches)) text
    else text.lineSequence().filterNot(FILE_TAGS::matches).dropWhile(String::isBlank).joinToString("\n")

internal enum class LyricsSource { Lrclib, Tauon }

internal enum class LrclibFallback { NotFound, Unavailable }

internal fun lyricsCredit(synced: Boolean, source: LyricsSource, fallback: LrclibFallback? = null): String {
    val base = when {
        source == LyricsSource.Lrclib -> "Synced lyrics from LRCLIB"
        synced -> "Synced lyrics from Tauon"
        else -> "Plain lyrics from Tauon"
    }
    return when (fallback) {
        null -> base
        LrclibFallback.NotFound -> "$base · not on LRCLIB"
        LrclibFallback.Unavailable -> "$base · LRCLIB unavailable"
    }
}

internal sealed interface LiveLyricsView {
    data class Synced(val lines: List<LyricLine>, val source: LyricsSource, val fallback: LrclibFallback? = null) : LiveLyricsView
    data class Plain(val text: String, val fallback: LrclibFallback? = null) : LiveLyricsView
    data class Message(val text: String) : LiveLyricsView
    data class Error(val text: String) : LiveLyricsView
}

/**
 * Resolves lyrics for a live song: LRCLIB first when [online] is on, then Tauon (parsing LRC when
 * present), preserving why Tauon was used and reporting Instrumental or an LRCLIB failure instead
 * of claiming Tauon simply had no lyrics.
 */
internal suspend fun resolveLiveLyrics(
    online: Boolean,
    lrclib: suspend () -> SyncedLookup?,
    tauon: suspend () -> String,
    tauonError: (Exception) -> String = ::friendlyError,
): LiveLyricsView {
    var fallback: LrclibFallback? = null
    var lrclibInstrumental = false
    var lrclibFailure: Exception? = null
    if (online) {
        val lookup = try { lrclib() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { lrclibFailure = e; null }
        (lookup as? SyncedLookup.Found)?.lrc?.let(::parseLrc)?.let {
            return LiveLyricsView.Synced(it, LyricsSource.Lrclib)
        }
        lrclibInstrumental = lookup == SyncedLookup.Instrumental
        fallback = if (lrclibFailure != null) LrclibFallback.Unavailable else LrclibFallback.NotFound
    }
    val text = try { tauon() }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { return LiveLyricsView.Error(tauonError(e)) }
    parseLrc(text)?.let { return LiveLyricsView.Synced(it, LyricsSource.Tauon, fallback) }
    if (isInstrumentalLrc(text)) return LiveLyricsView.Message("Instrumental")
    withoutFileTags(text).takeIf(String::isNotBlank)?.let { return LiveLyricsView.Plain(it, fallback) }
    if (lrclibInstrumental) return LiveLyricsView.Message("Instrumental")
    lrclibFailure?.let {
        val message = if (it is LrclibBusy) "LRCLIB asked Muon to wait. No lyrics in Tauon."
        else "Couldn't reach LRCLIB. No lyrics in Tauon."
        return LiveLyricsView.Error(message)
    }
    return LiveLyricsView.Message(if (online) "No lyrics found" else "No lyrics in Tauon")
}

/**
 * While playing, a line is shown this early: an LRC stamp marks the first syllable, and the scroll
 * and unblur take about this long to land on it.
 */
internal const val SYNCED_LYRICS_LEAD_MS = 300L

/** The last line that has started by [positionMs] + [leadMs], or -1 before the first. */
internal fun currentLine(lines: List<LyricLine>, positionMs: Long, leadMs: Long = 0L): Int {
    val atMs = positionMs + leadMs
    var low = 0
    var high = lines.size - 1
    var found = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (lines[mid].atMs <= atMs) { found = mid; low = mid + 1 } else high = mid - 1
    }
    return found
}

/**
 * How far the lyrics clock may run past the player's last reading: one missed tick and some slack,
 * so a stall the player has not reported yet cannot carry the lines on.
 */
internal const val LYRICS_EXTRAPOLATION_CAP_MS = POSITION_TICK_MS + 100L

/**
 * The player's position at [nowUptimeMs], extrapolated from [anchorPositionMs] read at
 * [anchorUptimeMs]; held at the reading while not [playing].
 */
internal fun interpolatedPositionMs(anchorPositionMs: Long, anchorUptimeMs: Long, nowUptimeMs: Long, playing: Boolean): Long =
    if (!playing) anchorPositionMs
    else anchorPositionMs + (nowUptimeMs - anchorUptimeMs).coerceIn(0L, LYRICS_EXTRAPOLATION_CAP_MS)

/** A fresh reading may land this far behind the extrapolated clock without being a seek. */
internal const val LYRICS_JITTER_MS = 100L

/** [nextMs], unless it is only jitter behind [shownMs]: a line boundary must not flicker back. */
internal fun steadyPositionMs(shownMs: Long, nextMs: Long): Long =
    if (nextMs < shownMs && shownMs - nextMs <= LYRICS_JITTER_MS) shownMs else nextMs

/** How far LRCLIB's length for a search result may be from the song's own before it is another recording. */
internal const val SYNCED_LENGTH_TOLERANCE_S = 8

/**
 * From LRCLIB's search results, the first with synced lyrics whose length is within
 * [SYNCED_LENGTH_TOLERANCE_S] of [durationS] (any length when the song's is unknown, 0).
 */
internal fun pickSearchResult(results: List<Pair<Double, String?>>, durationS: Int): String? =
    results.firstOrNull { (length, synced) ->
        !synced.isNullOrBlank() && (durationS <= 0 || abs(length - durationS) <= SYNCED_LENGTH_TOLERANCE_S)
    }?.second

/** LRCLIB's answer for a song, fresh or cached. */
internal sealed interface SyncedLookup {
    data class Found(val lrc: String) : SyncedLookup
    /** LRCLIB records the song as having no words. */
    data object Instrumental : SyncedLookup
    data object Missing : SyncedLookup
}

private const val MUON_HOME = "https://github.com/averylicious/muon"

/** LRCLIB asks clients to give their name, version and homepage. */
internal fun lrclibUserAgent(versionName: String?): String =
    versionName?.trim()?.takeIf { it.isNotEmpty() && it.all { c -> c in '!'..'~' } }
        ?.let { "Muon/$it ($MUON_HOME)" } ?: "Muon ($MUON_HOME)"

private const val MIN_PAUSE_MS = 1_000L
// When a 429 or 503 names no usable wait.
private const val DEFAULT_PAUSE_MS = 60_000L
/** A wild Retry-After cannot switch lookups off for the rest of the process. */
internal const val MAX_PAUSE_MS = 60L * 60 * 1000
// LRCLIB suggests up to 30% extra, so throttled clients do not return together.
private const val PAUSE_JITTER = 0.3

/** [header] in either Retry-After form, delta-seconds or HTTP-date, as ms from [wallNowMs]; null if neither. */
internal fun retryAfterMs(header: String?, wallNowMs: Long): Long? {
    val value = header?.trim().orEmpty()
    if (value.isNotEmpty() && value.all(Char::isDigit)) return value.toLongOrNull()?.let { it.coerceAtMost(MAX_PAUSE_MS / 1000) * 1000 } ?: MAX_PAUSE_MS
    val at = try { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME) } catch (e: DateTimeParseException) { return null }
    return (at.toInstant().toEpochMilli() - wallNowMs).coerceAtLeast(0)
}

/** [jitter] is from 0 until 1. */
internal fun lrclibPauseMs(retryAfterMs: Long?, jitter: Double): Long {
    val base = (retryAfterMs ?: DEFAULT_PAUSE_MS).coerceIn(MIN_PAUSE_MS, MAX_PAUSE_MS)
    return base + (base * PAUSE_JITTER * jitter).toLong()
}

/** Thrown instead of asking while LRCLIB's last Retry-After is still running. */
internal class LrclibBusy : IOException("LRCLIB asked Muon to wait")

/** One per process, so a throttled answer pauses every later lookup, not just the one that got it. */
internal class LrclibBackoff(private val clock: () -> Long, private val wallClock: () -> Long, private val jitter: () -> Double) {
    @Volatile private var untilMs = 0L

    fun check() { if (clock() < untilMs) throw LrclibBusy() }

    fun pause(retryAfter: String?) {
        val until = clock() + lrclibPauseMs(retryAfterMs(retryAfter, wallClock()), jitter())
        synchronized(this) { if (until > untilMs) untilMs = until }
    }

    companion object {
        val shared by lazy { LrclibBackoff(SystemClock::elapsedRealtime, System::currentTimeMillis) { Random.nextDouble() } }
    }
}

/**
 * Only ever asked when the user has turned it on: LRCLIB (lrclib.net) is sent the song's title, artist,
 * album and length.
 */
internal class Lrclib(
    private val agent: String,
    private val client: OkHttpClient = Transport.metadataClient,
    private val base: HttpUrl = "https://lrclib.net".toHttpUrl(),
    private val backoff: LrclibBackoff = LrclibBackoff.shared,
) {
    /** Throws on a network failure or while LRCLIB has asked Muon to wait ([LrclibBusy]). */
    suspend fun synced(title: String, artist: String, album: String, durationS: Int): SyncedLookup {
        val exact = base.newBuilder().addPathSegments("api/get")
            .addQueryParameter("track_name", title).addQueryParameter("artist_name", artist)
            .apply { if (album.isNotBlank()) addQueryParameter("album_name", album) }
            .apply { if (durationS > 0) addQueryParameter("duration", durationS.toString()) }.build()
        get(exact)?.let { JSONObject(it) }?.let { o ->
            if (o.optBoolean("instrumental")) return SyncedLookup.Instrumental
            if (!o.isNull("syncedLyrics")) o.getString("syncedLyrics").takeIf { it.isNotBlank() }?.let { return found(it) }
        }
        // v1 search: the documented v2 search is still beta and would take a second request per song.
        val search = base.newBuilder().addPathSegments("api/search")
            .addQueryParameter("track_name", title).addQueryParameter("artist_name", artist).build()
        val results = get(search)?.let { JSONArray(it) } ?: return SyncedLookup.Missing
        return pickSearchResult((0 until results.length()).map { i ->
            val o = results.getJSONObject(i)
            o.optDouble("duration", 0.0) to (if (o.isNull("syncedLyrics")) null else o.optString("syncedLyrics"))
        }, durationS)?.let(this::found) ?: SyncedLookup.Missing
    }

    // Lyrics Muon would refuse to show count as none, so they are not fetched again on every open.
    private fun found(lrc: String) = if (fitsLyricsBudget(lrc)) SyncedLookup.Found(lrc) else SyncedLookup.Missing

    /** The body of a successful answer, or null for 404 (LRCLIB's "not found"). */
    private suspend fun get(url: HttpUrl): String? = withContext(Dispatchers.IO) {
        backoff.check()
        val request = Request.Builder().url(url).header("User-Agent", agent).build()
        client.newCall(request).readCancellable { response ->
            when {
                response.code == 404 -> null
                response.code == 429 || response.code == 503 -> { backoff.pause(response.header("Retry-After")); throw LrclibBusy() }
                !response.isSuccessful -> throw IOException("LRCLIB returned HTTP ${response.code}")
                else -> response.peekBody(RESPONSE_BYTES).string()
            }
        }
    }

    companion object {
        private const val RESPONSE_BYTES = 1L * 1024 * 1024
        @Volatile private var appAgent: String? = null

        fun forApp(context: Context): Lrclib = Lrclib(appAgent ?: lrclibUserAgent(
            try { context.packageManager.getPackageInfo(context.packageName, 0).versionName } catch (e: PackageManager.NameNotFoundException) { null }
        ).also { appAgent = it })
    }
}

/** What LRCLIB matched the song by, so a re-tagged song looks again. */
internal fun syncedLyricsKey(title: String, artist: String, durationS: Int): String =
    MessageDigest.getInstance("SHA-256").digest("${title.lowercase()}\n${artist.lowercase()}\n$durationS".toByteArray())
        .joinToString("") { "%02x".format(it) }

internal const val SYNCED_CACHE_BYTES = 10L * 1024 * 1024
/** Counted from the last read: lyrics in use stay, forgotten ones go. */
internal const val SYNCED_CACHE_TTL_MS = 90L * 24 * 60 * 60 * 1000
/** Counted from the lookup, so LRCLIB is asked again once someone may have added the song. */
internal const val SYNCED_MISS_TTL_MS = 24L * 60 * 60 * 1000

/**
 * LRCLIB's answers, kept only in the app's cache (which Android may also clear, and which is never
 * backed up): least recently read go first past [SYNCED_CACHE_BYTES] on disk. Files are written whole
 * or not at all, and one too large or not UTF-8 is deleted instead of read.
 */
internal class SyncedLyricsCache(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    constructor(context: Context) : this(File(context.cacheDir, "synced-lyrics"))

    /** Pass to [write], so an answer that was in flight when the cache was cleared is dropped. */
    val generation: Int get() = Companion.generation

    /** Null when nothing fresh is kept for [key]. A hit counts as a read for the TTL and LRU order. */
    fun read(key: String): SyncedLookup? = synchronized(LOCK) { readLocked(key) }

    private fun readLocked(key: String): SyncedLookup? {
        val time = now()
        if (pruned.add(dir.path)) prune(time)
        for (kind in KINDS) {
            val file = File(dir, key + kind)
            if (!file.isFile) continue
            if (expired(file, time)) { file.delete(); continue }
            val answer = when (kind) {
                MISS -> return SyncedLookup.Missing
                INSTRUMENTAL -> SyncedLookup.Instrumental
                else -> readLrc(file)?.let { SyncedLookup.Found(it) } ?: run { file.delete(); null }
            } ?: continue
            file.setLastModified(time)
            return answer
        }
        return null
    }

    /** Best effort: a failed write leaves the earlier answer, or none. */
    fun write(key: String, answer: SyncedLookup, generation: Int) = synchronized(LOCK) { writeLocked(key, answer, generation) }

    private fun writeLocked(key: String, answer: SyncedLookup, generation: Int) {
        if (generation != Companion.generation) return
        val (kind, body) = when (answer) {
            is SyncedLookup.Found -> if (fitsLyricsBudget(answer.lrc)) LRC to answer.lrc else return
            SyncedLookup.Instrumental -> INSTRUMENTAL to ""
            SyncedLookup.Missing -> MISS to ""
        }
        dir.mkdirs()
        val target = File(dir, key + kind)
        val temp = File(dir, key + kind + TEMP)
        try {
            temp.writeBytes(body.toByteArray())
            if (!temp.renameTo(target) && !(target.delete() && temp.renameTo(target))) return
        } catch (e: IOException) { return } finally { temp.delete() }
        val time = now()
        target.setLastModified(time)
        KINDS.filter { it != kind }.forEach { File(dir, key + it).delete() }
        prune(time)
    }

    fun clear() {
        synchronized(LOCK) {
            Companion.generation++
            dir.deleteRecursively()
        }
    }

    private fun expired(file: File, time: Long): Boolean {
        val ttl = if (file.name.endsWith(MISS)) SYNCED_MISS_TTL_MS else SYNCED_CACHE_TTL_MS
        return time - file.lastModified() >= ttl
    }

    private fun readLrc(file: File): String? {
        if (file.length() > LYRICS_TEXT_BYTES) return null
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(file.readBytes())).toString()
        } catch (e: IOException) { return null }
        return text.takeIf(::fitsLyricsBudget)
    }

    // Stale and stray files first, then the least recently read until the rest fit.
    private fun prune(time: Long) {
        val kept = dir.listFiles()?.filter { file ->
            file.isFile && !((KINDS.none { file.name.endsWith(it) } || expired(file, time)) && file.delete())
        } ?: return
        var total = kept.sumOf { footprint(it) }
        for (file in kept.sortedBy { it.lastModified() }) {
            if (total <= SYNCED_CACHE_BYTES) break
            val size = footprint(file)
            if (file.delete()) total -= size
        }
    }

    private companion object {
        val LOCK = Any()
        @Volatile var generation = 0
        val pruned = mutableSetOf<String>()
        const val LRC = ".lrc"
        const val INSTRUMENTAL = ".instrumental"
        const val MISS = ".miss"
        const val TEMP = ".tmp"
        val KINDS = listOf(MISS, INSTRUMENTAL, LRC)
        /** Even an empty marker takes a block. */
        const val BLOCK = 4_096L
        fun footprint(file: File) = maxOf(1L, (file.length() + BLOCK - 1) / BLOCK) * BLOCK
    }
}

/**
 * The song's synced lyrics from the cache, or else, given [lrclib], from LRCLIB, whose answer is then
 * cached. Null when the song cannot be matched, or nothing is cached and [lrclib] is null.
 */
internal suspend fun syncedLyrics(cache: SyncedLyricsCache, lrclib: Lrclib?, title: String, artist: String,
    album: String, durationS: Int): SyncedLookup? {
    if (title.isBlank() || artist.isBlank()) return null
    val key = syncedLyricsKey(title, artist, durationS)
    val generation = cache.generation
    withContext(Dispatchers.IO) { cache.read(key) }?.let { return it }
    return lrclib?.synced(title, artist, album, durationS)?.also { withContext(Dispatchers.IO) { cache.write(key, it, generation) } }
}

/**
 * Off by default: nothing is sent to LRCLIB until the user turns it on. Turning it off runs
 * [clearCache], so nothing LRCLIB sent outlives the choice.
 */
@Stable
class LyricsPreferences(private val prefs: SharedPreferences, private val clearCache: () -> Unit = {}) {
    var online by mutableStateOf(prefs.getBoolean(KEY_ONLINE, false))
        private set
    /** Once closed, the Lyrics view's hint stays closed. */
    var hintDismissed by mutableStateOf(prefs.getBoolean(KEY_HINT_DISMISSED, false))
        private set

    fun sync() {
        online = prefs.getBoolean(KEY_ONLINE, false)
        hintDismissed = prefs.getBoolean(KEY_HINT_DISMISSED, false)
    }

    fun chooseOnline(enabled: Boolean) {
        if (enabled == online) return
        online = enabled
        prefs.edit().putBoolean(KEY_ONLINE, enabled).apply()
        if (!enabled) clearCache()
    }

    fun dismissHint() {
        hintDismissed = true
        prefs.edit().putBoolean(KEY_HINT_DISMISSED, true).apply()
    }

    /** Keeps separate [LyricsPreferences] instances aligned across Settings and Now Playing. */
    internal fun observe(): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_ONLINE || key == KEY_HINT_DISMISSED) sync()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        sync()
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private companion object {
        const val KEY_ONLINE = "online_synced_lyrics"
        const val KEY_HINT_DISMISSED = "synced_lyrics_hint_dismissed"
    }
}

@Composable
fun rememberLyricsPreferences(): LyricsPreferences {
    val context = LocalContext.current
    val state = remember(context) {
        val cache = SyncedLyricsCache(context)
        LyricsPreferences(context.getSharedPreferences("lyrics", Context.MODE_PRIVATE)) {
            thread(name = "synced-lyrics-clear") { cache.clear() }
        }
    }
    DisposableEffect(state) {
        val stop = state.observe()
        onDispose(stop)
    }
    return state
}
