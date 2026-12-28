package dev.avery.muon

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerLabTest {
    private lateinit var prefs: SharedPreferences

    @Before fun setUp() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("player-lab-fixture", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @Test fun everyChoiceSurvivesARestart() {
        val chosen = PlayerLab(PlayerLayout.Today, ClosedLyrics.Cover, OpenLayout.Full, OpenLayout.NoVolume, CoverSwipe.Stay,
            coverLines = 3, coverTextSp = 28f, coverNextScale = 0.6f, coverGapDp = 40f, coverShadow = 0.25f, coverRestAlpha = 0.3f, coverRestBlurDp = 2f,
            opened = OpenLyrics(LyricsLook.Wheel, textSp = 30f, restScale = 0.7f, restAlpha = 0.2f, restBlurDp = 1f, clear = 2), swipePlaysNext = false)
        AppearanceSettings(prefs).changePlayerLab(chosen)
        assertEquals(chosen, AppearanceSettings(prefs).playerLab)
    }

    @Test fun aPreviewIsNotStored() {
        val settings = AppearanceSettings(prefs)
        settings.previewPlayerLab(settings.playerLab.copy(coverTextSp = 30f))
        assertEquals(30f, settings.playerLab.coverTextSp, 0f)
        assertEquals(PlayerLab().coverTextSp, AppearanceSettings(prefs).playerLab.coverTextSp, 0f)
    }

    @Test fun unknownAndOutOfRangeValuesAreBroughtBack() {
        prefs.edit().putString("lab_closed_lyrics", "Ceiling").putFloat("lab_cover_text", 400f).putInt("lab_cover_lines", 0).commit()
        val lab = AppearanceSettings(prefs).playerLab
        assertEquals(PlayerLab().closed, lab.closed)
        assertEquals(COVER_TEXT_SP.endInclusive, lab.coverTextSp, 0f)
        assertEquals(1, lab.coverLines)
    }

    @Test fun aTapMovesTheLyricBetweenTheTrayAndTheCoverNeverBoth() {
        for (closed in ClosedLyrics.entries) for (tapped in listOf(false, true)) {
            val lab = PlayerLab(closed = closed)
            assertFalse("$closed $tapped", lab.lyricsOnCover(tapped) && lab.lyricsInTray(tapped))
        }
        assertTrue(PlayerLab(closed = ClosedLyrics.Tap).lyricsInTray(tapped = false))
        assertTrue(PlayerLab(closed = ClosedLyrics.Tap).lyricsOnCover(tapped = true))
    }

    @Test fun sidewaysATapBringsTheTraysLyricsOntoTheCover() {
        val lab = PlayerLab(closed = ClosedLyrics.Tray)
        assertTrue(lab.tapsCover(sideways = true))
        assertTrue(lab.lyricsOnCover(tapped = true, sideways = true))
        assertFalse(lab.lyricsOnCover(tapped = false, sideways = true))
        assertFalse(lab.tapsCover(sideways = false))
        assertFalse(lab.lyricsOnCover(tapped = true, sideways = false))
        assertFalse(PlayerLab(closed = ClosedLyrics.Off).tapsCover(sideways = true))
    }

    // Text that is [length] wide at 1 sp, in a tray 300 wide and [room] tall.
    private fun tray(length: Float, room: Float = 56f) = wrappedText(19f, 14f, room, rowHeight = { it * 26f / 19f }, rowsAt = { kotlin.math.ceil(length * it / 300f).toInt() })

    @Test fun aLongLyricTakesTheNextLinesRowBeforeItGetsSmaller() {
        assertEquals(WrappedText(19f, 1), tray(length = 15f))
        assertEquals(WrappedText(19f, 2), tray(length = 30f))
        assertEquals(WrappedText(16f, 2), tray(length = 37f))
        // Too long at any size: two rows of the smallest, cut short.
        assertEquals(WrappedText(14f, 2), tray(length = 90f))
    }

    @Test fun aLyricStaysOnOneRowWhereTwoDoNotFit() {
        assertEquals(WrappedText(19f, 1), tray(length = 30f, room = 36f))
    }

    @Test fun aFlyingLyricKeepsTheTraysRowsAtFirstAndLandsInItsOwn() {
        assertEquals(0f, openWrapping(0f), 0f)
        assertEquals(0f, openWrapping(0.3f), 0f)
        assertTrue(openWrapping(0.5f) in 0.4f..0.7f)
        assertEquals(1f, openWrapping(0.7f), 0f)
        assertEquals(1f, openWrapping(1f), 0f)
    }

    @Test fun theLastLineRestsOnTheBottomHoweverShort() {
        assertEquals(listOf(26f, 0f), lyricRises(listOf(54f, 20f), gap = 6f))
        assertEquals(listOf(46f, 0f), lyricRises(listOf(27f, 40f), gap = 6f))
        assertEquals(listOf(0f), lyricRises(listOf(27f), gap = 6f))
    }

    @Test fun coverLyricsAreGoneWhereASwipeCommits() {
        assertEquals(1f, coverLyricsAlpha(0f), 0f)
        assertEquals(0.5f, coverLyricsAlpha(-SWIPE_FRACTION / 2), 1e-6f)
        assertEquals(0f, coverLyricsAlpha(SWIPE_FRACTION), 0f)
        assertEquals(0f, coverLyricsAlpha(-1f), 0f)
    }

    @Test fun theSungLineIsAlwaysWholeAndClear() {
        for (look in LyricsLook.entries) with(openLyrics(look)) {
            assertEquals("$look", 1f, alpha(0), 0f)
            assertEquals("$look", 0f, blurDp(0), 0f)
            assertEquals("$look", 1f, scale(0) * flatten(0), 0f)
            for (away in 1..6) assertTrue("$look $away", alpha(away) < 1f && alpha(away) >= alpha(away + 1) && alpha(-away) < alpha(away))
        }
    }

    @Test fun linesKeptClearAreNotBlurred() {
        val lyrics = openLyrics(LyricsLook.Sing).copy(restBlurDp = 2f, clear = 1)
        assertEquals(0f, lyrics.blurDp(1), 0f)
        assertEquals(0f, lyrics.blurDp(-1), 0f)
        assertEquals(2f, lyrics.blurDp(2), 0f)
    }

    @Test fun aWrappedLineIsSungOneRowAfterAnother() {
        val rows = listOf(300f, 100f)
        assertEquals(listOf(0f, 0f), rows.indices.map { sungShare(0f, rows, it) })
        assertEquals(listOf(1f, 0f), rows.indices.map { sungShare(0.75f, rows, it) })
        assertEquals(0.5f, sungShare(0.875f, rows, 1), 1e-4f)
        assertEquals(listOf(1f, 1f), rows.indices.map { sungShare(2f, rows, it) })
    }

    @Test fun aClosingEmptyLineIsPastTheLastWords() {
        fun song(vararg text: String) = text.mapIndexed { i, t -> LyricLine(i * 1000L, t) }
        assertEquals(2, lastWords(song("One", "", "Two", "")))
        assertEquals(1, lastWords(song("One", "Two")))
        assertEquals(-1, lastWords(song("", "")))
    }
}
