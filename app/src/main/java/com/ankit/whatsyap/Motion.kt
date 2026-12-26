package com.ankit.whatsyap

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

// Compose animates these with springs of its own unless told otherwise. Here they take the theme's, which are Material 3
// Expressive: "spatial" for whatever moves or changes size, "effects" for fades and colors. "fast" is for small parts such
// as buttons, "default" for what moves a part of the screen. Whole pages are in PageMotion.kt, scrolling is in ChatScroll.kt.

/** A row that comes, goes or moves in a list. */
@Composable
internal fun LazyItemScope.movingRow(): Modifier = MaterialTheme.motionScheme.let {
    Modifier.animateItem(it.defaultEffectsSpec(), it.defaultSpatialSpec(), it.fastEffectsSpec())
}

@Composable
internal fun LazyGridItemScope.movingCell(): Modifier = MaterialTheme.motionScheme.let {
    Modifier.animateItem(it.defaultEffectsSpec(), it.defaultSpatialSpec(), it.fastEffectsSpec())
}

/** Something that opens between other things and pushes them aside, and closes again with [fold]. */
@Composable
internal fun unfold(): EnterTransition = MaterialTheme.motionScheme.let {
    expandVertically(it.defaultSpatialSpec()) + fadeIn(it.defaultEffectsSpec())
}

@Composable
internal fun fold(): ExitTransition = MaterialTheme.motionScheme.let {
    shrinkVertically(it.defaultSpatialSpec()) + fadeOut(it.fastEffectsSpec())
}

/** The same as in Material's own SnackbarHost. */
@Composable
internal fun snackbarIn(): EnterTransition = MaterialTheme.motionScheme.let {
    scaleIn(it.fastSpatialSpec(), .8f) + fadeIn(it.fastEffectsSpec())
}

@Composable
internal fun snackbarOut(): ExitTransition = MaterialTheme.motionScheme.let {
    scaleOut(it.fastSpatialSpec(), .8f) + fadeOut(it.fastEffectsSpec())
}

/** Fades in what has just taken the place of something else, so a bar never jumps into view. */
@Composable
internal fun Modifier.arriving(): Modifier {
    val shown = remember { Animatable(0f) }
    val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    LaunchedEffect(Unit) { shown.animateTo(1f, fade) }
    return graphicsLayer { alpha = shown.value }
}

/** True from the first time something [other] was shown in this place, so the usual content only fades in when it returns. */
@Composable
internal fun rememberReplaced(other: Boolean): Boolean {
    var replaced by remember { mutableStateOf(false) }
    if (other) SideEffect { replaced = true }
    return replaced
}
