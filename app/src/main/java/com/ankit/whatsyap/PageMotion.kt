package com.ankit.whatsyap

import androidx.compose.animation.*
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

// Material 3's own page transitions, with its values. Opening and closing a page is "forward and backward": a short slide
// with a quick fade. A back swipe follows Android's predictive back for full-screen pages: the page shrinks, and the
// one below takes its place with a fade. https://developer.android.com/design/ui/mobile/guides/patterns/predictive-back

private val PAGE_SLIDE = 30.dp

/** The size of a page that is swiped away, and of the one that comes back, at the far end of the swipe. */
internal const val LEAVING_SCALE = .9f
internal const val ENTERING_SCALE = 1.1f

/** How far into a fade the old page is gone and the new one starts to show, so the two never mix. */
internal const val SWAP_AT = .35f

/** Material's medium duration. A swipe that is let go takes the rest of it. */
internal const val SWAP_MS = 300

/** The system's own easing for a back swipe. */
internal val swipeEasing = CubicBezierEasing(.1f, .1f, 0f, 1f)

internal class PageMotion(val push: ContentTransform, val pop: ContentTransform, val swipe: ContentTransform)

@Composable
internal fun rememberPageMotion(): PageMotion {
    val forward = with(LocalDensity.current) { PAGE_SLIDE.roundToPx() } * if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    return remember(forward) {
        // Expressive's slow spatial spring, its choice for whole pages. The scheme's own copy has no threshold, so it would
        // go on for twice as long after the page has stopped, and a page takes no taps until then.
        val slide = spring(dampingRatio = .8f, stiffness = 200f, visibilityThreshold = IntOffset.VisibilityThreshold)
        val fades = MotionScheme.expressive()
        fun move(by: Int) = slideInHorizontally(slide) { by } + fadeIn(fades.defaultEffectsSpec()) togetherWith
            slideOutHorizontally(slide) { -by } + fadeOut(fades.fastEffectsSpec())
        val gone = (SWAP_MS * SWAP_AT).toInt()
        PageMotion(
            push = move(forward),
            pop = move(-forward),
            // Navigation moves through this with the finger, so the fades are steady.
            swipe = scaleIn(tween(SWAP_MS, easing = swipeEasing), ENTERING_SCALE) + fadeIn(tween(SWAP_MS - gone, gone, LinearEasing)) togetherWith
                scaleOut(tween(SWAP_MS, easing = swipeEasing), LEAVING_SCALE) + fadeOut(tween(gone, easing = LinearEasing)),
        )
    }
}
