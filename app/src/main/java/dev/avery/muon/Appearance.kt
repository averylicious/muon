package dev.avery.muon

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

enum class PaletteChoice { MaterialYou, Muon }

/** App theme override so Light and Dark can be compared without toggling the OS switch. */
enum class ThemeChoice { System, Light, Dark }

internal fun themeChoiceFrom(stored: String?): ThemeChoice =
    ThemeChoice.entries.firstOrNull { it.name == stored } ?: ThemeChoice.System

internal fun themeChoiceLabel(choice: ThemeChoice): String = when (choice) {
    ThemeChoice.System -> "Auto"
    ThemeChoice.Light -> "Light"
    ThemeChoice.Dark -> "Dark"
}

internal fun resolveDarkTheme(choice: ThemeChoice, systemDark: Boolean): Boolean = when (choice) {
    ThemeChoice.System -> systemDark
    ThemeChoice.Light -> false
    ThemeChoice.Dark -> true
}

internal fun paletteChoiceFrom(stored: String?): PaletteChoice =
    if (stored == PaletteChoice.Muon.name) PaletteChoice.Muon else PaletteChoice.MaterialYou

/** A modifier on the chosen palette rather than a third palette: accents stay where they came from. */
internal fun useBlackSurfaces(amoled: Boolean, darkTheme: Boolean): Boolean = amoled && darkTheme

/** Dynamic colour arrived in Android 12; Muon still supports Android 9. */
internal fun dynamicColorAvailable(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.S

/** The palette that renders, so the setting never offers a choice that does nothing. */
internal fun effectivePalette(choice: PaletteChoice, dynamicAvailable: Boolean): PaletteChoice =
    if (choice == PaletteChoice.MaterialYou && !dynamicAvailable) PaletteChoice.Muon else choice

internal fun paletteLabel(choice: PaletteChoice): String = when (choice) {
    PaletteChoice.MaterialYou -> "Material You"
    PaletteChoice.Muon -> "Muon"
}

/** Floating puts the mini player and the tabs in capsules over the list. */
enum class NavBarStyle { EdgeToEdge, Floating }

internal fun navBarStyleFrom(stored: String?): NavBarStyle =
    NavBarStyle.entries.firstOrNull { it.name == stored } ?: NavBarStyle.Floating

/** A share of the width inside [FLOAT_MARGIN]. */
internal const val FLOAT_WIDTH_MIN = 0.6f
internal const val FLOAT_WIDTH_DEFAULT = 0.9f

internal const val FLOAT_TAB_HEIGHT_MIN_DP = 44
internal const val FLOAT_TAB_HEIGHT_MAX_DP = 68
internal const val FLOAT_TAB_HEIGHT_DEFAULT_DP = 60

/** A stored width outside the range, or unreadable, must not draw a sliver. */
internal fun floatWidthFrom(stored: Float): Float = if (stored.isNaN()) FLOAT_WIDTH_DEFAULT else stored.coerceIn(FLOAT_WIDTH_MIN, 1f)

internal fun floatTabHeightFrom(stored: Int): Int = stored.coerceIn(FLOAT_TAB_HEIGHT_MIN_DP, FLOAT_TAB_HEIGHT_MAX_DP)

internal fun navBarStyleLabel(style: NavBarStyle): String = when (style) {
    NavBarStyle.EdgeToEdge -> "Docked"
    NavBarStyle.Floating -> "Floating"
}

/** Edge to edge, the content scrolls on under Frosted and Tinted; Floating, under all four. */
enum class BarSurface { Liquid, Frosted, Tinted, Solid }

internal fun barSurfaceFrom(stored: String?): BarSurface =
    BarSurface.entries.firstOrNull { it.name == stored } ?: BarSurface.Liquid

/**
 * Blur is the kill switch for phones that struggle with it; `RenderEffect` needs Android 12. The stored
 * choice is kept for when Frosted is possible again.
 */
internal fun frostedAvailable(blur: Boolean, sdkInt: Int): Boolean = blur && sdkInt >= Build.VERSION_CODES.S

/** [liquid] is whether the bars could be liquid glass here ([liquidAvailable]); where not, they are Frosted. */
internal fun effectiveBarSurface(choice: BarSurface, blur: Boolean, sdkInt: Int, liquid: Boolean = false): BarSurface {
    val possible = if (choice == BarSurface.Liquid && !(liquid && blur)) BarSurface.Frosted else choice
    return if (possible == BarSurface.Frosted && !frostedAvailable(blur, sdkInt)) BarSurface.Solid else possible
}

/** The lens needs the system's backdrop, and bends round the ends of floating bars only. */
internal fun liquidAvailable(style: NavBarStyle, backdrop: Boolean): Boolean = backdrop && style == NavBarStyle.Floating

internal fun barSurfaceCaption(choice: BarSurface): Caption? =
    if (choice == BarSurface.Liquid || choice == BarSurface.Frosted) Caption.cost("Uses more battery") else null

internal fun barSurfaceLabel(choice: BarSurface): String = when (choice) {
    BarSurface.Liquid -> "Glass"
    BarSurface.Frosted -> "Frosted"
    BarSurface.Tinted -> "Translucent"
    BarSurface.Solid -> "Solid"
}

/** What fills Now Playing behind its controls. Static is the blurred cover alone. */
enum class BackdropStyle { Static, Topographic, Shapes, Hills }

internal fun backdropStyleFrom(stored: String?): BackdropStyle =
    BackdropStyle.entries.firstOrNull { it.name == stored } ?: BackdropStyle.Hills

internal fun backdropStyleLabel(style: BackdropStyle): String = when (style) {
    BackdropStyle.Static -> "Album blur"
    BackdropStyle.Topographic -> "Map lines"
    BackdropStyle.Shapes -> "Shapes"
    BackdropStyle.Hills -> "Hills"
}

/**
 * Held here rather than in [AppearanceSettings] because draw-phase blur code reads it outside
 * composition; being snapshot state, a flip still redraws.
 */
internal object Expressive {
    /** The switch for every blur Muon draws. */
    var blur by mutableStateOf(true)
}

/**
 * Stored apart from the connection preferences on purpose: disconnecting clears those, and an
 * appearance choice should survive changing servers.
 */
@Stable
class AppearanceSettings(private val prefs: SharedPreferences) {
    var palette by mutableStateOf(paletteChoiceFrom(prefs.getString(KEY_PALETTE, null)))
        private set
    var theme by mutableStateOf(themeChoiceFrom(prefs.getString(KEY_THEME, null)))
        private set
    var amoled by mutableStateOf(prefs.getBoolean(KEY_AMOLED, false))
        private set
    var barSurface by mutableStateOf(barSurfaceFrom(prefs.getString(KEY_BAR_SURFACE, null)))
        private set
    var liquid by mutableStateOf(prefs.liquidGlass())
        private set
    var barLook by mutableStateOf(prefs.barLook())
        private set
    var navBar by mutableStateOf(navBarStyleFrom(prefs.getString(KEY_NAV_BAR, null)))
        private set
    /** Floating only: scrolling down folds the tabs to the current one, with the mini player beside it. */
    var tuckIn by mutableStateOf(prefs.getBoolean(KEY_TUCK_IN, false))
        private set
    // On by default only where one node covers both floating capsules; edge to edge, Frost is cheaper.
    // One switch carries over to edge to edge only.
    private var backdropFloating by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_FLOATING, true))
    private var backdropEdge by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_EDGE, prefs.getBoolean(KEY_BACKDROP_BARS, false)))
    /** [backdropOnThisPhone] only: Frosted bars of the current [navBar] style blurred by the system's backdrop, not [Frost]. */
    val backdropBars: Boolean get() = if (navBar == NavBarStyle.Floating) backdropFloating else backdropEdge
    var floatWidth by mutableStateOf(floatWidthFrom(prefs.getFloat(KEY_FLOAT_WIDTH, FLOAT_WIDTH_DEFAULT)))
        private set
    var floatTabHeight by mutableStateOf(floatTabHeightFrom(prefs.getInt(KEY_FLOAT_TAB_HEIGHT, FLOAT_TAB_HEIGHT_DEFAULT_DP)))
        private set
    var backdropStyle by mutableStateOf(backdropStyleFrom(prefs.getString(KEY_BACKDROP_STYLE, null)))
        private set
    /** Moving styles draw as often as the screen does, not 60 times a second. What shows is up to [smoothsBackdrop]. */
    var smootherBackdrop by mutableStateOf(prefs.getBoolean(KEY_SMOOTHER_BACKDROP, false))
        private set
    var closedLyrics by mutableStateOf(closedLyricsFrom(prefs.getString(KEY_CLOSED_LYRICS, null)))
        private set
    var lyricsLook by mutableStateOf(lyricsLookFrom(prefs.getString(KEY_LYRICS_LOOK, null)))
        private set

    init {
        Expressive.blur = prefs.getBoolean(KEY_EXPRESSIVE_BLUR, true)
    }

    fun chooseNavBar(style: NavBarStyle) {
        if (style == navBar) return
        navBar = style
        prefs.edit().putString(KEY_NAV_BAR, style.name).apply()
    }

    fun chooseTuckIn(enabled: Boolean) {
        if (enabled == tuckIn) return
        tuckIn = enabled
        prefs.edit().putBoolean(KEY_TUCK_IN, enabled).apply()
    }

    internal fun barsDraft() = BarsDraft(barSurface, navBar, floatWidth, floatTabHeight, barLook, liquid, tuckIn, backdropFloating, backdropEdge)

    internal fun keepBars(draft: BarsDraft) {
        chooseBarSurface(draft.surface)
        chooseNavBar(draft.style)
        chooseTuckIn(draft.tuckIn)
        changeBarLook(draft.look)
        changeLiquid(draft.glass)
        floatWidth = floatWidthFrom(draft.width)
        floatTabHeight = floatTabHeightFrom(draft.tabHeight)
        backdropFloating = draft.systemFloating
        backdropEdge = draft.systemEdge
        prefs.edit().putFloat(KEY_FLOAT_WIDTH, floatWidth).putInt(KEY_FLOAT_TAB_HEIGHT, floatTabHeight)
            .putBoolean(KEY_BACKDROP_FLOATING, backdropFloating).putBoolean(KEY_BACKDROP_EDGE, backdropEdge).apply()
    }

    fun chooseBackdropStyle(style: BackdropStyle) {
        if (style == backdropStyle) return
        backdropStyle = style
        prefs.edit().putString(KEY_BACKDROP_STYLE, style.name).apply()
    }

    fun chooseSmootherBackdrop(enabled: Boolean) {
        if (enabled == smootherBackdrop) return
        smootherBackdrop = enabled
        prefs.edit().putBoolean(KEY_SMOOTHER_BACKDROP, enabled).apply()
    }

    fun chooseClosedLyrics(choice: ClosedLyrics) {
        if (choice == closedLyrics) return
        closedLyrics = choice
        prefs.edit().putString(KEY_CLOSED_LYRICS, choice.name).apply()
    }

    fun chooseLyricsLook(look: LyricsLook) {
        if (look == lyricsLook) return
        lyricsLook = look
        prefs.edit().putString(KEY_LYRICS_LOOK, look.name).apply()
    }

    fun changeLiquid(glass: LiquidGlass) {
        liquid = glass.bounded()
        prefs.saveLiquidGlass(liquid)
    }

    fun changeBarLook(look: BarLook) {
        barLook = look.bounded()
        prefs.saveBarLook(barLook)
    }

    fun chooseBarSurface(choice: BarSurface) {
        if (choice == barSurface) return
        barSurface = choice
        prefs.edit().putString(KEY_BAR_SURFACE, choice.name).apply()
    }

    fun choose(choice: PaletteChoice) {
        if (choice == palette) return
        palette = choice
        prefs.edit().putString(KEY_PALETTE, choice.name).apply()
    }

    fun chooseTheme(choice: ThemeChoice) {
        if (choice == theme) return
        theme = choice
        prefs.edit().putString(KEY_THEME, choice.name).apply()
    }

    fun chooseAmoled(enabled: Boolean) {
        if (enabled == amoled) return
        amoled = enabled
        prefs.edit().putBoolean(KEY_AMOLED, enabled).apply()
    }

    fun chooseExpressiveBlur(enabled: Boolean) {
        Expressive.blur = enabled
        prefs.edit().putBoolean(KEY_EXPRESSIVE_BLUR, enabled).apply()
    }

    private companion object {
        const val KEY_PALETTE = "palette"
        const val KEY_THEME = "theme"
        const val KEY_AMOLED = "amoled"
        const val KEY_EXPRESSIVE_BLUR = "expressive_blur"
        const val KEY_BAR_SURFACE = "bar_surface"
        const val KEY_NAV_BAR = "nav_bar"
        const val KEY_TUCK_IN = "tuck_in"
        const val KEY_BACKDROP_BARS = "backdrop_bars"
        const val KEY_BACKDROP_FLOATING = "backdrop_bars_floating"
        const val KEY_BACKDROP_EDGE = "backdrop_bars_edge"
        const val KEY_FLOAT_WIDTH = "float_width"
        const val KEY_FLOAT_TAB_HEIGHT = "float_tab_height"
        const val KEY_BACKDROP_STYLE = "backdrop_style"
        const val KEY_SMOOTHER_BACKDROP = "backdrop_smoother"
        // Named for the lab these choices were first made in; another name would forget what a phone has stored.
        const val KEY_CLOSED_LYRICS = "lab_closed_lyrics"
        const val KEY_LYRICS_LOOK = "lab_open_look"
    }
}

@Composable
fun rememberAppearanceSettings(): AppearanceSettings {
    val context = LocalContext.current
    return remember(context) {
        AppearanceSettings(context.getSharedPreferences("appearance", Context.MODE_PRIVATE))
    }
}
