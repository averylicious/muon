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

    @Test fun aFreshInstallShowsSoftGlassInFloatingBars() {
        val settings = AppearanceSettings(prefs)
        assertEquals(BarSurface.Liquid, settings.barSurface)
        assertEquals(LiquidGlass.Soft, settings.liquid)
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
        val look = BarLook(round = 0.5f, edgeDp = 20, gapDp = 4, labels = TabLabels.None, joined = true, bounce = 0f)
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

    @Test fun howNowPlayingLooksSurvivesARestart() {
        val settings = AppearanceSettings(prefs)
        assertEquals(BackdropStyle.Hills, settings.backdropStyle)
        assertEquals(false, settings.smootherBackdrop)
        assertEquals(ClosedLyrics.Tap, settings.closedLyrics)
        assertEquals(LyricsLook.Wheel, settings.lyricsLook)
        settings.chooseBackdropStyle(BackdropStyle.Topographic)
        settings.chooseSmootherBackdrop(true)
        settings.chooseClosedLyrics(ClosedLyrics.Cover)
        settings.chooseLyricsLook(LyricsLook.Stage)
        val restarted = AppearanceSettings(prefs)
        assertEquals(BackdropStyle.Topographic, restarted.backdropStyle)
        assertEquals(true, restarted.smootherBackdrop)
        assertEquals(ClosedLyrics.Cover, restarted.closedLyrics)
        assertEquals(LyricsLook.Stage, restarted.lyricsLook)
    }

    @Test fun aPhoneThatHadTheLabKeepsWhatSettingsStillOffers() {
        prefs.edit().putString("lab_closed_lyrics", "Tray").putString("lab_open_look", "Stage").putFloat("lab_open_text", 44f).commit()
        assertEquals(ClosedLyrics.Tray, AppearanceSettings(prefs).closedLyrics)
        assertEquals(LyricsLook.Stage, AppearanceSettings(prefs).lyricsLook)
        for (gone in listOf("Sing", "Blur", "Spotlight")) {
            prefs.edit().putString("lab_open_look", gone).commit()
            assertEquals(gone, LyricsLook.Wheel, AppearanceSettings(prefs).lyricsLook)
        }
    }

    @Test fun themeOverrideResolvesLightDarkAndSystem() {
        assertEquals(true, resolveDarkTheme(ThemeChoice.System, systemDark = true))
        assertEquals(false, resolveDarkTheme(ThemeChoice.System, systemDark = false))
        assertEquals(false, resolveDarkTheme(ThemeChoice.Light, systemDark = true))
        assertEquals(true, resolveDarkTheme(ThemeChoice.Dark, systemDark = false))
    }

    @Test fun liquidGlassIsKeptWithinItsBounds() {
        val settings = AppearanceSettings(prefs)
        assertEquals(LiquidGlass.Soft, settings.liquid)
        settings.changeLiquid(LiquidGlass.Deep)
        assertEquals(LiquidGlass.Deep, AppearanceSettings(prefs).liquid)
        settings.changeLiquid(LiquidGlass(500f, -4f, Float.NaN, 2f))
        assertEquals(LiquidGlass(LIQUID_BEND_DP.endInclusive, 0f, LiquidGlass.Soft.tint, 1f), AppearanceSettings(prefs).liquid)
    }
}
