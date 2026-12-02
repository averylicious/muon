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

internal fun paletteDescription(choice: PaletteChoice): String = when (choice) {
    PaletteChoice.MaterialYou -> "Matches your wallpaper"
    PaletteChoice.Muon -> "Muon green palette"
}

/** Floating puts the mini player and the tabs in capsules over the list. */
enum class NavBarStyle { EdgeToEdge, Floating }

internal fun navBarStyleFrom(stored: String?): NavBarStyle =
    NavBarStyle.entries.firstOrNull { it.name == stored } ?: NavBarStyle.EdgeToEdge

/** A share of the width inside [FLOAT_MARGIN]. */
internal const val FLOAT_WIDTH_MIN = 0.6f
internal const val FLOAT_WIDTH_STEP = 0.05f

/** In dp. */
internal const val FLOAT_TAB_HEIGHT_MIN = 44
internal const val FLOAT_TAB_HEIGHT_MAX = 60
internal const val FLOAT_TAB_HEIGHT_STEP = 4
internal const val FLOAT_TAB_HEIGHT_DEFAULT = 52

/** A stored width outside the range, or unreadable, must not draw a sliver. */
internal fun floatWidthFrom(stored: Float): Float = if (stored.isNaN()) 1f else stored.coerceIn(FLOAT_WIDTH_MIN, 1f)

internal fun floatTabHeightFrom(stored: Int): Int = stored.coerceIn(FLOAT_TAB_HEIGHT_MIN, FLOAT_TAB_HEIGHT_MAX)

internal fun navBarStyleLabel(style: NavBarStyle): String = when (style) {
    NavBarStyle.EdgeToEdge -> "Edge to edge"
    NavBarStyle.Floating -> "Floating"
}

/**
 * #825 test switch for Search on 37.2: today's gradient band plus a blurred pill, Candidate A's faded uniform
 * band, or a plain uniform band; both new ones leave the pill tinted only.
 */
internal enum class SearchGlass { Today, CandidateA, Uniform }

internal fun searchGlassFrom(stored: String?): SearchGlass =
    SearchGlass.entries.firstOrNull { it.name == stored } ?: SearchGlass.Today

internal fun searchGlassLabel(choice: SearchGlass): String = when (choice) {
    SearchGlass.Today -> "Today"
    SearchGlass.CandidateA -> "Candidate A"
    SearchGlass.Uniform -> "Uniform"
}

/** Edge to edge, the content scrolls on under Frosted and Tinted; Floating, under all three. */
enum class BarSurface { Frosted, Tinted, Solid }

internal fun barSurfaceFrom(stored: String?): BarSurface =
    BarSurface.entries.firstOrNull { it.name == stored } ?: BarSurface.Frosted

/**
 * Blur is the kill switch for phones that struggle with it; `RenderEffect` needs Android 12. The stored
 * choice is kept for when Frosted is possible again.
 */
internal fun frostedAvailable(blur: Boolean, sdkInt: Int): Boolean = blur && sdkInt >= Build.VERSION_CODES.S

internal fun effectiveBarSurface(choice: BarSurface, blur: Boolean, sdkInt: Int): BarSurface =
    if (choice == BarSurface.Frosted && !frostedAvailable(blur, sdkInt)) BarSurface.Solid else choice

internal fun barSurfaceLabel(choice: BarSurface): String = when (choice) {
    BarSurface.Frosted -> "Frosted"
    BarSurface.Tinted -> "Tinted"
    BarSurface.Solid -> "Solid"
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
    var amoled by mutableStateOf(prefs.getBoolean(KEY_AMOLED, false))
        private set
    var barSurface by mutableStateOf(barSurfaceFrom(prefs.getString(KEY_BAR_SURFACE, null)))
        private set
    var navBar by mutableStateOf(navBarStyleFrom(prefs.getString(KEY_NAV_BAR, null)))
        private set
    /** Floating only: scrolling down folds the tabs to the current one, with the mini player beside it. */
    var tuckIn by mutableStateOf(prefs.getBoolean(KEY_TUCK_IN, false))
        private set
    // On by default only where one node covers both floating capsules; edge to edge, Frost is cheaper.
    // Before the split there was one switch, which now carries over to edge to edge only.
    private var backdropFloating by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_FLOATING, true))
    private var backdropEdge by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_EDGE, prefs.getBoolean(KEY_BACKDROP_BARS, false)))
    /** [backdropOnThisPhone] only: Frosted bars of the current [navBar] style blurred by the system's backdrop, not [Frost]. */
    val backdropBars: Boolean get() = if (navBar == NavBarStyle.Floating) backdropFloating else backdropEdge
    /** #825 test switch: how Search's glass is built on 37.2. */
    internal var searchGlass by mutableStateOf(searchGlassFrom(prefs.getString(KEY_SEARCH_GLASS, null)))
        private set
    var floatWidth by mutableStateOf(floatWidthFrom(prefs.getFloat(KEY_FLOAT_WIDTH, 1f)))
        private set
    var floatTabHeight by mutableStateOf(floatTabHeightFrom(prefs.getInt(KEY_FLOAT_TAB_HEIGHT, FLOAT_TAB_HEIGHT_DEFAULT)))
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

    /** Shown at once, for a slider being dragged; [saveFloatSize] stores it when the finger lifts. */
    fun previewFloatWidth(share: Float) { floatWidth = floatWidthFrom(share) }

    fun previewFloatTabHeight(dp: Int) { floatTabHeight = floatTabHeightFrom(dp) }

    fun saveFloatSize() {
        prefs.edit().putFloat(KEY_FLOAT_WIDTH, floatWidth).putInt(KEY_FLOAT_TAB_HEIGHT, floatTabHeight).apply()
    }

    /** For the current [navBar] style only. */
    fun chooseBackdropBars(enabled: Boolean) {
        if (enabled == backdropBars) return
        if (navBar == NavBarStyle.Floating) {
            backdropFloating = enabled
            prefs.edit().putBoolean(KEY_BACKDROP_FLOATING, enabled).apply()
        } else {
            backdropEdge = enabled
            prefs.edit().putBoolean(KEY_BACKDROP_EDGE, enabled).apply()
        }
    }

    internal fun chooseSearchGlass(choice: SearchGlass) {
        if (choice == searchGlass) return
        searchGlass = choice
        prefs.edit().putString(KEY_SEARCH_GLASS, choice.name).apply()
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
        const val KEY_AMOLED = "amoled"
        const val KEY_EXPRESSIVE_BLUR = "expressive_blur"
        const val KEY_BAR_SURFACE = "bar_surface"
        const val KEY_NAV_BAR = "nav_bar"
        const val KEY_TUCK_IN = "tuck_in"
        const val KEY_BACKDROP_BARS = "backdrop_bars"
        const val KEY_BACKDROP_FLOATING = "backdrop_bars_floating"
        const val KEY_BACKDROP_EDGE = "backdrop_bars_edge"
        const val KEY_SEARCH_GLASS = "search_glass"
        const val KEY_FLOAT_WIDTH = "float_width"
        const val KEY_FLOAT_TAB_HEIGHT = "float_tab_height"
    }
}

@Composable
fun rememberAppearanceSettings(): AppearanceSettings {
    val context = LocalContext.current
    return remember(context) {
        AppearanceSettings(context.getSharedPreferences("appearance", Context.MODE_PRIVATE))
    }
}
