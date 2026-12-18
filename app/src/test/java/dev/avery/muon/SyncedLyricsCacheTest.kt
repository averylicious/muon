package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SyncedLyricsCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 1_700_000_000_000L
    private val dir by lazy { File(folder.root, "synced-lyrics") }
    private val cache by lazy { SyncedLyricsCache(dir) { now } }
    private val found = SyncedLookup.Found("[00:01.00]Hello")

    @Test fun answersComeBackAsWritten() {
        cache.write("a", found, cache.generation)
        cache.write("b", SyncedLookup.Instrumental, cache.generation)
        cache.write("c", SyncedLookup.Missing, cache.generation)
        assertEquals(found, cache.read("a"))
        assertEquals(SyncedLookup.Instrumental, cache.read("b"))
        assertEquals(SyncedLookup.Missing, cache.read("c"))
        assertNull(cache.read("d"))
    }

    @Test fun aNewAnswerReplacesTheOldAndLeavesNoTemporaryFile() {
        cache.write("a", SyncedLookup.Missing, cache.generation)
        cache.write("a", found, cache.generation)
        assertEquals(found, cache.read("a"))
        assertEquals(listOf("a.lrc"), dir.list()!!.sorted())
    }

    @Test fun aStrayTemporaryFileIsSweptOnTheNextWrite() {
        dir.mkdirs()
        val stray = File(dir, "x.lrc.tmp").apply { writeText("[00:01.00]Half") }
        cache.write("a", SyncedLookup.Missing, cache.generation)
        assertFalse(stray.exists())
    }

    @Test fun lyricsLastNinetyDaysFromTheirLastRead() {
        assertEquals(90 * DAY, SYNCED_CACHE_TTL_MS)
        cache.write("a", found, cache.generation)
        now += 89 * DAY
        assertEquals(found, cache.read("a"))
        now += 89 * DAY
        assertEquals(found, cache.read("a"))
        now += 90 * DAY
        assertNull(cache.read("a"))
        assertFalse(File(dir, "a.lrc").exists())
    }

    @Test fun aMissIsForgottenADayAfterTheLookupHoweverOftenRead() {
        assertEquals(DAY, SYNCED_MISS_TTL_MS)
        cache.write("a", SyncedLookup.Missing, cache.generation)
        now += 23 * HOUR
        assertEquals(SyncedLookup.Missing, cache.read("a"))
        now += HOUR
        assertNull(cache.read("a"))
    }

    @Test fun theLeastRecentlyReadGoFirstPastTenMebibytes() {
        assertEquals(10L * 1024 * 1024, SYNCED_CACHE_BYTES)
        // 15 whole blocks each, so 170 fit and the 171st does not.
        val lrc = SyncedLookup.Found("[00:01.00]" + "a".repeat(15 * 4_096 - 10))
        for (i in 0 until 170) { now += 1_000; cache.write("k$i", lrc, cache.generation) }
        assertEquals(170, dir.list()!!.size)
        now += 1_000
        assertEquals(lrc, cache.read("k0"))
        now += 1_000
        cache.write("k170", lrc, cache.generation)
        assertEquals(170, dir.list()!!.size)
        assertEquals(lrc, cache.read("k0"))
        assertNull(cache.read("k1"))
        assertEquals(lrc, cache.read("k2"))
        assertEquals(lrc, cache.read("k170"))
    }

    @Test fun anOversizedOrMalformedFileIsDeletedUnread() {
        dir.mkdirs()
        val big = File(dir, "big.lrc").apply { writeBytes(ByteArray(LYRICS_TEXT_BYTES.toInt() + 1) { 'a'.code.toByte() }) }
        val bad = File(dir, "bad.lrc").apply { writeBytes(byteArrayOf(0xC3.toByte(), 0x28)) }
        val long = File(dir, "long.lrc").apply { writeText("[00:01.00]a\n".repeat(LYRICS_LINES + 1)) }
        listOf(big, bad, long).forEach { it.setLastModified(now) }
        assertNull(cache.read("big"))
        assertNull(cache.read("bad"))
        assertNull(cache.read("long"))
        assertFalse(big.exists() || bad.exists() || long.exists())
    }

    @Test fun lyricsOverBudgetAreNotWritten() {
        cache.write("a", SyncedLookup.Found("a".repeat(LYRICS_TEXT_UNITS + 1)), cache.generation)
        assertNull(cache.read("a"))
    }

    @Test fun clearingDropsEverythingAndAnyAnswerStillInFlight() {
        val inFlight = cache.generation
        cache.write("a", found, cache.generation)
        cache.clear()
        assertFalse(dir.exists())
        cache.write("b", found, inFlight)
        assertNull(cache.read("b"))
        cache.write("c", found, cache.generation)
        assertEquals(found, cache.read("c"))
        assertTrue(File(dir, "c.lrc").isFile)
    }

    private companion object {
        const val HOUR = 60L * 60 * 1000
        const val DAY = 24 * HOUR
    }
}
