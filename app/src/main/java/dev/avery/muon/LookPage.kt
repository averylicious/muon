package dev.avery.muon

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** The bar surfaces [offered] on this phone, and the one [shown], which is not the stored one where that can't be drawn. */
internal class BarChoices(val offered: List<BarSurface>, val shown: BarSurface, val frosted: Boolean, val liquidOffered: Boolean)

internal fun barChoices(appearance: AppearanceSettings, sdk: Int = Build.VERSION.SDK_INT): BarChoices {
    val liquid = liquidAvailable(appearance.navBar, backdropOnThisPhone)
    return BarChoices(BarSurface.entries.filter { it != BarSurface.Liquid || liquid },
        effectiveBarSurface(appearance.barSurface, Expressive.blur, sdk, liquid), frostedAvailable(Expressive.blur, sdk), liquid)
}

private enum class LookFine { Bars, Glass }

/** Everything about how Muon looks, a step below Settings. */
@Composable
internal fun LookPage(appearance: AppearanceSettings, back: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val bars = barChoices(appearance)
    val floating = appearance.navBar == NavBarStyle.Floating
    var fine by rememberSaveable { mutableStateOf<LookFine?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp + LocalUnderBars.current),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back, modifier = Modifier.semantics { contentDescription = "Back" }) { MuonIcon("back") }
            Text("Look", style = MaterialTheme.typography.screenTitle, modifier = Modifier.padding(start = 8.dp).semantics { heading() })
        }
        LookCard("Bars") {
            BarSurfacePictures(appearance, bars.offered, bars.shown, bars.frosted)
            val note = when {
                bars.frosted -> if (bars.liquidOffered) "Liquid and Frosted use more battery" else "Frosted uses more battery"
                Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> "Frosted needs Android 12+"
                else -> "Frosted needs Blur"
            }
            Text(note, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Choices(NavBarStyle.entries, appearance.navBar, ::navBarStyleLabel) { appearance.chooseNavBar(it) }
            if (backdropOnThisPhone && bars.shown == BarSurface.Frosted) SettingsGroup {
                SettingsRow(index = 0, count = 1, headline = "Android 17 backdrop blur", leading = rowIcon("blur"),
                    supporting = "System blur for bars; player stays solid while opening",
                    trailing = { Switch(checked = appearance.backdropBars, onCheckedChange = null) },
                    toggled = appearance.backdropBars, onToggle = { appearance.chooseBackdropBars(it) })
            }
        }
        val liquid = bars.shown == BarSurface.Liquid
        if (floating) Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            FoldCard("tune", "Adjust bars", "${(appearance.floatWidth * 100).roundToInt()}% wide, ${appearance.floatTabHeight} dp tabs",
                open = fine == LookFine.Bars, first = true, last = !liquid || fine == LookFine.Glass,
                toggle = { fine = if (fine == LookFine.Bars) null else LookFine.Bars }) { BarRows(appearance) }
            if (liquid) FoldCard("blur", "Adjust glass", "${appearance.liquid.blurDp.roundToInt()} dp blur, ${(appearance.liquid.tint * 100).roundToInt()}% tint",
                open = fine == LookFine.Glass, first = fine == LookFine.Bars, last = true,
                toggle = { fine = if (fine == LookFine.Glass) null else LookFine.Glass }) { SettingsGroup { LiquidRows(appearance, 0, 5) } }
        }
        LookCard("Now Playing backdrop") {
            BackdropPictures(appearance)
            Text("Tune it live from Now Playing", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        LookCard("Colour") {
            val dynamic = dynamicColorAvailable(Build.VERSION.SDK_INT)
            // Show what will actually render: a device without dynamic colour cannot honour Material You.
            val shown = effectivePalette(appearance.palette, dynamic)
            Choices(PaletteChoice.entries, shown, ::paletteLabel, enabled = { it != PaletteChoice.MaterialYou || dynamic }) { appearance.choose(it) }
            Text(if (dynamic) paletteDescription(shown) else "Material You needs Android 12+",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Choices(ThemeChoice.entries, appearance.theme, ::themeChoiceLabel) { appearance.chooseTheme(it) }
            SettingsGroup {
                SettingsRow(index = 0, count = 2, headline = "Pure black", supporting = "True black in dark mode", leading = rowIcon("contrast"),
                    trailing = { Switch(checked = appearance.amoled, onCheckedChange = null) },
                    toggled = appearance.amoled, onToggle = { appearance.chooseAmoled(it) })
                BlurRow(appearance, index = 1, count = 2)
            }
        }
    }
}

@Composable
private fun LookCard(title: String, body: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(FoldCorner), color = colors.surfaceContainerHigh) {
        CompositionLocalProvider(LocalRowGround provides colors.surface) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                body()
            }
        }
    }
}

@Composable
internal fun BlurRow(appearance: AppearanceSettings, index: Int = 0, count: Int = 1) =
    SettingsRow(index = index, count = count, headline = "Blur", leading = rowIcon("blur"),
        // Compose applies blur from Android 12; older phones keep the cover backdrop alone.
        supporting = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "Turn off if the app stutters" else "Blurred cover only (frosted bars need Android 12+)",
        trailing = { Switch(checked = Expressive.blur, onCheckedChange = null) },
        toggled = Expressive.blur, onToggle = { appearance.chooseExpressiveBlur(it) })

@Composable
private fun BarRows(appearance: AppearanceSettings) = SettingsGroup {
    val rows = 10
    SliderRow(index = 0, count = rows, headline = "Bar width", supporting = "${(appearance.floatWidth * 100).roundToInt()}%",
        value = appearance.floatWidth, range = FLOAT_WIDTH_MIN..1f, steps = ((1f - FLOAT_WIDTH_MIN) / FLOAT_WIDTH_STEP).roundToInt() - 1,
        change = { appearance.previewFloatWidth(it) }, done = { appearance.saveFloatSize() })
    SliderRow(index = 1, count = rows, headline = "Tab height", supporting = "${appearance.floatTabHeight} dp",
        value = appearance.floatTabHeight.toFloat(), range = FLOAT_TAB_HEIGHT_MIN_DP.toFloat()..FLOAT_TAB_HEIGHT_MAX_DP.toFloat(),
        steps = (FLOAT_TAB_HEIGHT_MAX_DP - FLOAT_TAB_HEIGHT_MIN_DP) / FLOAT_TAB_HEIGHT_STEP_DP - 1,
        change = { appearance.previewFloatTabHeight(it.roundToInt()) }, done = { appearance.saveFloatSize() })
    BarLookRows(appearance, 2, rows)
    SettingsRow(index = 9, count = rows, headline = "Tuck in while scrolling", leading = rowIcon("motion"),
        supporting = "Folds mini player beside the tab",
        trailing = { Switch(checked = appearance.tuckIn, onCheckedChange = null) },
        toggled = appearance.tuckIn, onToggle = { appearance.chooseTuckIn(it) })
}

private enum class LiquidStart(val label: String, val glass: LiquidGlass) {
    Clear("Clear", LiquidGlass.Clear), Soft("Soft", LiquidGlass.Soft), Deep("Deep", LiquidGlass.Deep)
}

@Composable
private fun LiquidRows(appearance: AppearanceSettings, first: Int, rows: Int) {
    val glass = appearance.liquid
    @Composable
    fun dial(row: Int, headline: String, shown: String, value: Float, range: ClosedFloatingPointRange<Float>, next: (Float) -> LiquidGlass) =
        SliderRow(index = first + row, count = rows, headline = headline, supporting = shown, value = value, range = range, steps = 0,
            change = { appearance.previewLiquid(next(it)) }, done = { appearance.changeLiquid(appearance.liquid) })
    ChoiceRow(index = first, count = rows, headline = "Start from", options = LiquidStart.entries,
        chosen = LiquidStart.entries.firstOrNull { it.glass == glass }, label = { it?.label.orEmpty() }) { start -> start?.let { appearance.changeLiquid(it.glass) } }
    dial(1, "Bend", "${glass.bendDp.roundToInt()} dp", glass.bendDp, LIQUID_BEND_DP) { glass.copy(bendDp = it) }
    dial(2, "Glass blur", "${glass.blurDp.roundToInt()} dp", glass.blurDp, LIQUID_BLUR_DP) { glass.copy(blurDp = it) }
    dial(3, "Tint", "${(glass.tint * 100).roundToInt()}%", glass.tint, LIQUID_TINT) { glass.copy(tint = it) }
    dial(4, "Shine", "${(glass.shine * 100).roundToInt()}%", glass.shine, LIQUID_SHINE) { glass.copy(shine = it) }
}

@Composable
private fun BarLookRows(appearance: AppearanceSettings, first: Int, rows: Int) {
    val look = appearance.barLook
    @Composable
    fun dial(row: Int, headline: String, shown: String, value: Float, range: ClosedFloatingPointRange<Float>, stops: Int, next: (Float) -> BarLook) =
        SliderRow(index = first + row, count = rows, headline = headline, supporting = shown, value = value, range = range, steps = stops,
            change = { appearance.previewBarLook(next(it)) }, done = { appearance.changeBarLook(appearance.barLook) })
    fun span(dp: IntRange) = dp.first.toFloat()..dp.last.toFloat()
    dial(0, "Corners", if (look.round == 1f) "Full" else "${(look.round * 100).roundToInt()}%", look.round, 0f..1f, 0) { look.copy(round = it) }
    dial(1, "Distance from edge", "${look.edgeDp} dp", look.edgeDp.toFloat(), span(BAR_EDGE_DP),
        (BAR_EDGE_DP.last - BAR_EDGE_DP.first) / BAR_EDGE_STEP_DP - 1) { look.copy(edgeDp = it.roundToInt()) }
    ChoiceRow(index = first + 2, count = rows, headline = "Bars", options = listOf(false, true), chosen = look.joined,
        label = { if (it) "Joined" else "Separate" }) { appearance.changeBarLook(look.copy(joined = it)) }
    dial(3, "Gap", if (look.joined) "${look.gapDp} dp while tucked" else "${look.gapDp} dp", look.gapDp.toFloat(), span(BAR_GAP_DP), 0) { look.copy(gapDp = it.roundToInt()) }
    ChoiceRow(index = first + 4, count = rows, headline = "Tab labels", options = TabLabels.entries, chosen = look.labels,
        label = { it.label }) { appearance.changeBarLook(look.copy(labels = it)) }
    SettingsRow(index = first + 5, count = rows, headline = "Slide between tabs", leading = rowIcon("motion"),
        supporting = "Drag along the tabs to switch",
        trailing = { Switch(checked = look.slide, onCheckedChange = null) },
        toggled = look.slide, onToggle = { appearance.changeBarLook(look.copy(slide = it)) })
    dial(6, "Bounce", if (look.bounce == 0f) "Off" else "${(look.bounce * 100).roundToInt()}%", look.bounce, 0f..1f, 0) { look.copy(bounce = it) }
}
