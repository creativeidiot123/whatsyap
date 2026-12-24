package com.ankit.whatsyap

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.ankit.whatsyap.R

/**
 * The type scale behind [WhatsYapTheme]: all 15 Material 3 styles plus their 15 emphasized twins, set
 * up the way Android's own type scale sets up this font.
 *
 * Plain styles use Material's token weights (400 and 500) with square letter ends (ROND 0); the
 * emphasized ones are 100 heavier with rounded ends (ROND 100). Big titles use the font's display
 * optical size (opsz 32), so large text is set tighter and finer; everything else keeps the text
 * size the font is drawn for (18). Each family registers only the weights its styles and bold
 * spans use, so the app holds 16 typefaces at most.
 */
internal object WhatsYapTypeScale {

    private fun flex(weights: List<Int>, round: Float, opticalSize: Float?): FontFamily = FontFamily(
        weights.map { weight ->
            val settings = buildList {
                add(FontVariation.weight(weight))
                add(FontVariation.Setting("ROND", round))
                if (opticalSize != null) add(FontVariation.Setting("opsz", opticalSize))
            }
            Font(
                resId = R.font.whatsyap_flex,
                weight = FontWeight(weight),
                variationSettings = FontVariation.Settings(*settings.toTypedArray())
            )
        }
    )

    private val TextWeights = listOf(400, 500, 600, 700)
    private val DisplayWeights = listOf(400, 500)

    /** Square ends, text optical size: body, labels and titles. Built once per process. */
    val FlexFamily: FontFamily by lazy { flex(TextWeights, round = 0f, opticalSize = null) }

    /** Rounded ends, text optical size: the emphasized body, label and title styles. */
    val FlexRoundedFamily: FontFamily by lazy { flex(TextWeights, round = 100f, opticalSize = null) }

    /** Square ends, display optical size: display and headline styles. */
    val FlexDisplayFamily: FontFamily by lazy { flex(DisplayWeights, round = 0f, opticalSize = 32f) }

    /** Rounded ends, display optical size: emphasized display and headline styles. */
    val FlexDisplayRoundedFamily: FontFamily by lazy { flex(DisplayWeights.map { it + 100 }, round = 100f, opticalSize = 32f) }

    /** Plain weight → emphasized weight: 100 heavier, as the emphasized variable fonts are. */
    internal fun emphasizedWeight(weight: FontWeight?): FontWeight =
        FontWeight(((weight?.weight ?: 400) + 100).coerceAtMost(800))

    /** The families one font choice uses: plain and emphasized, for text and for big titles. */
    data class Families(
        val text: FontFamily,
        val textEmphasized: FontFamily,
        val display: FontFamily,
        val displayEmphasized: FontFamily
    ) {
        companion object {
            /** A font without Flex's axes uses the same family everywhere. */
            fun single(family: FontFamily) = Families(family, family, family, family)
            val Flex: Families by lazy { Families(FlexFamily, FlexRoundedFamily, FlexDisplayFamily, FlexDisplayRoundedFamily) }
        }
    }

    /**
     * Builds the full typography with the Material 3 token sizes. Body text keeps WhatsYap's line
     * heights: plain text across the app inherits them, so changing them would move every screen.
     *
     * @param rtl right-to-left UI: no negative tracking, which splits joined Arabic letters.
     */
    fun build(families: Families, rtl: Boolean): Typography {
        fun track(value: Float): TextUnit = if (rtl && value < 0f) 0.sp else value.sp
        fun style(size: TextUnit, line: TextUnit, weight: Int, tracking: Float = 0f, display: Boolean = false, tnum: Boolean = false) =
            TextStyle(
                fontFamily = if (display) families.display else families.text,
                fontWeight = FontWeight(weight),
                fontSize = size,
                lineHeight = line,
                letterSpacing = track(tracking),
                fontFeatureSettings = if (tnum) "tnum" else null
            )
        fun TextStyle.emphasized(display: Boolean = false) = copy(
            fontFamily = if (display) families.displayEmphasized else families.textEmphasized,
            fontWeight = emphasizedWeight(fontWeight)
        )

        val displayLarge = style(57.sp, 64.sp, 400, display = true)
        val displayMedium = style(45.sp, 52.sp, 400, display = true)
        val displaySmall = style(36.sp, 44.sp, 400, display = true)
        val headlineLarge = style(32.sp, 40.sp, 400, display = true)
        val headlineMedium = style(28.sp, 36.sp, 400, display = true)
        val headlineSmall = style(24.sp, 32.sp, 400, display = true)
        val titleLarge = style(22.sp, 28.sp, 400)
        val titleMedium = style(16.sp, 24.sp, 500)
        val titleSmall = style(14.sp, 20.sp, 500)
        val bodyLarge = style(WhatsYapTextSize.Title, 20.5.sp, 400) // WhatsYap line height
        val bodyMedium = style(WhatsYapTextSize.Body, 19.sp, 400) // WhatsYap line height
        val bodySmall = style(12.sp, 16.sp, 400, tracking = 0.1f)
        val labelLarge = style(14.sp, 20.sp, 500)
        val labelMedium = style(12.sp, 16.sp, 500, tracking = 0.1f)
        val labelSmall = style(11.sp, 16.sp, 500, tracking = 0.1f, tnum = true)

        return Typography(
            displayLarge = displayLarge,
            displayMedium = displayMedium,
            displaySmall = displaySmall,
            headlineLarge = headlineLarge,
            headlineMedium = headlineMedium,
            headlineSmall = headlineSmall,
            titleLarge = titleLarge,
            titleMedium = titleMedium,
            titleSmall = titleSmall,
            bodyLarge = bodyLarge,
            bodyMedium = bodyMedium,
            bodySmall = bodySmall,
            labelLarge = labelLarge,
            labelMedium = labelMedium,
            labelSmall = labelSmall,
            displayLargeEmphasized = displayLarge.emphasized(display = true),
            displayMediumEmphasized = displayMedium.emphasized(display = true),
            displaySmallEmphasized = displaySmall.emphasized(display = true),
            headlineLargeEmphasized = headlineLarge.emphasized(display = true),
            headlineMediumEmphasized = headlineMedium.emphasized(display = true),
            headlineSmallEmphasized = headlineSmall.emphasized(display = true),
            titleLargeEmphasized = titleLarge.emphasized(),
            titleMediumEmphasized = titleMedium.emphasized(),
            titleSmallEmphasized = titleSmall.emphasized(),
            bodyLargeEmphasized = bodyLarge.emphasized(),
            bodyMediumEmphasized = bodyMedium.emphasized(),
            bodySmallEmphasized = bodySmall.emphasized(),
            labelLargeEmphasized = labelLarge.emphasized(),
            labelMediumEmphasized = labelMedium.emphasized(),
            labelSmallEmphasized = labelSmall.emphasized()
        )
    }
}
