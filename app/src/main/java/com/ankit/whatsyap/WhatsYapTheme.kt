package com.ankit.whatsyap

import androidx.compose.material3.MotionScheme
import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.WindowCompat

enum class WhatsYapThemeMode { LIGHT, AMOLED, NOIR_GOLD }

internal fun shouldPreferDarkContentOnLuminance(luminance: Float): Boolean {
    val l = luminance.coerceIn(0f, 1f)
    val darkContrast = (l + 0.05f) / 0.0566f // #0C1317 relative luminance ~ 0.0066
    val lightContrast = 1.05f / (l + 0.05f)  // #FFFFFF relative luminance = 1.0
    return darkContrast >= lightContrast
}

/** Picks dark or light ink automatically so FAB/badge icons always achieve the highest contrast. */
fun Color.contrastingContentColor(): Color =
    if (shouldPreferDarkContentOnLuminance(luminance())) Color(0xFF0C1317) else Color.White

/** Returns Android 12+ wallpaper-derived Material You palette when supported by this OS version. */
fun resolvePlatformDynamicColorScheme(context: Context, isDark: Boolean): ColorScheme? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    return if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
}

@Immutable
data class WaColors(
    val themeMode: WhatsYapThemeMode,
    val isDark: Boolean,
    val chatCanvas: Color,
    val appSurface: Color,
    val elevatedBar: Color,
    val outgoingBubble: Color,
    val incomingBubble: Color,
    val accentGreen: Color,
    val brightGreen: Color,
    val blueTick: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val pillActiveBg: Color,
    val pillActiveText: Color,
    val pillInactiveBg: Color,
    val antiDeleteRed: Color,
    val warningAmber: Color,
    val quotedBg: Color,
    val divider: Color,
    val mediaScrim: Color,
    val doodleColor: Color,
    val doodleTintAlpha: Float
)


val WaLightColors = WaColors(
    themeMode = WhatsYapThemeMode.LIGHT,
    isDark = false,
    chatCanvas = Color(0xFFEFEAE2),
    appSurface = Color(0xFFFFFFFF),
    elevatedBar = Color(0xFFF1F3F5),
    outgoingBubble = Color(0xFFDCF5D4),
    incomingBubble = Color(0xFFFFFFFF),
    accentGreen = Color(0xFF0A7D68),
    brightGreen = Color(0xFF22A464),
    blueTick = Color(0xFF4FB3E8),
    textPrimary = Color(0xFF121A1F),
    textSecondary = Color(0xFF6A7880),
    pillActiveBg = Color(0xFFD8FDD2),
    pillActiveText = Color(0xFF15603E),
    pillInactiveBg = Color(0xFFF1F3F5),
    antiDeleteRed = Color(0xFFD32F2F),
    warningAmber = Color(0xFFE65100),
    quotedBg = Color(0x14000000),
    divider = Color(0xFFE8ECEE),
    mediaScrim = Color(0x66000000),
    doodleColor = Color(0xFF8C8275),
    doodleTintAlpha = 0.18f
)

val WaAmoledColors = WaColors(
    themeMode = WhatsYapThemeMode.AMOLED,
    isDark = true,
    chatCanvas = Color(0xFF000000),
    appSurface = Color(0xFF000000),
    elevatedBar = Color(0xFF14181B),
    outgoingBubble = Color(0xFF194A36),
    incomingBubble = Color(0xFF1E2226),
    accentGreen = Color(0xFF00C49A),
    brightGreen = Color(0xFF2BC46D),
    blueTick = Color(0xFF4FB3E8),
    textPrimary = Color(0xFFF5F7FA),
    textSecondary = Color(0xFF9AA3AB),
    pillActiveBg = Color(0xFF0A332B),
    pillActiveText = Color(0xFF2FE676),
    pillInactiveBg = Color(0xFF181C20),
    antiDeleteRed = Color(0xFFFF5C72),
    warningAmber = Color(0xFFFFB74D),
    quotedBg = Color(0x4D000000),
    divider = Color(0xFF1F2429),
    mediaScrim = Color(0x80000000),
    doodleColor = Color(0xFFCBD5E1),
    doodleTintAlpha = 0.16f
)


val WaNoirGoldColors = WaColors(
    themeMode = WhatsYapThemeMode.NOIR_GOLD,
    isDark = true,
    chatCanvas = Color(0xFF0B0A08),
    appSurface = Color(0xFF0F0D0A),
    elevatedBar = Color(0xFF1C1812),
    outgoingBubble = Color(0xFF423212),
    incomingBubble = Color(0xFF1F1B14),
    accentGreen = Color(0xFFD9A441),
    brightGreen = Color(0xFFFBBF24),
    blueTick = Color(0xFFFCD34D),
    textPrimary = Color(0xFFFAF5EA),
    textSecondary = Color(0xFFB4A488),
    pillActiveBg = Color(0xFF2D230E),
    pillActiveText = Color(0xFFFDE68A),
    pillInactiveBg = Color(0xFF1E1A13),
    antiDeleteRed = Color(0xFFF87171),
    warningAmber = Color(0xFFF59E0B),
    quotedBg = Color(0x38000000),
    divider = Color(0xFF2B2418),
    mediaScrim = Color(0x80000000),
    doodleColor = Color(0xFFFBBF24),
    doodleTintAlpha = 0.18f
)

internal fun presetFor(mode: WhatsYapThemeMode): WaColors = when (mode) {
    WhatsYapThemeMode.LIGHT -> WaLightColors
    WhatsYapThemeMode.AMOLED -> WaAmoledColors
    WhatsYapThemeMode.NOIR_GOLD -> WaNoirGoldColors
}

private val fallbackSchemes = mutableMapOf<WhatsYapThemeMode, ColorScheme>()

/**
 * The wallpaper colors on supported phones, or a scheme generated from the preset. Android has no
 * black version of its palette, so AMOLED blackens the background roles and keeps every other one.
 */
internal fun whatsyapColorScheme(
    mode: WhatsYapThemeMode,
    dynamicScheme: ColorScheme? = null
): ColorScheme {
    if (dynamicScheme != null) {
        return if (mode == WhatsYapThemeMode.AMOLED) dynamicScheme.copy(background = Color.Black, surface = Color.Black)
        else dynamicScheme
    }
    return synchronized(fallbackSchemes) {
        fallbackSchemes.getOrPut(mode) {
            val preset = presetFor(mode)
            com.materialkolor.material3.dynamicColorScheme(
                seedColor = preset.accentGreen,
                isDark = preset.isDark,
                isAmoled = mode == WhatsYapThemeMode.AMOLED,
                style = resolvePaletteStyleForTheme(mode),
                specVersion = com.materialkolor.dynamiccolor.ColorSpec.SpecVersion.SPEC_2025
            )
        }
    }
}

/**
 * WhatsYap's own color names, read off the Material scheme with the roles a Material 3 Expressive
 * chat app gives each part: outgoing bubbles on primaryContainer, incoming ones a step off the
 * background, selected chips on secondaryContainer, dividers on outlineVariant.
 */
internal fun colorsForTheme(mode: WhatsYapThemeMode, scheme: ColorScheme = whatsyapColorScheme(mode)): WaColors {
    val preset = presetFor(mode)
    val amoled = mode == WhatsYapThemeMode.AMOLED
    return preset.copy(
        chatCanvas = scheme.surface,
        appSurface = scheme.surface,
        elevatedBar = scheme.surfaceContainerHigh,
        outgoingBubble = scheme.primaryContainer,
        // Incoming bubbles sit on the plain surface sheet, so they take the strongest surface
        // step that still reads as neutral; the lower steps blended into the background.
        incomingBubble = when {
            amoled -> scheme.surfaceContainerHigh
            else -> scheme.surfaceContainerHighest
        },
        accentGreen = scheme.primary,
        brightGreen = scheme.primary,
        blueTick = scheme.primary,
        textPrimary = scheme.onSurface,
        textSecondary = scheme.onSurfaceVariant,
        pillActiveBg = scheme.secondaryContainer,
        pillActiveText = scheme.onSecondaryContainer,
        pillInactiveBg = scheme.surfaceContainerHigh,
        antiDeleteRed = scheme.error,
        divider = scheme.outlineVariant,
        // The chat doodle is tinted with the theme's primary color, so it follows the accent and
        // Material You, and kept faint so it never competes with the bubbles.
        doodleColor = scheme.primary,
        doodleTintAlpha = when {
            amoled -> 0.16f
            preset.isDark -> 0.18f
            else -> 0.12f
        }
    )
}

val LocalWaColors = staticCompositionLocalOf { WaNoirGoldColors }
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun WhatsYapTheme(
    themeMode: WhatsYapThemeMode = WhatsYapThemeMode.NOIR_GOLD,
    hapticsEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isDark = presetFor(themeMode).isDark
    val dynamicScheme = remember(isDark, context, configuration) { resolvePlatformDynamicColorScheme(context, isDark) }
    val m3Scheme = remember(themeMode, dynamicScheme) {
        whatsyapColorScheme(themeMode, dynamicScheme = dynamicScheme)
    }
    val waColors = remember(themeMode, m3Scheme) {
        colorsForTheme(themeMode, m3Scheme)
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !waColors.isDark
            controller.isAppearanceLightNavigationBars = !waColors.isDark
        }
    }

    // Tight letter spacing splits joined letters (Arabic titles wrapped their last letter), so
    // use normal spacing when the app runs right to left.
    val rtlUi = LocalLayoutDirection.current == LayoutDirection.Rtl
    val typography = remember(rtlUi) {
        WhatsYapTypeScale.build(families = WhatsYapTypeScale.Families.Flex, rtl = rtlUi)
    }

    // The Material 3 Expressive corner scale (4 / 8 / 12 / 16 / 20 / 28 / 32 / 48 dp).
    val expressiveShapes = remember {
        Shapes(
            extraSmall = RoundedCornerShape(WhatsYapRadius.XSmall),
            small = RoundedCornerShape(WhatsYapRadius.Small),
            medium = RoundedCornerShape(WhatsYapRadius.Medium),
            large = RoundedCornerShape(WhatsYapRadius.Large),
            largeIncreased = RoundedCornerShape(WhatsYapRadius.XLarge),
            extraLarge = RoundedCornerShape(WhatsYapRadius.Sheet),
            extraLargeIncreased = RoundedCornerShape(WhatsYapRadius.SheetIncreased),
            extraExtraLarge = RoundedCornerShape(WhatsYapRadius.Hero)
        )
    }


    val platformHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val haptics = remember(platformHaptics, hapticsEnabled) {
        if (hapticsEnabled) TapHaptics.notingLongPresses(platformHaptics)
        else object : androidx.compose.ui.hapticfeedback.HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: androidx.compose.ui.hapticfeedback.HapticFeedbackType) = Unit
        }
    }
    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalHapticFeedback provides haptics,
        LocalWaColors provides waColors
    ) {
        MaterialExpressiveTheme(
            colorScheme = m3Scheme,
            motionScheme = MotionScheme.expressive(),
            shapes = expressiveShapes,
            typography = typography
        ) {
            // Every plain tappable thing ticks on tap (see ui/haptics/TapHaptics.kt).
            val ripple = LocalIndication.current
            val tapEffect = remember(ripple, hapticsEnabled) {
                if (hapticsEnabled) (ripple as? IndicationNodeFactory)?.let { HapticIndication(it) } ?: ripple
                else ripple
            }
            CompositionLocalProvider(LocalIndication provides tapEffect, content = content)
        }
    }
}

/**
 * How colorful each theme's generated scheme is. Tonal Spot is Material's (and Android's) default
 * and suits most themes; the louder themes get Vibrant so their accent still pops.
 */
internal fun resolvePaletteStyleForTheme(themeMode: WhatsYapThemeMode): com.materialkolor.PaletteStyle {
    return when (themeMode) {
        WhatsYapThemeMode.NOIR_GOLD -> com.materialkolor.PaletteStyle.Vibrant

        else -> com.materialkolor.PaletteStyle.TonalSpot
    }
}
