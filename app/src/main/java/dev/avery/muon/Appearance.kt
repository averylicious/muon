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

internal fun paletteDescription(choice: PaletteChoice): String = when (choice) {
    PaletteChoice.MaterialYou -> "Matches your wallpaper"
    PaletteChoice.Muon -> "Muon green palette"
}

/** Floating puts the mini player and the tabs in capsules over the list. */
enum class NavBarStyle { EdgeToEdge, Floating }

internal fun navBarStyleFrom(stored: String?): NavBarStyle =
    NavBarStyle.entries.firstOrNull { it.name == stored } ?: NavBarStyle.Floating

/** A share of the width inside [FLOAT_MARGIN]. */
internal const val FLOAT_WIDTH_MIN = 0.6f
internal const val FLOAT_WIDTH_STEP = 0.05f
internal const val FLOAT_WIDTH_DEFAULT = 0.9f

internal const val FLOAT_TAB_HEIGHT_MIN_DP = 44
internal const val FLOAT_TAB_HEIGHT_MAX_DP = 68
internal const val FLOAT_TAB_HEIGHT_STEP_DP = 4
internal const val FLOAT_TAB_HEIGHT_DEFAULT_DP = 60

/** A stored width outside the range, or unreadable, must not draw a sliver. */
internal fun floatWidthFrom(stored: Float): Float = if (stored.isNaN()) FLOAT_WIDTH_DEFAULT else stored.coerceIn(FLOAT_WIDTH_MIN, 1f)

internal fun floatTabHeightFrom(stored: Int): Int = stored.coerceIn(FLOAT_TAB_HEIGHT_MIN_DP, FLOAT_TAB_HEIGHT_MAX_DP)

internal fun navBarStyleLabel(style: NavBarStyle): String = when (style) {
    NavBarStyle.EdgeToEdge -> "Edge to edge"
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

internal fun barSurfaceNote(choice: BarSurface): String = when (choice) {
    BarSurface.Liquid -> "Bends what's behind, uses more battery"
    BarSurface.Frosted -> "Blurs what's behind, uses more battery"
    BarSurface.Tinted -> "Lets a little show through"
    BarSurface.Solid -> "Lets nothing show through"
}

internal fun barSurfaceLabel(choice: BarSurface): String = when (choice) {
    BarSurface.Liquid -> "Liquid"
    BarSurface.Frosted -> "Frosted"
    BarSurface.Tinted -> "Tinted"
    BarSurface.Solid -> "Solid"
}

/** What fills Now Playing behind its controls. Static is the blurred cover alone. */
enum class BackdropStyle { Static, Topographic, Shapes, Hills }

internal fun backdropStyleFrom(stored: String?): BackdropStyle =
    BackdropStyle.entries.firstOrNull { it.name == stored } ?: BackdropStyle.Hills

internal fun backdropStyleNote(style: BackdropStyle): String = when (style) {
    BackdropStyle.Static -> "The cover, softly blurred"
    BackdropStyle.Topographic -> "Contour lines that drift"
    BackdropStyle.Shapes -> "Shapes that float and bump"
    BackdropStyle.Hills -> "Ripples out with the beat"
}

internal fun backdropStyleLabel(style: BackdropStyle): String = when (style) {
    BackdropStyle.Static -> "Album blur"
    BackdropStyle.Topographic -> "Topo"
    BackdropStyle.Shapes -> "Shapes"
    BackdropStyle.Hills -> "Hills"
}

/**
 * Under [BackdropStyle.Shapes]: four that drift and bump, solid or as outlines, or one giant shape in the
 * top corner. Tide adds two slow swells behind the lower controls.
 */
enum class BackdropShape { Filled, Outline, Big, Tide }

internal fun backdropShapeFrom(stored: String?): BackdropShape =
    BackdropShape.entries.firstOrNull { it.name == stored } ?: BackdropShape.Outline

internal fun backdropShapeLabel(shape: BackdropShape): String = when (shape) {
    BackdropShape.Filled -> "Filled"
    BackdropShape.Outline -> "Outline"
    BackdropShape.Big -> "Big"
    BackdropShape.Tide -> "Tide"
}

/** Not under Static. */
enum class BackdropGround { Auto, CleanTonal, VibrantCover }

internal fun backdropGroundFrom(stored: String?): BackdropGround =
    BackdropGround.entries.firstOrNull { it.name == stored } ?: BackdropGround.VibrantCover

internal fun backdropGroundLabel(ground: BackdropGround): String = when (ground) {
    BackdropGround.Auto -> "Auto"
    BackdropGround.CleanTonal -> "Tonal"
    BackdropGround.VibrantCover -> "Vibrant"
}

/** How the moving lines and shapes show once paused, reached over the pause taper. */
enum class BackdropPauseFade(val stored: String) { Keep("keep"), Dim("dim"), Hide("hide") }

internal fun backdropPauseFadeFrom(stored: String?): BackdropPauseFade =
    BackdropPauseFade.entries.firstOrNull { it.stored == stored } ?: BackdropPauseFade.Dim

internal fun backdropPauseFadeLabel(fade: BackdropPauseFade): String = when (fade) {
    BackdropPauseFade.Keep -> "Keep"
    BackdropPauseFade.Dim -> "Dim"
    BackdropPauseFade.Hide -> "Hide"
}

internal const val BACKDROP_OPACITY_MIN = 0.02f
internal const val BACKDROP_OPACITY_MAX = 0.30f
internal const val BACKDROP_OPACITY_DEFAULT = 0.30f
internal const val BACKDROP_TAPER_MIN_SEC = 1f
internal const val BACKDROP_TAPER_MAX_SEC = 8f
internal const val BACKDROP_TAPER_DEFAULT_SEC = 3f
internal const val BACKDROP_PLAY_RISE_MIN_SEC = 0.15f
internal const val BACKDROP_PLAY_RISE_MAX_SEC = 2.0f
internal const val BACKDROP_PLAY_RISE_DEFAULT_SEC = 0.15f
internal const val BACKDROP_PAUSE_BLUR_MIN_DP = 1f
internal const val BACKDROP_PAUSE_BLUR_MAX_DP = 8f
internal const val BACKDROP_PAUSE_BLUR_DEFAULT_DP = 6f

internal fun backdropOpacityFrom(stored: Float): Float =
    if (stored.isNaN()) BACKDROP_OPACITY_DEFAULT else stored.coerceIn(BACKDROP_OPACITY_MIN, BACKDROP_OPACITY_MAX)

internal fun backdropTaperFrom(stored: Float): Float =
    if (stored.isNaN()) BACKDROP_TAPER_DEFAULT_SEC else stored.coerceIn(BACKDROP_TAPER_MIN_SEC, BACKDROP_TAPER_MAX_SEC)

internal fun backdropPlayRiseFrom(stored: Float): Float =
    if (stored.isNaN()) BACKDROP_PLAY_RISE_DEFAULT_SEC else stored.coerceIn(BACKDROP_PLAY_RISE_MIN_SEC, BACKDROP_PLAY_RISE_MAX_SEC)

internal fun backdropPauseBlurDpFrom(stored: Float): Float =
    if (stored.isNaN()) BACKDROP_PAUSE_BLUR_DEFAULT_DP else stored.coerceIn(BACKDROP_PAUSE_BLUR_MIN_DP, BACKDROP_PAUSE_BLUR_MAX_DP)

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
    var songLook by mutableStateOf(SongLook.entries.firstOrNull { it.name == prefs.getString(KEY_SONG_LOOK, null) } ?: SongLook.Today)
        private set
    var backdropStyle by mutableStateOf(backdropStyleFrom(prefs.getString(KEY_BACKDROP_STYLE, null)))
        private set
    var backdropGround by mutableStateOf(backdropGroundFrom(prefs.getString(KEY_BACKDROP_GROUND, null)))
        private set
    var backdropOpacity by mutableStateOf(backdropOpacityFrom(prefs.getFloat(KEY_BACKDROP_OPACITY, BACKDROP_OPACITY_DEFAULT)))
        private set
    /** Seconds the backdrop takes to come to rest after a pause. */
    var backdropTaperSec by mutableStateOf(backdropTaperFrom(prefs.getFloat(KEY_BACKDROP_TAPER, BACKDROP_TAPER_DEFAULT_SEC)))
        private set
    /** Seconds Play takes to clear pause blur/dim and return to full pace. */
    var backdropPlayRiseSec by mutableStateOf(backdropPlayRiseFrom(prefs.getFloat(KEY_BACKDROP_PLAY_RISE, BACKDROP_PLAY_RISE_DEFAULT_SEC)))
        private set
    /** Moving styles pulse with the song's bass, read from the player's own audio. */
    var backdropBeatReactive by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_BEAT_REACTIVE, true))
        private set
    /** Under [backdropBeatReactive]: kicks lift the lines' opacity and glow. */
    var backdropBeatPulse by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_BEAT_PULSE, true))
        private set
    /** Under [backdropBeatReactive]: kicks speed the motion up and it coasts down between them. */
    var backdropBeatSpeed by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_BEAT_SPEED, true))
        private set
    /** Moving styles draw as often as the screen does, not 60 times a second. What shows is up to [smoothsBackdrop]. */
    var smootherBackdrop by mutableStateOf(prefs.getBoolean(KEY_SMOOTHER_BACKDROP, false))
        private set
    /** Under [backdropBeatReactive]: [DrumEar] tells drums from other notes. */
    var backdropTellDrums by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_TELL_DRUMS, true))
        private set
    var backdropPauseFade by mutableStateOf(backdropPauseFadeFrom(prefs.getString(KEY_BACKDROP_PAUSE_FADE, null)))
        private set
    /** The lines and shapes go soft as a pause tapers, where blur is on. */
    var backdropPauseBlur by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_PAUSE_BLUR, true))
        private set
    /** Peak blur radius in dp reached at rest when [backdropPauseBlur] is on. */
    var backdropPauseBlurDp by mutableStateOf(backdropPauseBlurDpFrom(prefs.getFloat(KEY_BACKDROP_PAUSE_BLUR_DP, BACKDROP_PAUSE_BLUR_DEFAULT_DP)))
        private set
    /** The mini player in the song's container colours rather than its plain surface variant. */
    var vibrantMiniPlayer by mutableStateOf(prefs.getBoolean(KEY_VIBRANT_MINI_PLAYER, true))
        private set
    /** Android 17 QPR2 lab experiment: frosted backdrop blur behind Now Playing's pill controls. */
    var backdropGlassControls by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_GLASS_CONTROLS, false))
        private set
    /** Visual separation lab toggle A: quiet focus zone softening contours behind text and controls. */
    var backdropFocusZone by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_FOCUS_ZONE, false))
        private set
    /** Visual separation lab toggle B: tonal ink mix off primary so controls stay distinct. */
    var backdropSoftInk by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_SOFT_INK, false))
        private set
    /** Visual separation lab toggle C (Android 17 QPR2): progressive blur behind the lower controls. */
    var backdropLowerBlur by mutableStateOf(prefs.getBoolean(KEY_BACKDROP_LOWER_BLUR, true))
        private set
    var playerLab by mutableStateOf(prefs.playerLab())
        private set
    var backdropShape by mutableStateOf(backdropShapeFrom(prefs.getString(KEY_BACKDROP_SHAPE, null)))
        private set
    var hillLook by mutableStateOf(prefs.hillLook())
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

    fun chooseSongLook(look: SongLook) {
        if (look == songLook) return
        songLook = look
        prefs.edit().putString(KEY_SONG_LOOK, look.name).apply()
    }

    fun chooseBackdropStyle(style: BackdropStyle) {
        if (style == backdropStyle) return
        backdropStyle = style
        prefs.edit().putString(KEY_BACKDROP_STYLE, style.name).apply()
    }

    fun chooseBackdropGround(ground: BackdropGround) {
        if (ground == backdropGround) return
        backdropGround = ground
        prefs.edit().putString(KEY_BACKDROP_GROUND, ground.name).apply()
    }

    /** Shown at once, for a slider being dragged; [saveBackdropTuning] stores it when the finger lifts. */
    fun previewBackdropOpacity(opacity: Float) { backdropOpacity = backdropOpacityFrom(opacity) }

    fun previewBackdropTaper(seconds: Float) { backdropTaperSec = backdropTaperFrom(seconds) }

    fun previewBackdropPlayRise(seconds: Float) { backdropPlayRiseSec = backdropPlayRiseFrom(seconds) }

    fun previewBackdropPauseBlurDp(dp: Float) { backdropPauseBlurDp = backdropPauseBlurDpFrom(dp) }

    fun saveBackdropTuning() {
        prefs.edit().putFloat(KEY_BACKDROP_OPACITY, backdropOpacity).putFloat(KEY_BACKDROP_TAPER, backdropTaperSec)
            .putFloat(KEY_BACKDROP_PLAY_RISE, backdropPlayRiseSec).putFloat(KEY_BACKDROP_PAUSE_BLUR_DP, backdropPauseBlurDp).apply()
    }

    fun chooseBackdropBeatReactive(enabled: Boolean) {
        if (enabled == backdropBeatReactive) return
        backdropBeatReactive = enabled
        prefs.edit().putBoolean(KEY_BACKDROP_BEAT_REACTIVE, enabled).apply()
    }

    fun chooseBackdropBeatPulse(enabled: Boolean) {
        if (enabled == backdropBeatPulse) return
        backdropBeatPulse = enabled
        prefs.edit().putBoolean(KEY_BACKDROP_BEAT_PULSE, enabled).apply()
    }

    fun chooseBackdropTellDrums(enabled: Boolean) {
        if (enabled == backdropTellDrums) return
        backdropTellDrums = enabled
        prefs.edit().putBoolean(KEY_BACKDROP_TELL_DRUMS, enabled).apply()
    }

    fun chooseBackdropBeatSpeed(enabled: Boolean) {
        if (enabled == backdropBeatSpeed) return
        backdropBeatSpeed = enabled
        prefs.edit().putBoolean(KEY_BACKDROP_BEAT_SPEED, enabled).apply()
    }

    fun chooseBackdropPauseFade(fade: BackdropPauseFade) {
        if (fade == backdropPauseFade) return
        backdropPauseFade = fade
        prefs.edit().putString(KEY_BACKDROP_PAUSE_FADE, fade.stored).apply()
    }

    fun chooseBackdropPauseBlur(enabled: Boolean) {
        if (enabled == backdropPauseBlur) return
        backdropPauseBlur = enabled
        prefs.edit().putBoolean(KEY_BACKDROP_PAUSE_BLUR, enabled).apply()
    }

    fun chooseVibrantMiniPlayer(enabled: Boolean) {
        if (enabled == vibrantMiniPlayer) return
        vibrantMiniPlayer = enabled
        prefs.edit().putBoolean(KEY_VIBRANT_MINI_PLAYER, enabled).apply()
    }

    fun chooseBackdropGlassControls(enabled: Boolean) {
        if (enabled == backdropGlassControls) return
        backdropGlassControls = enabled
        prefs.edit().putBoolean(KEY_BACKDROP_GLASS_CONTROLS, enabled).apply()
    }

    fun chooseSmootherBackdrop(enabled: Boolean) {
        if (enabled == smootherBackdrop) return
        smootherBackdrop = enabled
        prefs.edit().putBoolean(KEY_SMOOTHER_BACKDROP, enabled).apply()
    }

    fun chooseBackdropFocusZone(enabled: Boolean) {
        if (enabled == backdropFocusZone) return
        backdropFocusZone = enabled
        prefs.edit().putBoolean(KEY_BACKDROP_FOCUS_ZONE, enabled).apply()
    }

    fun chooseBackdropSoftInk(enabled: Boolean) {
        if (enabled == backdropSoftInk) return
        backdropSoftInk = enabled
        prefs.edit().putBoolean(KEY_BACKDROP_SOFT_INK, enabled).apply()
    }

    fun chooseBackdropLowerBlur(enabled: Boolean) {
        if (enabled == backdropLowerBlur) return
        backdropLowerBlur = enabled
        prefs.edit().putBoolean(KEY_BACKDROP_LOWER_BLUR, enabled).apply()
    }

    /** Follows a finger; [changePlayerLab] stores it. */
    fun previewPlayerLab(next: PlayerLab) { playerLab = next.bounded() }

    fun changePlayerLab(next: PlayerLab) {
        previewPlayerLab(next)
        prefs.savePlayerLab(playerLab)
    }

    fun chooseBackdropShape(shape: BackdropShape) {
        if (shape == backdropShape) return
        backdropShape = shape
        prefs.edit().putString(KEY_BACKDROP_SHAPE, shape.name).apply()
    }

    /** Follows a finger; [changeHillLook] stores it. */
    fun previewHillLook(next: HillLook) { hillLook = next.bounded() }

    fun changeHillLook(next: HillLook) {
        previewHillLook(next)
        prefs.saveHillLook(hillLook)
    }

    /** Every backdrop choice back to its default; the rest of Appearance is left alone. */
    fun resetBackdrop() {
        backdropStyle = backdropStyleFrom(null)
        backdropGround = backdropGroundFrom(null)
        backdropOpacity = BACKDROP_OPACITY_DEFAULT
        backdropTaperSec = BACKDROP_TAPER_DEFAULT_SEC
        backdropPlayRiseSec = BACKDROP_PLAY_RISE_DEFAULT_SEC
        backdropBeatReactive = true
        backdropBeatPulse = true
        backdropBeatSpeed = true
        smootherBackdrop = false
        backdropTellDrums = true
        backdropPauseFade = backdropPauseFadeFrom(null)
        backdropPauseBlur = true
        backdropPauseBlurDp = BACKDROP_PAUSE_BLUR_DEFAULT_DP
        vibrantMiniPlayer = true
        backdropGlassControls = false
        backdropFocusZone = false
        backdropSoftInk = false
        backdropLowerBlur = true
        backdropShape = backdropShapeFrom(null)
        changeHillLook(HillLook())
        prefs.edit().remove(KEY_BACKDROP_STYLE).remove(KEY_BACKDROP_GROUND).remove(KEY_BACKDROP_OPACITY)
            .remove(KEY_BACKDROP_TAPER).remove(KEY_BACKDROP_PLAY_RISE)
            .remove(KEY_BACKDROP_BEAT_REACTIVE).remove(KEY_BACKDROP_BEAT_PULSE).remove(KEY_BACKDROP_BEAT_SPEED)
            .remove(KEY_BACKDROP_TELL_DRUMS).remove(KEY_SMOOTHER_BACKDROP)
            .remove(KEY_BACKDROP_PAUSE_FADE).remove(KEY_BACKDROP_PAUSE_BLUR).remove(KEY_BACKDROP_PAUSE_BLUR_DP)
            .remove(KEY_VIBRANT_MINI_PLAYER).remove(KEY_BACKDROP_GLASS_CONTROLS).remove(KEY_BACKDROP_FOCUS_ZONE)
            .remove(KEY_BACKDROP_SOFT_INK).remove(KEY_BACKDROP_LOWER_BLUR)
            .remove(KEY_BACKDROP_SHAPE).apply()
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
        const val KEY_SONG_LOOK = "lab_song_look"
        const val KEY_BACKDROP_GROUND = "backdrop_ground"
        const val KEY_BACKDROP_OPACITY = "backdrop_opacity"
        const val KEY_BACKDROP_TAPER = "backdrop_taper"
        const val KEY_BACKDROP_PLAY_RISE = "backdrop_play_rise"
        const val KEY_BACKDROP_BEAT_REACTIVE = "backdrop_beat_reactive"
        const val KEY_BACKDROP_BEAT_PULSE = "backdrop_beat_pulse"
        const val KEY_BACKDROP_BEAT_SPEED = "backdrop_beat_speed"
        const val KEY_SMOOTHER_BACKDROP = "backdrop_smoother"
        const val KEY_BACKDROP_TELL_DRUMS = "backdrop_tell_drums"
        const val KEY_BACKDROP_PAUSE_FADE = "backdrop_pause_fade"
        const val KEY_BACKDROP_PAUSE_BLUR = "backdrop_pause_blur"
        const val KEY_BACKDROP_PAUSE_BLUR_DP = "backdrop_pause_blur_dp"
        const val KEY_VIBRANT_MINI_PLAYER = "vibrant_mini_player"
        const val KEY_BACKDROP_GLASS_CONTROLS = "backdrop_glass_controls"
        const val KEY_BACKDROP_FOCUS_ZONE = "backdrop_focus_zone"
        const val KEY_BACKDROP_SOFT_INK = "backdrop_soft_ink"
        const val KEY_BACKDROP_LOWER_BLUR = "backdrop_lower_blur"
        const val KEY_BACKDROP_SHAPE = "backdrop_shape"
    }
}

@Composable
fun rememberAppearanceSettings(): AppearanceSettings {
    val context = LocalContext.current
    return remember(context) {
        AppearanceSettings(context.getSharedPreferences("appearance", Context.MODE_PRIVATE))
    }
}
