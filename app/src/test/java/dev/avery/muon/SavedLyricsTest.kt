package dev.avery.muon

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class SavedLyricsTest {
    private val dir: File = Files.createTempDirectory("saved-lyrics").toFile()
    private val entry = "saved/2f1c3a8e-0f4e-4b8e-9b0e-6c1d2e3f4a5b"
    private val other = "saved/7d9e0a1b-2c3d-4e5f-8a6b-7c8d9e0f1a2b"

    @After fun clean() { dir.deleteRecursively() }

    private fun store(tauon: (ServerEndpoint, Long) -> String = { _, _ -> throw AssertionError("No network expected") }) =
        SavedLyrics(dir, SAVED_ENTRY_SALT, tauon)

    @Test fun lyricsAreKeptAtomicallyUnderAFlatNameAndFoundOnlyByTheirOwnId() {
        val lyrics = store()
        lyrics.write(entry, "First line\nSecond line ♪")
        assertEquals("First line\nSecond line ♪", lyrics.read(entry))
        assertTrue(lyrics.has(entry))
        assertNull(lyrics.read(other))
        assertEquals(listOf(savedEntryName(SAVED_ENTRY_SALT, entry)), dir.list()!!.toList())
        assertEquals("First line\nSecond line ♪".toByteArray().size.toLong(), lyrics.size(entry))
        lyrics.remove(other)
        assertTrue(lyrics.has(entry))
        lyrics.remove(entry)
        assertFalse(lyrics.has(entry))
        assertEquals(0L, lyrics.size(entry))
    }

    @Test fun aKeyWithPathCharactersNeverBecomesAPathSegment() {
        val lyrics = SavedLyrics(dir, PLAYED_ENTRY_SALT)
        val key = playedKey("saved/../../escape")
        lyrics.write(key, "Words")
        assertEquals("Words", lyrics.read(key))
        assertEquals(listOf(savedEntryName(PLAYED_ENTRY_SALT, key)), dir.list()!!.toList())
        assertNotEquals("Each store salts its own names", savedEntryName(SAVED_ENTRY_SALT, key), savedEntryName(PLAYED_ENTRY_SALT, key))
    }

    @Test fun blankAndOverBudgetTextIsNeverStored() {
        val lyrics = store()
        lyrics.write(entry, "  \n ")
        assertFalse(lyrics.has(entry))
        assertThrows(LyricsResourceLimit::class.java) { lyrics.write(entry, "x".repeat(LYRICS_TEXT_UNITS + 1)) }
        assertThrows(LyricsResourceLimit::class.java) { lyrics.write(entry, "a\n".repeat(LYRICS_LINES)) }
        assertFalse(lyrics.has(entry))
        assertEquals("No temporary is left behind", 0, dir.list()?.size ?: 0)
    }

    @Test fun corruptOversizedOrOverBudgetFilesReadAsMissing() {
        val lyrics = store()
        val file = File(dir, savedEntryName(SAVED_ENTRY_SALT, entry))
        dir.mkdirs()
        file.writeBytes(byteArrayOf(0x61, 0xC3.toByte(), 0x28))
        assertNull("Malformed UTF-8", lyrics.read(entry))
        file.writeBytes(ByteArray(LYRICS_RESPONSE_BYTES + 1) { 'a'.code.toByte() })
        assertNull("Over 512 KiB", lyrics.read(entry))
        file.writeText("a\n".repeat(LYRICS_LINES))
        assertNull("Over the line budget", lyrics.read(entry))
        file.writeText("   ")
        assertNull("Blank", lyrics.read(entry))
        file.writeText("Fine")
        assertEquals("Fine", lyrics.read(entry))
    }

    @Test fun fetchAsksOnlyTheGivenTauonOnceAndKeepsItsAnswer() {
        val asked = ArrayList<Pair<String, Long>>()
        val lyrics = store { endpoint, track -> asked += endpoint.origin to track; "From Tauon" }
        lyrics.fetch(entry, "http://192.168.1.10:7814/42")
        lyrics.fetch(entry, "http://192.168.1.10:7814/42")
        assertEquals(listOf("http://192.168.1.10:7814" to 42L), asked)
        assertEquals("From Tauon", lyrics.read(entry))
        store { _, _ -> "" }.fetch(other, "http://192.168.1.10:7814/43")
        assertFalse("A blank answer keeps nothing", lyrics.has(other))
    }

    @Test fun startupSweepDeletesOrphansAndLeftoverTemporariesAndCountsTheRest() {
        val lyrics = store()
        lyrics.write(entry, "Kept")
        lyrics.write(other, "Orphan")
        File(dir, savedEntryName(SAVED_ENTRY_SALT, entry) + ".123.tmp").writeText("partial")
        val unrelated = File(dir, "notes.txt").apply { writeText("not ours") }
        val sizes = lyrics.sweep(listOf(entry))
        assertEquals(mapOf(entry to 4L), sizes)
        assertTrue(lyrics.has(entry))
        assertFalse(lyrics.has(other))
        assertTrue("Only entry files are swept", unrelated.exists())
        assertEquals(setOf(savedEntryName(SAVED_ENTRY_SALT, entry), "notes.txt"), dir.list()!!.toSet())
    }

    @Test fun aSavedCopyShowsCachedSyncedThenStoredPlainThenInstrumentalThenNothing() = runBlocking {
        val lrc = "[00:01.00]Hello"
        val order = ArrayList<String>()
        suspend fun view(cached: SyncedLookup?, stored: String?) = savedLyricsView(
            cached = { order += "cached"; cached }, stored = { order += "stored"; stored })

        val synced = view(SyncedLookup.Found(lrc), "Plain")
        assertEquals(SavedLyricsView.Synced(requireNotNull(parseLrc(lrc)), LyricsSource.Lrclib), synced)
        assertEquals("Stored text is not read when timed lyrics are cached", listOf("cached"), order)
        assertEquals(
            SavedLyricsView.Synced(requireNotNull(parseLrc(lrc)), LyricsSource.Tauon),
            view(SyncedLookup.Missing, lrc),
        )
        assertEquals(SavedLyricsView.Missing(NoLyrics.Instrumental), view(null, "[instrumental:true]\n"))
        assertEquals(SavedLyricsView.Plain("Plain"), view(null, "Plain"))
        assertEquals(SavedLyricsView.Plain("Plain"), view(null, "[ti:Myself]\n[by:Someone]\n\nPlain"))
        assertEquals(SavedLyricsView.Missing(NoLyrics.NotOffline), view(null, "[ti:Myself]\n"))
        assertEquals(SavedLyricsView.Plain("Plain"), view(SyncedLookup.Instrumental, "Plain"))
        assertEquals(SavedLyricsView.Plain("Plain"), view(SyncedLookup.Missing, "Plain"))
        assertEquals(SavedLyricsView.Missing(NoLyrics.Instrumental), view(SyncedLookup.Instrumental, null))
        assertEquals(SavedLyricsView.Missing(NoLyrics.NotOffline), view(SyncedLookup.Missing, null))
        assertEquals(SavedLyricsView.Missing(NoLyrics.NotOffline), view(null, null))
    }

    @Test fun decodingIsStrict() {
        assertEquals("ok", decodeSavedLyrics("ok".toByteArray()))
        assertNull(decodeSavedLyrics(byteArrayOf(0xFF.toByte())))
        assertNull(decodeSavedLyrics(ByteArray(0)))
    }
}
