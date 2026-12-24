package dev.avery.muon

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppearanceSettingsTest {
    private lateinit var prefs: SharedPreferences

    @Before fun setUp() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("appearance-settings-fixture", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    // Expressive is process-wide, and other tests run in this same process.
    @After fun restoreBlur() {
        Expressive.blur = true
    }

    @Test fun aFreshInstallShowsClearGlassInFloatingBars() {
        val settings = AppearanceSettings(prefs)
        assertEquals(BarSurface.Liquid, settings.barSurface)
        assertEquals(LiquidGlass.Clear, settings.liquid)
        assertEquals(NavBarStyle.Floating, settings.navBar)
        assertEquals(BarSurface.Liquid, effectiveBarSurface(settings.barSurface, Expressive.blur, 37, liquidAvailable(settings.navBar, backdrop = true)))
        assertEquals(BarSurface.Frosted, effectiveBarSurface(settings.barSurface, Expressive.blur, 34, liquidAvailable(settings.navBar, backdrop = false)))
    }

    @Test fun blurIsTheMasterSwitchForFrostedBars() {
        prefs.edit().putBoolean("expressive_blur", false).commit()
        val settings = AppearanceSettings(prefs)
        assertEquals(BarSurface.Solid, effectiveBarSurface(settings.barSurface, Expressive.blur, 34))
        settings.chooseExpressiveBlur(true)
        assertEquals(BarSurface.Frosted, effectiveBarSurface(settings.barSurface, Expressive.blur, 34))
    }

    @Test fun aChosenSurfaceSurvivesARestart() {
        AppearanceSettings(prefs).chooseBarSurface(BarSurface.Tinted)
        assertEquals(BarSurface.Tinted, AppearanceSettings(prefs).barSurface)
    }

    @Test fun aChosenNavigationBarSurvivesARestart() {
        assertEquals(NavBarStyle.Floating, AppearanceSettings(prefs).navBar)
        AppearanceSettings(prefs).chooseNavBar(NavBarStyle.EdgeToEdge)
        assertEquals(NavBarStyle.EdgeToEdge, AppearanceSettings(prefs).navBar)
    }

    @Test fun tuckInIsOffUntilChosenAndSurvivesARestart() {
        assertEquals(false, AppearanceSettings(prefs).tuckIn)
        AppearanceSettings(prefs).chooseTuckIn(true)
        assertEquals(true, AppearanceSettings(prefs).tuckIn)
    }

    @Test fun barsBeingTriedOutAreStoredOnlyWhenKept() {
        val settings = AppearanceSettings(prefs)
        assertEquals(FLOAT_WIDTH_DEFAULT, settings.floatWidth, 0f)
        assertEquals(FLOAT_TAB_HEIGHT_DEFAULT_DP, settings.floatTabHeight)
        val draft = settings.barsDraft().copy(surface = BarSurface.Tinted, style = NavBarStyle.EdgeToEdge, width = 0.75f, tabHeight = 44, look = BarLook(joined = true),
            glass = LiquidGlass.Soft, tuckIn = true, systemFloating = false, systemEdge = true)
        assertEquals(settings.barsDraft(), AppearanceSettings(prefs).barsDraft())
        settings.keepBars(draft)
        assertEquals(draft, settings.barsDraft())
        assertEquals(draft, AppearanceSettings(prefs).barsDraft())
    }

    @Test fun theBarsLookIsKept() {
        val settings = AppearanceSettings(prefs)
        assertEquals(BarLook(), settings.barLook)
        val look = BarLook(round = 0.5f, edgeDp = 20, gapDp = 4, labels = TabLabels.None, joined = true, slide = false, bounce = 0f)
        settings.changeBarLook(look)
        assertEquals(look, AppearanceSettings(prefs).barLook)
    }

    @Test fun theBackdropIsOnForFloatingBarsAndOffEdgeToEdgeByDefault() {
        val settings = AppearanceSettings(prefs)
        assertEquals(true, settings.backdropBars)
        settings.chooseNavBar(NavBarStyle.EdgeToEdge)
        assertEquals(false, settings.backdropBars)
    }

    @Test fun turningTheFloatingBackdropOffSurvivesSwitchingStyles() {
        val settings = AppearanceSettings(prefs)
        settings.run { keepBars(barsDraft().withSystem(false)) }
        settings.chooseNavBar(NavBarStyle.EdgeToEdge)
        assertEquals(false, settings.backdropBars)
        settings.chooseNavBar(NavBarStyle.Floating)
        assertEquals(false, settings.backdropBars)
        assertEquals(false, AppearanceSettings(prefs).backdropBars)
    }

    @Test fun theEdgeToEdgeBackdropLeavesTheFloatingOneAlone() {
        val settings = AppearanceSettings(prefs)
        settings.chooseNavBar(NavBarStyle.EdgeToEdge)
        settings.run { keepBars(barsDraft().withSystem(true)) }
        assertEquals(true, AppearanceSettings(prefs).backdropBars)
        settings.run { keepBars(barsDraft().withSystem(false)) }
        settings.chooseNavBar(NavBarStyle.Floating)
        assertEquals(true, settings.backdropBars)
        assertEquals(true, AppearanceSettings(prefs).backdropBars)
    }

    @Test fun theOldSingleSwitchCarriesOverToEdgeToEdgeOnly() {
        prefs.edit().putBoolean("backdrop_bars", true).putString("nav_bar", NavBarStyle.EdgeToEdge.name).commit()
        assertEquals(true, AppearanceSettings(prefs).backdropBars)
        prefs.edit().putBoolean("backdrop_bars", false).putString("nav_bar", NavBarStyle.Floating.name).commit()
        val settings = AppearanceSettings(prefs)
        assertEquals(true, settings.backdropBars)
        settings.chooseNavBar(NavBarStyle.EdgeToEdge)
        assertEquals(false, settings.backdropBars)
    }

    @Test fun aStoredEdgeToEdgeChoiceOutlivesTheOldSwitch() {
        prefs.edit().putBoolean("backdrop_bars", true).putString("nav_bar", NavBarStyle.EdgeToEdge.name).commit()
        AppearanceSettings(prefs).run { keepBars(barsDraft().withSystem(false)) }
        assertEquals(false, AppearanceSettings(prefs).backdropBars)
    }

    @Test fun aFreshInstallOpensOnTheUsersTunedBackdrop() {
        val settings = AppearanceSettings(prefs)
        assertEquals(BackdropStyle.Hills, settings.backdropStyle)
        assertEquals(HillLook(HillSpot.Corner, ripple = true), settings.hillLook)
        assertEquals(BackdropShape.Outline, settings.backdropShape)
        assertEquals(BackdropGround.VibrantCover, settings.backdropGround)
        assertEquals(0.30f, settings.backdropOpacity, 0f)
        assertEquals(3f, settings.backdropTaperSec, 0f)
        assertEquals(0.15f, settings.backdropPlayRiseSec, 0f)
        assertEquals(true, settings.backdropBeatReactive)
        assertEquals(true, settings.backdropBeatPulse)
        assertEquals(true, settings.backdropBeatSpeed)
        assertEquals(false, settings.smootherBackdrop)
        assertEquals(true, settings.backdropTellDrums)
        assertEquals(BackdropPauseFade.Dim, settings.backdropPauseFade)
        assertEquals(true, settings.backdropPauseBlur)
        assertEquals(6f, settings.backdropPauseBlurDp, 0f)
        assertEquals(true, settings.vibrantMiniPlayer)
        assertEquals(false, settings.backdropGlassControls)
        assertEquals(false, settings.backdropFocusZone)
        assertEquals(false, settings.backdropSoftInk)
        assertEquals(true, settings.backdropLowerBlur)
        assertEquals(ThemeChoice.System, settings.theme)
    }

    @Test fun backdropChoicesSurviveARestart() {
        val settings = AppearanceSettings(prefs)
        settings.chooseBackdropStyle(BackdropStyle.Topographic)
        settings.chooseBackdropShape(BackdropShape.Tide)
        settings.changeHillLook(HillLook(HillSpot.Two, ripple = false, light = 0.5f, kick = 9f, marks = false, snaps = false))
        settings.chooseBackdropGround(BackdropGround.CleanTonal)
        settings.previewBackdropOpacity(0.2f)
        settings.previewBackdropTaper(5.5f)
        settings.previewBackdropPlayRise(0.8f)
        settings.previewBackdropPauseBlurDp(5f)
        settings.saveBackdropTuning()
        settings.chooseBackdropBeatReactive(false)
        settings.chooseBackdropBeatPulse(false)
        settings.chooseBackdropBeatSpeed(false)
        settings.chooseSmootherBackdrop(true)
        settings.chooseBackdropTellDrums(false)
        settings.chooseBackdropPauseFade(BackdropPauseFade.Hide)
        settings.chooseBackdropPauseBlur(false)
        settings.chooseVibrantMiniPlayer(false)
        settings.chooseBackdropGlassControls(true)
        settings.chooseBackdropFocusZone(true)
        settings.chooseBackdropSoftInk(true)
        settings.chooseBackdropLowerBlur(false)
        settings.chooseTheme(ThemeChoice.Dark)
        val restarted = AppearanceSettings(prefs)
        assertEquals(BackdropStyle.Topographic, restarted.backdropStyle)
        assertEquals(BackdropShape.Tide, restarted.backdropShape)
        assertEquals(HillLook(HillSpot.Two, ripple = false, light = 0.5f, kick = 2f, marks = false, snaps = false), restarted.hillLook)
        assertEquals(BackdropGround.CleanTonal, restarted.backdropGround)
        assertEquals(0.2f, restarted.backdropOpacity, 0f)
        assertEquals(5.5f, restarted.backdropTaperSec, 0f)
        assertEquals(0.8f, restarted.backdropPlayRiseSec, 0f)
        assertEquals(false, restarted.backdropBeatReactive)
        assertEquals(false, restarted.backdropBeatPulse)
        assertEquals(false, restarted.backdropBeatSpeed)
        assertEquals(true, restarted.smootherBackdrop)
        assertEquals(false, restarted.backdropTellDrums)
        assertEquals(BackdropPauseFade.Hide, restarted.backdropPauseFade)
        assertEquals(false, restarted.backdropPauseBlur)
        assertEquals(5f, restarted.backdropPauseBlurDp, 0f)
        assertEquals(false, restarted.vibrantMiniPlayer)
        assertEquals(true, restarted.backdropGlassControls)
        assertEquals(true, restarted.backdropFocusZone)
        assertEquals(true, restarted.backdropSoftInk)
        assertEquals(false, restarted.backdropLowerBlur)
        assertEquals(ThemeChoice.Dark, restarted.theme)
        assertEquals("hide", prefs.getString("backdrop_pause_fade", null))
    }

    @Test fun aDraggedSliderIsClampedAndStoredOnlyWhenLetGo() {
        val settings = AppearanceSettings(prefs)
        settings.previewBackdropOpacity(0.9f)
        settings.previewBackdropTaper(0.1f)
        assertEquals(BACKDROP_OPACITY_MAX, settings.backdropOpacity, 0f)
        assertEquals(BACKDROP_TAPER_MIN_SEC, settings.backdropTaperSec, 0f)
        assertEquals(BACKDROP_OPACITY_DEFAULT, AppearanceSettings(prefs).backdropOpacity, 0f)
        settings.saveBackdropTuning()
        assertEquals(BACKDROP_OPACITY_MAX, AppearanceSettings(prefs).backdropOpacity, 0f)
    }

    @Test fun outOfRangeStoredTuningIsClampedOnLoad() {
        prefs.edit().putFloat("backdrop_opacity", 5f).putFloat("backdrop_taper", -3f).commit()
        val settings = AppearanceSettings(prefs)
        assertEquals(BACKDROP_OPACITY_MAX, settings.backdropOpacity, 0f)
        assertEquals(BACKDROP_TAPER_MIN_SEC, settings.backdropTaperSec, 0f)
    }

    @Test fun resetPutsTheBackdropBackButLeavesTheRest() {
        val settings = AppearanceSettings(prefs)
        settings.chooseNavBar(NavBarStyle.Floating)
        settings.chooseBackdropStyle(BackdropStyle.Static)
        settings.chooseVibrantMiniPlayer(false)
        settings.chooseBackdropBeatReactive(false)
        settings.chooseBackdropBeatPulse(false)
        settings.chooseBackdropBeatSpeed(false)
        settings.chooseSmootherBackdrop(true)
        settings.chooseBackdropTellDrums(false)
        settings.chooseBackdropPauseFade(BackdropPauseFade.Keep)
        settings.chooseBackdropPauseBlur(false)
        settings.chooseBackdropGlassControls(true)
        settings.chooseBackdropFocusZone(true)
        settings.chooseBackdropSoftInk(true)
        settings.chooseBackdropLowerBlur(false)
        settings.chooseBackdropShape(BackdropShape.Big)
        settings.changeHillLook(HillLook(HillSpot.None))
        settings.chooseTheme(ThemeChoice.Light)
        settings.previewBackdropPlayRise(1.8f)
        settings.previewBackdropPauseBlurDp(7f)
        settings.saveBackdropTuning()
        settings.resetBackdrop()
        assertEquals(true, settings.backdropBeatReactive)
        assertEquals(true, settings.backdropBeatPulse)
        assertEquals(true, settings.backdropBeatSpeed)
        assertEquals(false, settings.smootherBackdrop)
        assertEquals(true, settings.backdropTellDrums)
        assertEquals(BackdropPauseFade.Dim, settings.backdropPauseFade)
        assertEquals(true, settings.backdropPauseBlur)
        assertEquals(false, settings.backdropGlassControls)
        assertEquals(false, settings.backdropFocusZone)
        assertEquals(false, settings.backdropSoftInk)
        assertEquals(true, settings.backdropLowerBlur)
        assertEquals(BackdropShape.Outline, settings.backdropShape)
        assertEquals(HillLook(), settings.hillLook)
        assertEquals(ThemeChoice.Light, settings.theme)
        assertEquals(BACKDROP_PLAY_RISE_DEFAULT_SEC, settings.backdropPlayRiseSec, 0f)
        assertEquals(BACKDROP_PAUSE_BLUR_DEFAULT_DP, settings.backdropPauseBlurDp, 0f)
        val restarted = AppearanceSettings(prefs)
        assertEquals(BackdropStyle.Hills, restarted.backdropStyle)
        assertEquals(BackdropShape.Outline, restarted.backdropShape)
        assertEquals(true, restarted.backdropBeatReactive)
        assertEquals(true, restarted.backdropBeatPulse)
        assertEquals(true, restarted.backdropBeatSpeed)
        assertEquals(false, restarted.smootherBackdrop)
        assertEquals(true, restarted.backdropTellDrums)
        assertEquals(BackdropPauseFade.Dim, restarted.backdropPauseFade)
        assertEquals(true, restarted.backdropPauseBlur)
        assertEquals(BACKDROP_PLAY_RISE_DEFAULT_SEC, restarted.backdropPlayRiseSec, 0f)
        assertEquals(BACKDROP_PAUSE_BLUR_DEFAULT_DP, restarted.backdropPauseBlurDp, 0f)
        assertEquals(true, restarted.vibrantMiniPlayer)
        assertEquals(false, restarted.backdropGlassControls)
        assertEquals(false, restarted.backdropFocusZone)
        assertEquals(false, restarted.backdropSoftInk)
        assertEquals(true, restarted.backdropLowerBlur)
        assertEquals(ThemeChoice.Light, restarted.theme)
        assertEquals(NavBarStyle.Floating, restarted.navBar)
    }

    @Test fun themeOverrideResolvesLightDarkAndSystem() {
        assertEquals(true, resolveDarkTheme(ThemeChoice.System, systemDark = true))
        assertEquals(false, resolveDarkTheme(ThemeChoice.System, systemDark = false))
        assertEquals(false, resolveDarkTheme(ThemeChoice.Light, systemDark = true))
        assertEquals(true, resolveDarkTheme(ThemeChoice.Dark, systemDark = false))
    }

    @Test fun beatReactionTogglesAndPersists() {
        val settings = AppearanceSettings(prefs)
        settings.chooseBackdropBeatReactive(false)
        assertEquals(false, settings.backdropBeatReactive)
        assertEquals(false, AppearanceSettings(prefs).backdropBeatReactive)
        settings.chooseBackdropBeatReactive(true)
        assertEquals(true, AppearanceSettings(prefs).backdropBeatReactive)
    }

    @Test fun liquidGlassIsKeptWithinItsBounds() {
        val settings = AppearanceSettings(prefs)
        assertEquals(LiquidGlass.Clear, settings.liquid)
        settings.changeLiquid(LiquidGlass.Deep)
        assertEquals(LiquidGlass.Deep, AppearanceSettings(prefs).liquid)
        settings.changeLiquid(LiquidGlass(500f, -4f, Float.NaN, 2f))
        assertEquals(LiquidGlass(LIQUID_BEND_DP.endInclusive, 0f, LiquidGlass.Clear.tint, 1f), AppearanceSettings(prefs).liquid)
    }
}
