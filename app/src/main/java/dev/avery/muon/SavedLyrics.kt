package dev.avery.muon

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.runBlocking
import okio.buffer
import okio.source

/**
 * Tauon's plain lyrics for one saved copy, kept so the copy shows them with no network. Fetched only
 * from the Tauon server the copy came from, and only for a song Tauon says has lyrics; LRCLIB is never
 * asked from here. One file per copy, named like [DownloadArt]'s covers. Text outside the lyrics budget
 * is neither written nor read back, and every failure to read is a miss.
 */
internal class SavedLyrics(private val dir: File, private val salt: String,
    private val tauon: (ServerEndpoint, Long) -> String = { endpoint, track -> runBlocking { TauonApi(endpoint).lyrics(track) } }) {

    private fun file(id: String): File = File(dir, savedEntryName(salt, id)).also(::checkPath)

    fun has(id: String): Boolean = try { file(id).isFile } catch (_: IOException) { false }

    /** Null when absent, blank, not UTF-8 or over the lyrics budget. Blocking. */
    fun read(id: String): String? {
        return try {
            val file = file(id)
            if (!file.isFile || file.length() !in 1..LYRICS_RESPONSE_BYTES.toLong()) return null
            val bytes = file.source().buffer().use { source ->
                if (source.request(LYRICS_RESPONSE_BYTES + 1L)) return null
                source.readByteArray()
            }
            decodeSavedLyrics(bytes)
        } catch (_: IOException) { null }
    }

    /** Blank text is not kept. Over the lyrics budget throws [LyricsResourceLimit]. Blocking. */
    fun write(id: String, text: String) {
        if (text.isBlank()) return
        requireLyricsBudget(text)
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > LYRICS_RESPONSE_BYTES) throw LyricsResourceLimit()
        val target = file(id)
        dir.mkdirs()
        checkPath(target)
        val temp = File.createTempFile(target.name + ".", ".tmp", dir)
        try {
            temp.writeBytes(bytes)
            checkPath(target)
            if (!temp.renameTo(target)) throw IOException("Lyrics weren't stored")
        } finally { temp.delete() }
    }

    /**
     * Asks Tauon at [source] ("origin/track", as a played copy or a save records it) and keeps a non-blank
     * answer. Blocking; the metadata client's deadline bounds the call.
     */
    fun fetch(id: String, source: String) {
        if (has(id)) return
        val endpoint = ServerEndpoint.parse(source.substringBeforeLast('/'))
        val track = source.substringAfterLast('/').toLong()
        write(id, tauon(endpoint, track))
    }

    fun remove(id: String) { file(id).delete() }

    /** The stored file's size in bytes; 0 when there is none or it cannot be checked. */
    fun size(id: String): Long = try { file(id).let { if (it.isFile) it.length() else 0L } } catch (_: IOException) { 0L }

    /**
     * Only before anything can fetch or write: deletes every entry file and leftover temporary no ID in
     * [keep] names, and returns the kept IDs' sizes.
     */
    fun sweep(keep: Collection<String>): Map<String, Long> {
        val names = keep.associateBy { savedEntryName(salt, it) }
        val sizes = HashMap<String, Long>()
        for (file in dir.listFiles().orEmpty()) {
            if (!file.name.startsWith("entry-") || !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
            checkPath(file)
            val id = names[file.name]
            if (id == null) file.delete() else sizes[id] = file.length()
        }
        return sizes
    }

    private fun checkPath(file: File) {
        if (dir.absoluteFile != dir.canonicalFile || file.absoluteFile != file.canonicalFile ||
            Files.isSymbolicLink(dir.toPath()) || Files.isSymbolicLink(file.toPath()) ||
            (dir.exists() && !dir.isDirectory)) throw IOException("Saved lyrics path changed")
    }
}

/** Strict UTF-8 within the lyrics budget, and not blank; anything else is null. */
internal fun decodeSavedLyrics(bytes: ByteArray): String? {
    if (bytes.size > LYRICS_RESPONSE_BYTES) return null
    val text = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) { return null }
    return text.takeIf { it.isNotBlank() && fitsLyricsBudget(it) }
}

/** What a saved copy's Lyrics view shows. */
internal sealed interface SavedLyricsView {
    data class Synced(val lines: List<LyricLine>, val source: LyricsSource = LyricsSource.Lrclib) : SavedLyricsView
    data class Plain(val text: String) : SavedLyricsView
    data class Message(val text: String) : SavedLyricsView
}

/**
 * Only what is already on the phone, never the network: cached LRCLIB timing ([cached], null when
 * online lyrics are off), then Tauon's stored lyrics (synced if LRC), then Instrumental.
 */
internal suspend fun savedLyricsView(cached: suspend () -> SyncedLookup?, stored: suspend () -> String?): SavedLyricsView {
    val synced = cached()
    (synced as? SyncedLookup.Found)?.lrc?.let(::parseLrc)?.let { return SavedLyricsView.Synced(it, LyricsSource.Lrclib) }
    stored()?.let { text ->
        parseLrc(text)?.let { return SavedLyricsView.Synced(it, LyricsSource.Tauon) }
        if (isInstrumentalLrc(text)) return SavedLyricsView.Message("Instrumental")
        withoutFileTags(text).takeIf(String::isNotBlank)?.let { return SavedLyricsView.Plain(it) }
    }
    return SavedLyricsView.Message(if (synced == SyncedLookup.Instrumental) "Instrumental" else "No saved lyrics")
}
