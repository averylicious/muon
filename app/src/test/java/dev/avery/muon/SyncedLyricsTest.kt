package dev.avery.muon

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncedLyricsTest {
    @Test fun anAbsurdOffsetNeitherCrashesNorMovesTheWordsOutOfReach() {
        assertEquals(1_000L, parseLrc("[offset:99999999999999999999]\n[00:01.00]a")!!.single().atMs)
        assertEquals(700_000L, parseLrc("[offset:-9000000000]\n[01:40.00]a")!!.single().atMs)
    }

    @Test fun parsesStampsInTimeOrder() {
        val lines = parseLrc("[00:12.50]Second\n[00:01.00]First\n[01:02.345]Third")!!
        assertEquals(listOf(LyricLine(1_000, "First"), LyricLine(12_500, "Second"), LyricLine(62_345, "Third")), lines)
    }

    @Test fun severalStampsRepeatALine() {
        val lines = parseLrc("[00:10.00][00:40.00]Chorus")!!
        assertEquals(listOf(LyricLine(10_000, "Chorus"), LyricLine(40_000, "Chorus")), lines)
    }

    @Test fun tenthsCentisecondsAndMillisecondsAllRead() {
        assertEquals(1_500L, parseLrc("[00:01.5]a")!!.single().atMs)
        assertEquals(1_050L, parseLrc("[00:01.05]a")!!.single().atMs)
        assertEquals(1_005L, parseLrc("[00:01.005]a")!!.single().atMs)
        assertEquals(1_000L, parseLrc("[00:01]a")!!.single().atMs)
    }

    /** LRC's offset is positive for earlier; no line moves before the song starts. */
    @Test fun offsetMovesEveryLineAndNeverBeforeZero() {
        val lines = parseLrc("[offset:+500]\n[00:02.00]a\n[00:00.20]b")!!
        assertEquals(listOf(LyricLine(0, "b"), LyricLine(1_500, "a")), lines)
    }

    @Test fun metadataIsIgnoredAndBlankLinesStayAsPauses() {
        val lines = parseLrc("[ar:Someone]\n[ti:Song]\n[00:01.00]Words\n[00:05.00]")!!
        assertEquals(listOf(LyricLine(1_000, "Words"), LyricLine(5_000, "")), lines)
    }

    @Test fun plainTextIsNotSynced() {
        assertNull(parseLrc("Just words\nno times"))
        assertNull(parseLrc(""))
    }

    @Test fun theSungLineIsTheLastThatHasStarted() {
        val lines = listOf(LyricLine(1_000, "a"), LyricLine(5_000, "b"), LyricLine(9_000, "c"))
        assertEquals(-1, currentLine(lines, 500))
        assertEquals(0, currentLine(lines, 1_000))
        assertEquals(1, currentLine(lines, 8_999))
        assertEquals(2, currentLine(lines, 60_000))
        assertEquals(-1, currentLine(emptyList(), 1_000))
    }

    @Test fun aPlayingLineIsShownByTheLeadAndAPausedOneExactly() {
        val lines = listOf(LyricLine(1_000, "a"), LyricLine(5_000, "b"), LyricLine(12_000, "c"))
        assertEquals(0, currentLine(lines, 4_699, SYNCED_LYRICS_LEAD_MS))
        assertEquals(1, currentLine(lines, 4_700, SYNCED_LYRICS_LEAD_MS))
        assertEquals(0, currentLine(lines, 4_700, 0L))
        assertEquals(1, currentLine(lines, 5_000, 0L))
        assertEquals(2, currentLine(lines, 12_000, 0L))
        assertEquals(-1, currentLine(lines, 0, SYNCED_LYRICS_LEAD_MS))
        assertEquals(-1, currentLine(listOf(LyricLine(12_000, "late")), 0, SYNCED_LYRICS_LEAD_MS))
        assertEquals(0, currentLine(listOf(LyricLine(200, "early")), 0, SYNCED_LYRICS_LEAD_MS))
    }

    @Test fun thePlayingClockAdvancesWithTimeUpToTheCap() {
        assertEquals(10_000L, interpolatedPositionMs(10_000, 500, 500, playing = true))
        assertEquals(10_050L, interpolatedPositionMs(10_000, 500, 550, playing = true))
        assertEquals(10_250L, interpolatedPositionMs(10_000, 500, 750, playing = true))
        assertEquals(10_000L + LYRICS_EXTRAPOLATION_CAP_MS, interpolatedPositionMs(10_000, 500, 60_000, playing = true))
        assertEquals(10_000L, interpolatedPositionMs(10_000, 500, 400, playing = true))
        assertEquals(2_000L, interpolatedPositionMs(2_000, 760, 760, playing = true))
        assertEquals(90_100L, interpolatedPositionMs(90_000, 760, 860, playing = true))
    }

    @Test fun aPausedClockHoldsTheReading() {
        assertEquals(10_000L, interpolatedPositionMs(10_000, 500, 900, playing = false))
        assertEquals(10_000L, interpolatedPositionMs(10_000, 500, 60_000, playing = false))
    }

    @Test fun jitterBehindTheClockIsHeldButASeekIsTaken() {
        assertEquals(10_260L, steadyPositionMs(10_260, 10_250))
        assertEquals(10_260L, steadyPositionMs(10_260, 10_260 - LYRICS_JITTER_MS))
        assertEquals(10_300L, steadyPositionMs(10_260, 10_300))
        assertEquals(2_000L, steadyPositionMs(10_260, 2_000))
        assertEquals(60_000L, steadyPositionMs(10_260, 60_000))
    }

    @Test fun aSearchResultMustBeSyncedAndNearTheSongsLength() {
        val results = listOf(200.0 to null, 260.0 to "[00:01.00]far", 203.0 to "[00:01.00]near")
        assertEquals("[00:01.00]near", pickSearchResult(results, durationS = 200))
        assertEquals("[00:01.00]far", pickSearchResult(results, durationS = 0))
        assertNull(pickSearchResult(listOf(200.0 to ""), durationS = 200))
    }

    @Test fun voicePrefixesAndInlineWordStampsAreStripped() {
        val lrc = """
            [ti:Heart Of Gold]
            [00:30.44]v1:We Start
            [00:32.873]v2: <00:32.873>I <00:33.100>been <00:33.500>e<00:33.700>nough<00:34.000>
            [bg: <00:35.000>Background]
        """.trimIndent()
        assertEquals(
            listOf(LyricLine(30_440, "We Start"), LyricLine(32_873, "I been enough")),
            parseLrc(lrc),
        )
    }

    @Test fun instrumentalTagOnlyCountsWithoutWords() {
        assertTrue(isInstrumentalLrc("[instrumental:true]\n"))
        assertTrue(isInstrumentalLrc("[ti:Track]\n[INSTRUMENTAL: true]"))
        assertFalse(isInstrumentalLrc("[instrumental:true]\nActual lyrics"))
        assertFalse(isInstrumentalLrc("[ti:Track]\n"))
    }

    @Test fun untimedLyricsLoseTheirFileTagsButKeepSectionMarkers() {
        assertEquals("The sun\nThe world", withoutFileTags(
            "[ti:Myself]\n[ar:Hurshel]\r\n[by:Mornye via Paxsenix API (source: Apple Music)]\n\nThe sun\nThe world"))
        assertEquals("Line", withoutFileTags("[TI:Myself] [offset:+200]\nLine"))
        val sections = "[Chorus]\nLa la\n\n[Verse 1: Name]\n[by: the river] we sat"
        assertEquals(sections, withoutFileTags(sections))
        assertEquals("", withoutFileTags("[ti:Myself]\n[al:Myself]\n"))
    }

    @Test fun liveLyricsWithOnlyFileTagsCountAsNone() = runBlocking {
        suspend fun live(stored: String) = resolveLiveLyrics(online = false, lrclib = { null }, tauon = { stored })
        assertEquals(LiveLyricsView.Plain("The sun"), live("[ti:Myself]\n\nThe sun"))
        assertEquals(LiveLyricsView.Message("No lyrics in Tauon"), live("[ti:Myself]\n"))
    }

    @Test fun liveResolutionPrefersLrclibWhenOnlineAndMarksFallback() {
        runBlocking {
        var tauonCalls = 0
        val found = resolveLiveLyrics(
            online = true,
            lrclib = { SyncedLookup.Found("[00:01.00]From LRCLIB") },
            tauon = { tauonCalls++; "From Tauon" },
        )
        assertEquals(LiveLyricsView.Synced(listOf(LyricLine(1_000, "From LRCLIB")), LyricsSource.Lrclib), found)
        assertEquals(0, tauonCalls)

        val tauonLrc = resolveLiveLyrics(
            online = true,
            lrclib = { SyncedLookup.Missing },
            tauon = { "[00:02.00]v1:From Tauon" },
        )
        assertEquals(
            LiveLyricsView.Synced(listOf(LyricLine(2_000, "From Tauon")), LyricsSource.Tauon, LrclibFallback.NotFound),
            tauonLrc,
        )

        val tauonPlain = resolveLiveLyrics(
            online = true,
            lrclib = { SyncedLookup.Missing },
            tauon = { "Plain words" },
        )
        assertEquals(LiveLyricsView.Plain("Plain words", LrclibFallback.NotFound), tauonPlain)

        val lrclibInstrumental = resolveLiveLyrics(
            online = true,
            lrclib = { SyncedLookup.Instrumental },
            tauon = { "" },
        )
        assertEquals(LiveLyricsView.Message("Instrumental"), lrclibInstrumental)

        val tauonInstrumental = resolveLiveLyrics(
            online = true,
            lrclib = { SyncedLookup.Missing },
            tauon = { "[instrumental:true]\n" },
        )
        assertEquals(LiveLyricsView.Message("Instrumental"), tauonInstrumental)

        val noneAnywhere = resolveLiveLyrics(
            online = true,
            lrclib = { SyncedLookup.Missing },
            tauon = { "" },
        )
        assertEquals(LiveLyricsView.Message("No lyrics found"), noneAnywhere)
        }
    }

    @Test fun liveResolutionReportsLrclibFailureAndNeverAsksLrclibWhenOff() {
        runBlocking {
        val fallbackOnError = resolveLiveLyrics(
            online = true,
            lrclib = { throw IOException("timeout") },
            tauon = { "[00:03.00]Local LRC" },
        )
        assertEquals(
            LiveLyricsView.Synced(listOf(LyricLine(3_000, "Local LRC")), LyricsSource.Tauon, LrclibFallback.Unavailable),
            fallbackOnError,
        )

        val busyAndEmpty = resolveLiveLyrics(
            online = true,
            lrclib = { throw LrclibBusy() },
            tauon = { "" },
        )
        assertEquals(LiveLyricsView.Error("LRCLIB asked Muon to wait. No lyrics in Tauon."), busyAndEmpty)

        val errorAndEmpty = resolveLiveLyrics(
            online = true,
            lrclib = { throw IOException("offline") },
            tauon = { "" },
        )
        assertEquals(LiveLyricsView.Error("Couldn't reach LRCLIB. No lyrics in Tauon."), errorAndEmpty)

        var lrclibCalls = 0
        val offlineLrc = resolveLiveLyrics(
            online = false,
            lrclib = { lrclibCalls++; SyncedLookup.Found("[00:01.00]No") },
            tauon = { "[00:04.00]Tauon timed" },
        )
        assertEquals(0, lrclibCalls)
        assertEquals(LiveLyricsView.Synced(listOf(LyricLine(4_000, "Tauon timed")), LyricsSource.Tauon), offlineLrc)

        val offlineEmpty = resolveLiveLyrics(online = false, lrclib = { lrclibCalls++; null }, tauon = { "" })
        assertEquals(0, lrclibCalls)
        assertEquals(LiveLyricsView.Message("No lyrics in Tauon"), offlineEmpty)

        val tauonFailed = resolveLiveLyrics(
            online = false,
            lrclib = { null },
            tauon = { throw IOException("boom") },
            tauonError = { "Tauon failed" },
        )
        assertEquals(LiveLyricsView.Error("Tauon failed"), tauonFailed)

        assertThrows(CancellationException::class.java) {
            runBlocking { resolveLiveLyrics(online = true, lrclib = { throw CancellationException("cancelled") }, tauon = { "" }) }
        }
        }
    }

    @Test fun lyricsCreditsNameTheSourceAndFallbackReason() {
        assertEquals("Synced lyrics from LRCLIB", lyricsCredit(synced = true, LyricsSource.Lrclib))
        assertEquals("Synced lyrics from Tauon", lyricsCredit(synced = true, LyricsSource.Tauon))
        assertEquals("Synced lyrics from Tauon · not on LRCLIB", lyricsCredit(synced = true, LyricsSource.Tauon, LrclibFallback.NotFound))
        assertEquals("Synced lyrics from Tauon · LRCLIB unavailable", lyricsCredit(synced = true, LyricsSource.Tauon, LrclibFallback.Unavailable))
        assertEquals("Plain lyrics from Tauon", lyricsCredit(synced = false, LyricsSource.Tauon))
        assertEquals("Plain lyrics from Tauon · not on LRCLIB", lyricsCredit(synced = false, LyricsSource.Tauon, LrclibFallback.NotFound))
        assertEquals("Plain lyrics from Tauon · LRCLIB unavailable", lyricsCredit(synced = false, LyricsSource.Tauon, LrclibFallback.Unavailable))
    }

    @Test fun theCacheKeyIgnoresCaseButNotLength() {
        assertEquals(syncedLyricsKey("Song", "Artist", 200), syncedLyricsKey("song", "ARTIST", 200))
        assertNotEquals(syncedLyricsKey("Song", "Artist", 200), syncedLyricsKey("Song", "Artist", 201))
    }
}
