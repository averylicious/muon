package dev.avery.muon

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp

private val Weights = listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold)

/**
 * Optical size is a property of the typeface, not of the text style, so each role gets a family asking
 * the font for its own size. Every family reads the same variable font file; `docs/fonts.md` records why
 * it keeps only the weight and optical-size axes.
 */
private fun googleSansFlex(opticalSize: TextUnit): FontFamily = FontFamily(
    Weights.map { weight ->
        Font(R.font.google_sans_flex, weight, FontStyle.Normal,
            variationSettings = FontVariation.Settings(weight, FontStyle.Normal,
                FontVariation.opticalSizing(opticalSize)))
    }
)

private fun TextStyle.onGoogleSansFlex(): TextStyle =
    copy(fontFamily = googleSansFlex(if (fontSize.isSpecified) fontSize else 14.sp))

/**
 * The sizes are Material's, measured against Android's Settings app: an expanded screen title is
 * `displaySmall` and a collapsed one `titleLarge`. Titles take the weight through [screenTitle] and
 * [barTitle]. Bold is a call-site exception, not a role.
 */
internal val MuonTypography = Typography().run {
    copy(
        displayLarge = displayLarge.onGoogleSansFlex(),
        displayMedium = displayMedium.onGoogleSansFlex(),
        displaySmall = displaySmall.onGoogleSansFlex(),
        headlineLarge = headlineLarge.onGoogleSansFlex(),
        headlineMedium = headlineMedium.onGoogleSansFlex(),
        headlineSmall = headlineSmall.onGoogleSansFlex(),
        titleLarge = titleLarge.onGoogleSansFlex(),
        titleMedium = titleMedium.onGoogleSansFlex(),
        titleSmall = titleSmall.onGoogleSansFlex(),
        bodyLarge = bodyLarge.onGoogleSansFlex(),
        bodyMedium = bodyMedium.onGoogleSansFlex(),
        bodySmall = bodySmall.onGoogleSansFlex(),
        labelLarge = labelLarge.onGoogleSansFlex(),
        labelMedium = labelMedium.onGoogleSansFlex(),
        labelSmall = labelSmall.onGoogleSansFlex(),
    )
}

/** Medium is the weight of Material's `displaySmallEmphasized`, and of the titles in Android's Settings app. */
internal val Typography.screenTitle: TextStyle get() = displaySmall.copy(fontWeight = FontWeight.Medium)

internal val Typography.barTitle: TextStyle get() = titleLarge.copy(fontWeight = FontWeight.Medium)

/**
 * A collapsing bar hands its expanded slot a larger style and its collapsed slot `titleLarge`, so the
 * style it was given says which slot this is without watching the scroll position or recomposing as the
 * bar collapses. A compact bar hands `titleLarge` too.
 */
@Composable
internal fun inCollapsedBarSlot(): Boolean =
    LocalTextStyle.current.fontSize == MaterialTheme.typography.titleLarge.fontSize
