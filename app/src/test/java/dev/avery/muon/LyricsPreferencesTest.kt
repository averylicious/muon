package dev.avery.muon

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LyricsPreferencesTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var prefs: SharedPreferences

    @Before fun setUp() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("lyrics-fixture", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @Test fun onlineLyricsAreOffUntilChosen() {
        assertEquals(false, LyricsPreferences(prefs).online)
        assertEquals(false, LyricsPreferences(prefs).hintDismissed)
    }

    @Test fun choicesSurviveARestart() {
        LyricsPreferences(prefs).chooseOnline(true)
        LyricsPreferences(prefs).dismissHint()
        val restarted = LyricsPreferences(prefs)
        assertEquals(true, restarted.online)
        assertEquals(true, restarted.hintDismissed)
    }

    @Test fun turningOnlineLyricsOffClearsWhatLrclibSent() {
        val cache = SyncedLyricsCache(File(folder.root, "synced-lyrics"))
        cache.write("a", SyncedLookup.Found("[00:01.00]Hi"), cache.generation)
        var clears = 0
        val choice = LyricsPreferences(prefs) { clears++; cache.clear() }
        choice.chooseOnline(true)
        assertEquals(0, clears)
        assertEquals(SyncedLookup.Found("[00:01.00]Hi"), cache.read("a"))
        choice.chooseOnline(false)
        choice.chooseOnline(false)
        assertEquals(1, clears)
        assertNull(cache.read("a"))
    }

    @Test fun separateInstancesStayInSyncWhileObserving() {
        val settings = LyricsPreferences(prefs)
        val screen = LyricsPreferences(prefs)
        val stop = screen.observe()
        try {
            settings.chooseOnline(true)
            assertEquals(true, screen.online)
            settings.dismissHint()
            assertEquals(true, screen.hintDismissed)
            settings.chooseOnline(false)
            assertEquals(false, screen.online)
        } finally {
            stop()
        }
        settings.chooseOnline(true)
        assertEquals(false, screen.online)
    }
}
