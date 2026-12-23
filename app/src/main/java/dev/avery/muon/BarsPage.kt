package dev.avery.muon

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** The bar surfaces [offered] on this phone, and the one [shown], which is not the stored one where that can't be drawn. */
internal class BarChoices(val offered: List<BarSurface>, val shown: BarSurface, val frosted: Boolean, val floating: Boolean) {
    val systemBlur: Boolean get() = backdropOnThisPhone && shown == BarSurface.Frosted
    val adjustable: Boolean get() = floating || systemBlur
}

internal fun barChoices(appearance: AppearanceSettings, sdk: Int = Build.VERSION.SDK_INT): BarChoices {
    val liquid = liquidAvailable(appearance.navBar, backdropOnThisPhone)
    return BarChoices(BarSurface.entries.filter { it != BarSurface.Liquid || liquid }, effectiveBarSurface(appearance.barSurface, Expressive.blur, sdk, liquid),
        frostedAvailable(Expressive.blur, sdk), appearance.navBar == NavBarStyle.Floating)
}

/** The size, glass and behavior of the bars, a step below Settings, with the real ones under it to watch. */
@Composable
internal fun BarsPage(appearance: AppearanceSettings, back: () -> Unit) {
    val bars = barChoices(appearance)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp + LocalUnderBars.current),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back, modifier = Modifier.semantics { contentDescription = "Back" }) { MuonIcon("back") }
            Text("Adjust bars", style = MaterialTheme.typography.screenTitle, modifier = Modifier.padding(start = 8.dp).semantics { heading() })
        }
        if (bars.shown == BarSurface.Liquid) BarsCard("Glass") { SettingsGroup { LiquidRows(appearance, 0, 5) } }
        if (bars.systemBlur) BarsCard("Glass") {
            SettingsGroup {
                SettingsRow(index = 0, count = 1, headline = "Android 17 backdrop blur", leading = rowIcon("blur"),
                    supporting = "System blur for bars; player stays solid while opening",
                    trailing = { Switch(checked = appearance.backdropBars, onCheckedChange = null) },
                    toggled = appearance.backdropBars, onToggle = { appearance.chooseBackdropBars(it) })
            }
        }
        if (bars.floating) BarsCard("Shape and behavior") { BarRows(appearance) }
    }
}

@Composable
private fun BarsCard(title: String, body: @Composable () -> Unit) {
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
