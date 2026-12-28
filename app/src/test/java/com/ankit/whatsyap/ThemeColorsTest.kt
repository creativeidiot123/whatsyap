package com.ankit.whatsyap

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Every theme takes its colors from the phone's Material palette where there is one. Has its own sandbox for the reason in [AppNavTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], instrumentedPackages = ["com.ankit.whatsyap.theme.sandbox"])
class ThemeColorsTest {
    private val context get() = RuntimeEnvironment.getApplication()

    /** The colors a screen really gets, from the theme as the app sets it up. */
    private fun shown(mode: WhatsYapThemeMode): Pair<ColorScheme, WaColors> {
        var seen: Pair<ColorScheme, WaColors>? = null
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent { WhatsYapTheme(mode) { seen = MaterialTheme.colorScheme to LocalWaColors.current } }
        shadowOf(Looper.getMainLooper()).idle()
        controller.pause().stop().destroy()
        return requireNotNull(seen)
    }

    private fun roles(scheme: ColorScheme) = with(scheme) {
        listOf(primary, onPrimary, primaryContainer, onPrimaryContainer, secondaryContainer, onSecondaryContainer,
            tertiary, tertiaryContainer, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest,
            onSurface, onSurfaceVariant, outlineVariant, error)
    }

    @Test fun lightFollowsThePhonesColors() {
        val phone = dynamicLightColorScheme(context)
        val (scheme, own) = shown(WhatsYapThemeMode.LIGHT)
        assertEquals(roles(phone), roles(scheme))
        assertEquals(phone.surface, scheme.surface)
        assertEquals(phone.primaryContainer, own.outgoingBubble)
    }

    @Test fun darkFollowsThePhonesColors() {
        val phone = dynamicDarkColorScheme(context)
        val (scheme, _) = shown(WhatsYapThemeMode.NOIR_GOLD)
        assertEquals(roles(phone), roles(scheme))
        assertEquals(phone.surface, scheme.surface)
    }

    @Test fun amoledFollowsThePhonesColorsOnBlack() {
        val phone = dynamicDarkColorScheme(context)
        val (scheme, own) = shown(WhatsYapThemeMode.AMOLED)
        assertEquals(roles(phone), roles(scheme))
        assertEquals(listOf(Color.Black, Color.Black), listOf(scheme.surface, scheme.background))
        assertEquals(listOf(Color.Black, Color.Black), listOf(own.chatCanvas, own.appSurface))
        assertNotEquals(Color.Black, own.incomingBubble)
    }

    /** Android 11 and older have no palette of their own. */
    @Test @Config(sdk = [30]) fun olderPhonesKeepTheAppsColors() {
        for (mode in WhatsYapThemeMode.entries)
            assertEquals(roles(whatsyapColorScheme(mode)), roles(shown(mode).first))
        assertEquals(Color.Black, shown(WhatsYapThemeMode.AMOLED).first.surface)
    }
}
