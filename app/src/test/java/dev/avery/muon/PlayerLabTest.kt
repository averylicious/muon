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
            coverLines = 3, coverTextSp = 28f, coverNextScale = 0.6f, coverGapDp = 40f, coverShadow = 0.25f, swipePlaysNext = false)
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
        assertEquals(ClosedLyrics.Tap, lab.closed)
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
}
