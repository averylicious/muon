package dev.avery.muon

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Disposable preferences: persistent settings/fallback contract, not tagged playback or audio QA. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReplayGainSettingsTest {
    private lateinit var prefs: SharedPreferences

    @Before fun setUp() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("loudness-settings-fixture", Context.MODE_PRIVATE)
        // Quiet leaves gains as tagged, so the fallback tests read in the tags' own numbers.
        prefs.edit().clear().putString(ReplayGainSettings.KEY_TARGET, LoudnessTarget.Quiet.name).commit()
    }

    @Test fun freshSettingsAreOffAndUnknownTracksStayAtUnityUntilAGainExists() {
        val settings = ReplayGainSettings(prefs)
        assertFalse(settings.enabled)
        assertNull(settings.playbackGainFor(A, null))
        assertFalse(loudnessPlayback(A, true, false, settings.playbackGainFor(A, null), true).usable)
        assertEquals(1f, settings.volumeFor(A), 0f)
        settings.choose(true)
        assertEquals(1f, settings.volumeFor(A), 0f)
        settings.remember(A, -6f)
        assertEquals(-6f, settings.playbackGainFor(B, null)!!, 0f)
        assertTrue(loudnessPlayback(B, true, false, settings.playbackGainFor(B, null), true).usable)
        assertEquals(volumeForGain(-6f), settings.volumeFor(A), 0.00001f)
        assertEquals(volumeForGain(-6f), settings.volumeFor(null), 0.00001f)
    }

    @Test fun recreationKeepsTheSwitchAndEndpointSpecificGainWithoutTouchingOtherPreferences() {
        prefs.edit().putString("unrelated", "kept").commit()
        val original = ReplayGainSettings(prefs)
        original.choose(true)
        original.remember(A, -6f)
        original.remember(B, -18f)
        val restored = ReplayGainSettings(prefs)
        assertTrue(restored.enabled)
        assertEquals(-6f, restored.gainFor(A)!!, 0f)
        assertEquals(-18f, restored.gainFor(B)!!, 0f)
        assertEquals(volumeForGain(-12f), restored.volumeFor(A), 0.00001f)
        assertEquals(volumeForGain(-12f), restored.volumeFor(B), 0.00001f)
        assertEquals(volumeForGain(-6f), restored.volumeFor(A, TrackLoudness(-6f)), 0.00001f)
        assertEquals(volumeForGain(-18f), restored.volumeFor(B, TrackLoudness(-18f)), 0.00001f)
        assertEquals("kept", prefs.getString("unrelated", null))
    }

    @Test fun rememberedGainChangesInvalidateTheFallbackMedianAndIgnoreUnrelatedValues() {
        prefs.edit().putFloat("unrelated-number", -50f).putFloat("gain:invalid", Float.NaN).commit()
        val settings = ReplayGainSettings(prefs)
        settings.choose(true)
        settings.remember(A, -6f)
        settings.remember(B, -14f)
        assertEquals(volumeForGain(-10f), settings.volumeFor("unknown"), 0.00001f)
        settings.remember(B, -22f)
        assertEquals(volumeForGain(-14f), settings.volumeFor("unknown"), 0.00001f)
        assertEquals(volumeForGain(-14f), settings.volumeFor(A), 0.00001f)
        assertEquals(volumeForGain(-6f), settings.volumeFor(A, TrackLoudness(-6f)), 0.00001f)
    }

    @Test fun aSeparateSettingsOwnerReloadsTheToggleAndRetainsRememberedGain() {
        val ui = ReplayGainSettings(prefs)
        val serviceSettings = ReplayGainSettings(prefs)
        serviceSettings.remember(A, -12f)
        ui.choose(true)
        serviceSettings.reload()
        assertTrue(serviceSettings.enabled)
        assertEquals(volumeForGain(-12f), serviceSettings.volumeFor(A), 0.00001f)
        ui.choose(false)
        serviceSettings.reload()
        assertFalse(serviceSettings.enabled)
        assertEquals(1f, serviceSettings.volumeFor(A), 0f)
        assertEquals(-12f, serviceSettings.gainFor(A)!!, 0f)
    }

    @Test fun aWrongTypedSwitchUsesTheOffDefaultAndCanBeReplacedByAUserToggle() {
        prefs.edit().putString(ReplayGainSettings.KEY_ENABLED, "true")
            .putFloat("gain:" + A, -12f).putString("unrelated", "kept").commit()
        val settings = ReplayGainSettings(prefs)
        assertFalse(settings.enabled)
        assertEquals(1f, settings.volumeFor(A), 0f)
        assertEquals("true", prefs.getString(ReplayGainSettings.KEY_ENABLED, null))
        assertEquals(-12f, settings.gainFor(A)!!, 0f)
        settings.choose(true)
        val restored = ReplayGainSettings(prefs)
        assertTrue(restored.enabled)
        assertEquals(volumeForGain(-12f), restored.volumeFor(A), 0.00001f)
        assertEquals("kept", prefs.getString("unrelated", null))
    }

    @Test fun reloadingAWrongTypedSwitchUsesTheDefaultWithoutDeletingOtherValues() {
        val settings = ReplayGainSettings(prefs)
        settings.choose(true)
        settings.remember(A, -6f)
        prefs.edit().putInt(ReplayGainSettings.KEY_ENABLED, 1).commit()
        settings.reload()
        assertFalse(settings.enabled)
        assertEquals(1f, settings.volumeFor(A), 0f)
        assertEquals(1, prefs.getInt(ReplayGainSettings.KEY_ENABLED, 0))
        assertEquals(-6f, settings.gainFor(A)!!, 0f)
        settings.choose(true)
        settings.reload()
        assertTrue(settings.enabled)
    }

    @Test fun wrongTypedGainUsesTheExistingMedianThenAParsedGainReplacesOnlyThatEntry() {
        prefs.edit().putBoolean(ReplayGainSettings.KEY_ENABLED, true)
            .putString("gain:" + A, "-6").putFloat("gain:" + B, -12f)
            .putString("unrelated", "kept").commit()
        val settings = ReplayGainSettings(prefs)
        assertNull(settings.gainFor(A))
        assertEquals(volumeForGain(-12f), settings.volumeFor(A), 0.00001f)
        assertEquals("-6", prefs.getString("gain:" + A, null))
        settings.remember(A, -6f)
        val restored = ReplayGainSettings(prefs)
        assertEquals(-6f, restored.gainFor(A)!!, 0f)
        assertEquals(-12f, restored.gainFor(B)!!, 0f)
        assertEquals(volumeForGain(-9f), restored.volumeFor("unknown"), 0.00001f)
        assertEquals("kept", prefs.getString("unrelated", null))
    }

    @Test fun liveIdReuseUsesTheLibraryEstimateUntilCurrentAudioSuppliesTags() {
        val original = ReplayGainSettings(prefs)
        original.remember(A, -30f)
        original.remember(B, -6f)
        original.choose(true)
        val restored = ReplayGainSettings(prefs)
        // A later untagged song at A must not inherit that old song's -30 dB attenuation.
        assertEquals(-18f, restored.playbackGainFor(A, null)!!, 0f)
        assertEquals(volumeForGain(-18f), restored.volumeFor(A), 0.00001f)
        assertEquals(volumeForGain(-9f), restored.volumeFor(A, TrackLoudness(-9f)), 0.00001f)
        assertEquals(-18f, restored.playbackGainFor("new-live-id", null)!!, 0f)
        val tagged = Tracks(listOf(audioGroup("-9 dB", true), audioGroup("-40 dB", false)))
        repeat(2) {
            // The same current Tracks can serve repeat-one without another tracks-change callback.
            val current = selectedTrackLoudness(tagged)
            assertEquals(-9f, restored.playbackGainFor(A, current)!!, 0f)
        }
        // Re-evaluating empty/unselected or untagged audio must not retain that selected value.
        for (current in listOf(Tracks.EMPTY, Tracks(listOf(audioGroup(null, true))),
                Tracks(listOf(audioGroup("-9 dB", false))))) {
            assertEquals(-18f, restored.playbackGainFor(A, selectedTrackLoudness(current))!!, 0f)
        }
        assertEquals(-30f, restored.gainFor(A)!!, 0f)
        assertEquals(-6f, restored.gainFor(B)!!, 0f)
        assertTrue(restored.enabled)
    }

    @Test fun savedCopyHintsRemainAvailableButOnlyCurrentTagsOverrideThem() {
        val saved = SavedRef.download(SavedShelf.Phone, "saved-request", "saved-key")!!.handle
        val malformed = "muon-saved:not-a-canonical-handle"
        val settings = ReplayGainSettings(prefs)
        settings.remember(saved, -24f)
        settings.remember(A, -6f)
        settings.remember(malformed, -12f)
        assertEquals(-24f, settings.playbackGainFor(saved, null)!!, 0f)
        assertEquals(-3f, settings.playbackGainFor(saved, TrackLoudness(-3f))!!, 0f)
        assertEquals(-12f, settings.playbackGainFor(malformed, null)!!, 0f)
        // A malformed prefix has an old exact hint, so distinguish it from the median below.
        settings.remember(malformed, -40f)
        assertEquals(-24f, settings.playbackGainFor(malformed, null)!!, 0f)
        assertEquals(-40f, settings.gainFor(malformed)!!, 0f)
        // Gain selection also works while off; the service still chooses unity when disabled.
        assertFalse(settings.enabled)
        assertEquals(1f, settings.volumeFor(saved), 0f)
        assertEquals(-24f, settings.playbackGainFor(saved, null)!!, 0f)
    }

    @Test fun nonFiniteSavedHintsAreAbsentAndKeepTheFiniteFallbackWithoutRewritingHistory() {
        val saved = SavedRef.download(SavedShelf.Phone, "saved-request", "saved-key")!!.handle
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertTrue(prefs.edit().clear().putString(ReplayGainSettings.KEY_TARGET, LoudnessTarget.Quiet.name)
                .putBoolean(ReplayGainSettings.KEY_ENABLED, true)
                .putFloat("gain:" + saved, bad).commit())
            val empty = ReplayGainSettings(prefs)
            assertNull(empty.playbackGainFor(saved, null))
            assertEquals(1f, empty.volumeFor(saved), 0f)
            assertFalse(loudnessPlayback(saved, true, false, empty.playbackGainFor(saved, null), true).usable)
            assertTrue(prefs.edit().putBoolean(ReplayGainSettings.KEY_ENABLED, true)
                .putFloat("gain:" + saved, bad).putFloat("gain:" + B, -12f)
                .putString("unrelated", "kept").commit())
            val settings = ReplayGainSettings(prefs)
            assertNull(settings.gainFor(saved))
            assertEquals(-12f, settings.playbackGainFor(saved, null)!!, 0f)
            assertEquals(volumeForGain(-12f), settings.volumeFor(saved), 0.00001f)
            assertEquals(volumeForGain(-3f), settings.volumeFor(saved, TrackLoudness(-3f)), 0.00001f)
            assertEquals(bad.toBits(), prefs.getFloat("gain:" + saved, 0f).toBits())
            assertEquals(-12f, settings.gainFor(B)!!, 0f)
            assertEquals("kept", prefs.getString("unrelated", null))
            settings.choose(false)
            assertEquals(1f, settings.volumeFor(saved), 0f)
        }
        val settings = ReplayGainSettings(prefs)
        settings.remember(saved, -6f)
        assertEquals(-6f, ReplayGainSettings(prefs).gainFor(saved)!!, 0f)
    }

    @Test fun loudIsTheDefaultLevelEvenWhenTheSwitchWasAlreadyOn() {
        prefs.edit().clear().putBoolean(ReplayGainSettings.KEY_ENABLED, true).putFloat("gain:" + A, -12f).commit()
        val settings = ReplayGainSettings(prefs)
        assertEquals(LoudnessTarget.Loud, settings.target)
        assertEquals(volumeForGain(-5f), settings.volumeFor(A), 0.00001f)
        assertFalse("Reading the default stores nothing", prefs.contains(ReplayGainSettings.KEY_TARGET))
    }

    @Test fun aChosenLevelIsStoredByNameAndSurvivesARestart() {
        for (target in listOf(LoudnessTarget.Normal, LoudnessTarget.Loud, LoudnessTarget.Quiet)) {
            ReplayGainSettings(prefs).chooseTarget(target)
            assertEquals(target.name, prefs.getString(ReplayGainSettings.KEY_TARGET, null))
            assertEquals(target, ReplayGainSettings(prefs).target)
        }
    }

    @Test fun anUnreadableLevelFallsBackToLoudAndCanBeReplaced() {
        prefs.edit().putString(ReplayGainSettings.KEY_TARGET, "Deafening").commit()
        assertEquals(LoudnessTarget.Loud, ReplayGainSettings(prefs).target)
        prefs.edit().putInt(ReplayGainSettings.KEY_TARGET, 1).commit()
        val settings = ReplayGainSettings(prefs)
        assertEquals(LoudnessTarget.Loud, settings.target)
        settings.reload()
        assertEquals(LoudnessTarget.Loud, settings.target)
        settings.chooseTarget(LoudnessTarget.Normal)
        assertEquals(LoudnessTarget.Normal, ReplayGainSettings(prefs).target)
    }

    @Test fun aSeparateSettingsOwnerReloadsTheLevelAndTheSwitchTogether() {
        val ui = ReplayGainSettings(prefs)
        val serviceSettings = ReplayGainSettings(prefs)
        serviceSettings.remember(A, -12f)
        ui.choose(true)
        ui.chooseTarget(LoudnessTarget.Normal)
        assertEquals(LoudnessTarget.Quiet, serviceSettings.target)
        serviceSettings.reload()
        assertTrue(serviceSettings.enabled)
        assertEquals(LoudnessTarget.Normal, serviceSettings.target)
        assertEquals(volumeForGain(-8f), serviceSettings.volumeFor(A), 0.00001f)
    }

    @Test fun storedGainsStayAsTaggedWhileTheLevelMovesSavedCopiesAndEstimates() {
        val saved = SavedRef.download(SavedShelf.Phone, "saved-request", "saved-key")!!.handle
        // Written directly, as an earlier version left them.
        prefs.edit().putFloat("gain:" + saved, -12f).putFloat("gain:" + A, -8f).putFloat("gain:" + B, 0f).commit()
        val settings = ReplayGainSettings(prefs)
        settings.choose(true)
        for ((target, savedGain, estimate) in listOf(
            Triple(LoudnessTarget.Quiet, -12f, -8f),
            Triple(LoudnessTarget.Normal, -8f, -4f),
            Triple(LoudnessTarget.Loud, -5f, -1f),
            Triple(LoudnessTarget.Quiet, -12f, -8f))) {
            settings.chooseTarget(target)
            assertEquals(savedGain, settings.playbackGainFor(saved, null)!!, 0f)
            assertEquals(volumeForGain(savedGain), settings.volumeFor(saved), 0.00001f)
            assertEquals(estimate, settings.playbackGainFor("untagged", null)!!, 0f)
            assertEquals(-12f, settings.gainFor(saved)!!, 0f)
        }
    }

    @Test fun rememberedAndEstimatedGainsNeverRaiseASong() {
        val saved = SavedRef.download(SavedShelf.Phone, "saved-request", "saved-key")!!.handle
        val settings = ReplayGainSettings(prefs)
        settings.choose(true)
        settings.remember(saved, 5f)
        for (target in LoudnessTarget.entries) {
            settings.chooseTarget(target)
            assertEquals(1f, settings.volumeFor(saved), 0f)
            assertEquals(1f, settings.volumeFor("untagged"), 0f)
        }
        assertEquals(5f, settings.gainFor(saved)!!, 0f)
    }

    @Test fun remembersAtMost200SongsInOnePreferenceAndNeverRescansAllPreferences() {
        var allReads = 0
        val counting = object : SharedPreferences by prefs {
            override fun getAll(): MutableMap<String, *> {
                allReads++
                return prefs.all
            }
        }
        val settings = ReplayGainSettings(counting)
        for (i in 1..250) {
            settings.remember("http://[fd00::1]:7814/$i?\"special,chars\"\u0000", -(i % 20).toFloat())
            settings.playbackGainFor("http://192.168.1.20:7814/untagged", null)
        }
        assertEquals(1, allReads)
        assertTrue(prefs.all.keys.none { it.startsWith("gain:") })
        val restored = ReplayGainSettings(prefs)
        assertNull(restored.gainFor("http://[fd00::1]:7814/1?\"special,chars\"\u0000"))
        assertNull(restored.gainFor("http://[fd00::1]:7814/50?\"special,chars\"\u0000"))
        assertEquals(-11f, restored.gainFor("http://[fd00::1]:7814/51?\"special,chars\"\u0000")!!, 0f)
        assertEquals(-10f, restored.gainFor("http://[fd00::1]:7814/250?\"special,chars\"\u0000")!!, 0f)
    }

    @Test fun legacyGainKeysKeepSavedHandlesFirstAndCleanUpInOneEdit() {
        val saved = (1..5).map { SavedRef.download(SavedShelf.Phone, "saved/$it", "saved/$it")!!.handle }
        val edit = prefs.edit().putString("unrelated", "kept")
        for (i in 1..250) edit.putFloat("gain:http://192.168.1.20:7814/$i", -8f)
        for ((idx, handle) in saved.withIndex()) edit.putFloat("gain:$handle", -(idx + 1).toFloat())
        assertTrue(edit.commit())

        val settings = ReplayGainSettings(prefs)
        for ((idx, handle) in saved.withIndex()) assertEquals(-(idx + 1).toFloat(), settings.gainFor(handle)!!, 0f)
        assertEquals(-8f, settings.playbackGainFor("unknown", null)!!, 0f)

        settings.remember("http://192.168.1.20:7814/new", -8f)
        assertTrue(prefs.all.keys.none { it.startsWith("gain:") })
        assertEquals("kept", prefs.getString("unrelated", null))

        val restored = ReplayGainSettings(prefs)
        for ((idx, handle) in saved.withIndex()) assertEquals(-(idx + 1).toFloat(), restored.gainFor(handle)!!, 0f)
        assertEquals(-8f, restored.playbackGainFor("unknown", null)!!, 0f)
    }

    private fun audioGroup(tag: String?, selected: Boolean): Tracks.Group {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC)
            .setMetadata(tag?.let { Metadata(VorbisComment("REPLAYGAIN_TRACK_GAIN", it)) }).build()
        return Tracks.Group(TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(selected))
    }

    private companion object {
        const val A = "http://192.168.1.20:7814/7"
        const val B = "http://192.168.1.21:7814/7"
    }
}
