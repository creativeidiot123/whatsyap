package com.ankit.whatsyap

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.hct.Hct
import com.materialkolor.material3.dynamicColorScheme
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * The colours of one group-chat bubble, all Material 3 roles of one dynamic scheme: your own
 * bubbles use the app's scheme, and each other person gets a scheme of their own, generated the
 * same way as the app's (same spec, same palette style, light or dark like the app). The bubble
 * is the scheme's primaryContainer, so it follows light and dark mode like every other surface.
 * Your own bubbles in a group are therefore the same colour as in one-to-one chats.
 */
@Immutable
data class VividBubbleTint(
    /** primaryContainer. */
    val container: Color,
    /** Body text: onPrimaryContainer. */
    val ink: Color,
    /** Times, delivered ticks and other quiet text: onPrimaryContainer, softened. */
    val inkVariant: Color,
    /** Links, mentions, read ticks, the selection outline and the play button: primary. */
    val accent: Color,
    /** Icon on [accent]: onPrimary. */
    val onAccent: Color,
    /** Code blocks and unpicked poll options: a light ink overlay on the fill. */
    val containerHigh: Color,
    /** Picked poll options. */
    val containerHighest: Color,
    /** Sender name and number above the bubble: primary, which reads on the chat background. */
    val label: Color,
    /**
     * True when the bubble needs light ink. Read from the colours, not the app's mode: vibrant
     * dark themes have mid-tone containers with dark text, and parts inside must follow the text.
     */
    val isDark: Boolean,
    /** The scheme these came from, for the sender's placeholder picture. */
    val scheme: ColorScheme
)

/** Bubble colours from this scheme's container roles. */
fun ColorScheme.groupBubbleTint(): VividBubbleTint {
    // Vibrant dark schemes put primary and primaryContainer at nearly the same tone, so the
    // accent is the first role that stands out on the bubble (3:1, the bar for icons).
    val (accent, onAccent) = listOf(
        primary to onPrimary,
        tertiary to onTertiary,
        inversePrimary to primaryContainer
    ).firstOrNull { (role, _) -> contrastRatio(role, primaryContainer) >= 3.0 }
        ?: (onPrimaryContainer to primaryContainer)
    return VividBubbleTint(
        container = primaryContainer,
        ink = onPrimaryContainer,
        inkVariant = onPrimaryContainer.copy(alpha = 0.9f).compositeOver(primaryContainer),
        accent = accent,
        onAccent = onAccent,
        containerHigh = onPrimaryContainer.copy(alpha = 0.08f).compositeOver(primaryContainer),
        containerHighest = onPrimaryContainer.copy(alpha = 0.16f).compositeOver(primaryContainer),
        label = primary,
        isDark = onPrimaryContainer.luminance() > primaryContainer.luminance(),
        scheme = this
    )
}

internal fun contrastRatio(a: Color, b: Color): Double {
    val la = a.luminance() + 0.05
    val lb = b.luminance() + 0.05
    return (maxOf(la, lb) / minOf(la, lb)).toDouble()
}

/**
 * How far each sender's hue turns away from the theme's primary hue, in degrees. They all stay
 * within the theme's own colour family, the way Material relates its colours: secondary keeps
 * primary's hue, tertiary turns it a little, and extra colours are harmonized toward primary.
 * So a pink theme gives rose, plum, coral and peach people, never green or cyan. No offset is 0,
 * so no one else matches your own bubbles.
 */
private val GROUP_SENDER_HUE_OFFSETS = doubleArrayOf(-75.0, -50.0, -25.0, 25.0, 50.0, 75.0)

/** How many sender colours a group uses. */
internal val GROUP_SENDER_HUE_SLOTS = GROUP_SENDER_HUE_OFFSETS.size

private data class SenderTintKey(val hue: Int, val isDark: Boolean)

/** One entry per sender colour per light/dark mode (a handful), so this stays tiny. */
private val senderTints = ConcurrentHashMap<SenderTintKey, VividBubbleTint>()

/** Which of the [GROUP_SENDER_HUE_SLOTS] colours a sender gets; the same person always gets the same one. */
internal fun groupSenderHueSlot(senderKey: String): Int =
    Math.floorMod(senderKey.hashCode(), GROUP_SENDER_HUE_SLOTS)

/** The hue for a sender: a near neighbour of the theme's own hue. */
internal fun groupSenderHue(senderKey: String, themePrimary: Color): Double {
    val baseHue = Hct.fromInt(themePrimary.toArgb()).hue
    return Math.floorMod((baseHue + GROUP_SENDER_HUE_OFFSETS[groupSenderHueSlot(senderKey)]).roundToInt(), 360).toDouble()
}

/**
 * Bubble colours for someone else's messages in a group, from their own dynamic Material scheme.
 * Always Material's default Tonal Spot style, even when the app theme is a Vibrant one: everyone's
 * bubbles stay soft (light containers in light mode, deep ones in dark mode) and only yours carry
 * the theme's full colour.
 */
fun groupSenderBubbleTint(senderKey: String, themePrimary: Color, isDarkTheme: Boolean): VividBubbleTint {
    val hue = groupSenderHue(senderKey, themePrimary).toInt()
    return senderTints.getOrPut(SenderTintKey(hue, isDarkTheme)) {
        dynamicColorScheme(
            seedColor = Color(Hct.from(hue.toDouble(), 48.0, 50.0).toInt()),
            isDark = isDarkTheme,
            isAmoled = false,
            style = PaletteStyle.TonalSpot,
            specVersion = ColorSpec.SpecVersion.SPEC_2025
        ).groupBubbleTint()
    }
}

/**
 * WhatsYap's colours as seen from inside a group bubble. Every part drawn in a bubble (text, times,
 * ticks, quotes, polls, voice notes, cards) reads these, so it stays readable on the fill.
 */
fun WaColors.insideVividBubble(tint: VividBubbleTint): WaColors = copy(
    isDark = tint.isDark,
    outgoingBubble = tint.container,
    incomingBubble = tint.container,
    textPrimary = tint.ink,
    textSecondary = tint.inkVariant,
    accentGreen = tint.accent,
    brightGreen = tint.accent,
    blueTick = tint.accent,
    quotedBg = tint.ink.copy(alpha = 0.08f),
    elevatedBar = tint.containerHigh,
    pillActiveBg = tint.containerHighest,
    pillActiveText = tint.ink,
    pillInactiveBg = tint.containerHigh,
    antiDeleteRed = tint.scheme.error,
    divider = tint.ink.copy(alpha = 0.14f)
)
