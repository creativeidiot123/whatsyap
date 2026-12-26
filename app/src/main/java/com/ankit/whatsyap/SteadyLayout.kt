package com.ankit.whatsyap

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

/** Settings and other plain lists stop growing here, so a row doesn't stretch across a tablet. */
internal fun Modifier.readable(max: Dp = 640.dp) = fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max).fillMaxWidth()

/** A message takes the space a phone has, and at most a bit over half of a wide pane. */
internal fun bubbleMax(pane: Dp): Dp = maxOf(340.dp, minOf(pane * .6f, 520.dp)).coerceAtMost(pane)

internal fun Modifier.bubbleWidth() = layout { measurable, constraints ->
    val max = if (constraints.hasBoundedWidth) bubbleMax(constraints.maxWidth.toDp()).roundToPx() else 340.dp.roundToPx()
    val placed = measurable.measure(constraints.copy(minWidth = minOf(constraints.minWidth, max), maxWidth = max))
    layout(placed.width, placed.height) { placed.placeRelative(0, 0) }
}

/** Drawn over what follows without pushing it down, for a progress line that comes and goes. */
internal fun Modifier.noRoom() = zIndex(1f).layout { measurable, constraints ->
    val placed = measurable.measure(constraints)
    layout(placed.width, 0) { placed.placeRelative(0, 0) }
}

/** Shows [other] in the room [usual] had, so nothing below moves when one replaces the other. */
@Composable
internal fun InPlace(swap: Boolean, align: Alignment, other: @Composable () -> Unit, usual: @Composable () -> Unit) {
    var room by remember { mutableIntStateOf(0) }
    val replaced = rememberReplaced(swap)
    if (swap) Box(Modifier.arriving().fillMaxWidth().heightIn(min = with(LocalDensity.current) { room.toDp() }), contentAlignment = align) { other() }
    else Box((if (replaced) Modifier.arriving() else Modifier).fillMaxWidth().onSizeChanged { room = it.height }) { usual() }
}

/** The height of a home header without its big title: 52 dp of buttons and the space around them. */
private val HEADER_ROW = 68.dp

/** Like [InPlace] for a header whose big title folds away: takes the height the header would have right now. */
@OptIn(ExperimentalMaterial3Api::class)
internal fun Modifier.inPlaceOf(header: TopAppBarState) = layout { measurable, constraints ->
    val placed = measurable.measure(constraints.copy(minHeight = 0))
    // The limit is the title's height, and a huge number until the title has been measured once.
    val title = if (header.heightOffsetLimit == -Float.MAX_VALUE) 0f else header.heightOffset - header.heightOffsetLimit
    layout(placed.width, maxOf(placed.height, HEADER_ROW.roundToPx() + title.roundToInt())) { placed.placeRelative(0, 0) }
}

/**
 * The space around the messages. It glides open for the reactions instead of making the messages jump.
 * Until the list is [placed] it has its full size at once, so the messages show up in their place.
 */
@Composable
internal fun rememberMessageSpace(pinned: Boolean, reacting: Boolean, placed: Boolean): PaddingValues {
    val full = if (pinned) PINNED_BAR_SPACE else 18.dp
    val gliding = animateDpAsState(full, if (placed) MaterialTheme.motionScheme.defaultSpatialSpec() else snap(), label = "pinned")
    val top = rememberUpdatedState(if (placed) null else full).let { now -> remember { derivedStateOf { now.value ?: gliding.value } } }
    val bottom = animateDpAsState(if (reacting) 72.dp else 12.dp, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "reactions")
    // Read while measuring, so a frame of the movement doesn't recompose the conversation.
    return remember { MessageSpace(top, bottom) }
}

@Stable
private class MessageSpace(private val top: State<Dp>, private val bottom: State<Dp>) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection) = 0.dp
    override fun calculateRightPadding(layoutDirection: LayoutDirection) = 0.dp
    override fun calculateTopPadding() = top.value.coerceAtLeast(0.dp)
    override fun calculateBottomPadding() = bottom.value.coerceAtLeast(0.dp)
}

/** True once [place] has moved the list for the first loaded page, or a finger on the list has cancelled that move. */
@Composable
internal fun <T : Any> rememberPlaced(loaded: T?, place: suspend (T) -> Unit): Boolean {
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(loaded) {
        if (loaded != null) try { place(loaded) } finally { placed = true }
    }
    return placed
}

/** Invisible until the list stands where it should, so opening a chat never shows it jumping. */
@Composable
internal fun Modifier.showWhen(placed: Boolean): Modifier {
    val shown = animateFloatAsState(if (placed) 1f else 0f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "placed")
    return graphicsLayer { alpha = shown.value }
}
