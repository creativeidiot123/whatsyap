package com.ankit.whatsyap

import androidx.compose.animation.*
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.PathEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt

// WhatsYapMotion.push/pop for a phone. Keep both panes mounted when the inbox is beside the chat.
@Composable
internal fun ThreadTransition(wide: Boolean, target: ThreadKey?, content: @Composable (ThreadKey?) -> Unit) {
    if (wide) {
        content(target)
        return
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val emphasized = remember {
        PathEasing(Path().apply {
            moveTo(0f, 0f)
            cubicTo(.05f, 0f, .133333f, .06f, .166666f, .4f)
            cubicTo(.208333f, .82f, .25f, 1f, 1f, 1f)
        })
    }
    AnimatedContent(target, transitionSpec = {
        val offset: (Int) -> Int = { width -> (width * (if (rtl) -.1f else .1f)).roundToInt() }
        val slide = tween<androidx.compose.ui.unit.IntOffset>(450, easing = emphasized)
        if (targetState == null) {
            (slideInHorizontally(slide) { -offset(it) } togetherWith
                (slideOutHorizontally(slide, offset) + fadeOut(tween(90, 35, LinearEasing))))
                .apply { targetContentZIndex = -1f }
        } else {
            (slideInHorizontally(slide, offset) + fadeIn(tween(90, 50, LinearEasing))) togetherWith
                slideOutHorizontally(slide) { -offset(it) }
        }
    }, label = "inbox_chat") { key ->
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer)) { content(key) }
    }
}
