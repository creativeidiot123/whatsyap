@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.graphics.shapes.toPath

fun Modifier.horizontalScrollEdgeFade(state: androidx.compose.foundation.ScrollState, fade: Dp = 24.dp): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val towardStart = state.canScrollBackward
            val towardEnd = state.canScrollForward
            if (!towardStart && !towardEnd) return@drawWithContent
            val width = fade.toPx().coerceAtMost(size.width / 3f)
            val rtl = layoutDirection == LayoutDirection.Rtl
            val fadeLeft = if (rtl) towardEnd else towardStart
            val fadeRight = if (rtl) towardStart else towardEnd
            if (fadeLeft) {
                drawRect(
                    brush = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = width),
                    size = androidx.compose.ui.geometry.Size(width, size.height),
                    blendMode = BlendMode.DstIn
                )
            }
            if (fadeRight) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(Color.Black, Color.Transparent),
                        startX = size.width - width,
                        endX = size.width
                    ),
                    topLeft = androidx.compose.ui.geometry.Offset(size.width - width, 0f),
                    size = androidx.compose.ui.geometry.Size(width, size.height),
                    blendMode = BlendMode.DstIn
                )
            }

        }

/**
 * Soft faded gradient glow + tapered edge accent along the row's start edge (left, or right in
 * RTL) marking which account a chat belongs to in the unified inbox. Drawn behind row content so
 * it takes no layout space and conforms to the row's rounded shape clip.
 */
fun Modifier.accountEdgeStripe(
    color: Color,
    thickness: Dp = 3.dp,
    glowWidth: Dp = 44.dp
): Modifier = drawBehind {
    val isRtl = layoutDirection == LayoutDirection.Rtl
    val fadeW = glowWidth.toPx().coerceAtMost(size.width * 0.28f)
    if (fadeW > 0f) {
        val glowBrush = Brush.horizontalGradient(
            colorStops = arrayOf(
                0.0f to color.copy(alpha = 0.22f),
                0.38f to color.copy(alpha = 0.08f),
                1.0f to Color.Transparent
            ),
            startX = if (isRtl) size.width else 0f,
            endX = if (isRtl) size.width - fadeW else fadeW
        )
        drawRect(
            brush = glowBrush,
            topLeft = Offset(if (isRtl) size.width - fadeW else 0f, 0f),
            size = Size(fadeW, size.height)
        )
    }

    val barW = thickness.toPx()
    val barH = size.height * 0.64f
    val barTop = (size.height - barH) / 2f
    val barX = if (isRtl) size.width - barW else 0f
    val barBrush = Brush.verticalGradient(
        colorStops = arrayOf(
            0.0f to color.copy(alpha = 0.0f),
            0.22f to color.copy(alpha = 0.82f),
            0.78f to color.copy(alpha = 0.82f),
            1.0f to color.copy(alpha = 0.0f)
        ),
        startY = barTop,
        endY = barTop + barH
    )
    drawRoundRect(
        brush = barBrush,
        topLeft = Offset(barX, barTop),
        size = Size(barW, barH),
        cornerRadius = CornerRadius(barW / 2f, barW / 2f)
    )
}

internal fun clampMorphProgress(progress: Float): Float = progress.coerceIn(0f, 1f)

/**
 * Compose [Shape] backed by `androidx.graphics.shapes.Morph` for smooth M3 Expressive
 * polygon morphing (normalized `[0..1]` MaterialShapes coordinates scaled to layout bounds).
 */
class MorphPolygonShape(
    private val morph: androidx.graphics.shapes.Morph,
    private val progress: Float
) : Shape {
    private val matrix = android.graphics.Matrix()

    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density
    ): androidx.compose.ui.graphics.Outline {
        val androidPath = morph.toPath(progress = clampMorphProgress(progress))
        matrix.reset()
        matrix.setScale(size.width, size.height)
        androidPath.transform(matrix)
        return androidx.compose.ui.graphics.Outline.Generic(
            androidx.compose.ui.graphics.Path().apply {
                addPath(androidPath.asComposePath())
            }
        )
    }
}

private val morphCache = java.util.concurrent.ConcurrentHashMap<
    Pair<androidx.graphics.shapes.RoundedPolygon, androidx.graphics.shapes.RoundedPolygon>,
    androidx.graphics.shapes.Morph
    >()

/**
 * Building a [androidx.graphics.shapes.Morph] matches up the two outlines, which is slow. Every
 * chat row has one, so a fresh one per row made each row that scrolled into view cost more.
 * A morph only depends on its two shapes, so one is built per pair and shared.
 *
 * Pass shapes that live as long as the app (the MaterialShapes ones): each new shape object is a
 * new entry here, and entries are never removed.
 */
internal fun sharedMorph(
    start: androidx.graphics.shapes.RoundedPolygon,
    end: androidx.graphics.shapes.RoundedPolygon
): androidx.graphics.shapes.Morph =
    morphCache.getOrPut(start to end) { androidx.graphics.shapes.Morph(start, end) }

/** A shape between [start] and [end]. Pass fixed shapes (MaterialShapes); see [sharedMorph]. */
@Composable
fun rememberExpressiveMorphShape(
    start: androidx.graphics.shapes.RoundedPolygon,
    end: androidx.graphics.shapes.RoundedPolygon,
    progress: Float
): Shape {
    val morph = remember(start, end) { sharedMorph(start, end) }
    val clamped = clampMorphProgress(progress)
    return remember(morph, clamped) { MorphPolygonShape(morph, clamped) }
}

/**
 * What kind of chat an avatar stands for. Each kind rests in its own Material 3 Expressive shape,
 * so the list reads at a glance: people are circles, groups rounded squares, unread chats a wavy
 * cookie, unknown numbers a pentagon and saved contacts without a picture a soft four-sided cookie.
 */
enum class ChatAvatarKind { CONTACT, GROUP, UNREAD, UNREAD_GROUP, UNKNOWN_NUMBER, NO_PHOTO }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun ChatAvatarKind.restPolygon(): androidx.graphics.shapes.RoundedPolygon = when (this) {
    ChatAvatarKind.CONTACT -> MaterialShapes.Circle
    ChatAvatarKind.GROUP -> MaterialShapes.Square
    ChatAvatarKind.UNREAD -> MaterialShapes.Cookie12Sided
    ChatAvatarKind.UNREAD_GROUP -> MaterialShapes.Cookie6Sided
    ChatAvatarKind.UNKNOWN_NUMBER -> MaterialShapes.Pentagon
    ChatAvatarKind.NO_PHOTO -> MaterialShapes.Cookie4Sided
}

/** A chat-list avatar's shape: its kind's resting shape, morphing to a cookie while selected. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun rememberChatAvatarShape(selected: Boolean, kind: ChatAvatarKind): Shape {
    val progress by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "chat_avatar_selection_morph"
    )
    return rememberExpressiveMorphShape(
        start = kind.restPolygon(),
        end = MaterialShapes.Cookie9Sided,
        progress = progress
    )
}

@Composable
internal fun HomeHeaderButton(
    onClick: () -> Unit,
    contentDescription: String,
    highlighted: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    /** A tonal color pair of its own (Material 3 Expressive color variety); null = the default. */
    tone: Pair<Color, Color>? = null,
    icon: @Composable () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val container = tone?.first ?: if (highlighted) scheme.primaryContainer else scheme.surfaceContainerHighest
    val content = tone?.second ?: if (highlighted) scheme.onPrimaryContainer else scheme.onSurface
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (pressed) 14.dp else 24.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "home_header_button_corner"
    )
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(corner))
            .background(container)
            .combinedClickable(
                interactionSource = interaction,
                indication = ripple(),
                role = androidx.compose.ui.semantics.Role.Button,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
                onClick = onClick
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides content) { icon() }
    }
}


/**
 * The filter row above the chat list: your filters as one connected button group, any other
 * accounts' chips (unified inbox), then the Edit filters button. Every tap gives a light tick
 * that follows the phone's touch feedback setting, like the nav bar.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HomeFilterBar(
    segments: List<HomeFilterSegment>,
    reducedMotion: Boolean,
    onEditFilters: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    // The filters open the chat rows as a bare connected button group (no pill behind it).
    // They scroll sideways when they don't fit. The Edit filters button stays in sight.
    val filterScroll = rememberScrollState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 6.dp, end = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (segments.isNotEmpty()) {
            Box(Modifier.weight(1f, fill = false).horizontalScrollEdgeFade(filterScroll).horizontalScroll(filterScroll)
                .padding(start = 16.dp)) {
                HomeFilterButtonGroup(segments = segments, reducedMotion = reducedMotion)
            }
        } else Spacer(Modifier.width(8.dp))
        // Same height, tonal color and press shape-morph as the filter buttons beside it.
        FilledTonalIconButton(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                onEditFilters()
            },
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = stringResource(R.string.edit_filters),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/** One button in the filter group above the chat list. */
internal data class HomeFilterSegment(
    val key: String,
    val label: String,
    val checked: Boolean,
    val onClick: () -> Unit,
    /** Shown before the label. */
    val icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    /** Some chats in this filter have new messages: shows a small dot. */
    val hasNew: Boolean = false,
    /**
     * This filter's own container and content colors when selected; the container color also
     * tints its new-message dot (Material 3 Expressive variety). Defaults to primary.
     */
    val tone: Pair<Color, Color>? = null,
    val onLongClick: (() -> Unit)? = null,
    val onLongClickLabel: String? = null,
    val menu: (@Composable () -> Unit)? = null,
)

/**
 * The chat filters as a Material 3 Expressive connected button group: filled tonal buttons sit
 * 2 dp apart with small inner corners and fully round outer ends, and the selected one fills with
 * a strong color, shows a check and morphs into a full pill. Built from the library's ToggleButton
 * and its connected shapes, so press and select motion come from Material.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HomeFilterButtonGroup(segments: List<HomeFilterSegment>, reducedMotion: Boolean = false) {
    val filterTick = rememberToggleHaptic()
    val scheme = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        segments.forEachIndexed { index, segment ->
            key(segment.key) {
                val shapes = when {
                    segments.size == 1 -> ToggleButtonDefaults.shapesFor(40.dp)
                    index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    index == segments.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }
                val checkedBg = segment.tone?.first ?: scheme.primary
                val checkedFg = segment.tone?.second ?: scheme.onPrimary
                val innerContent: @Composable RowScope.() -> Unit = {
                    // The selected filter shows a check that slides in as the button widens.
                    AnimatedVisibility(
                        visible = segment.checked,
                        enter = if (reducedMotion) EnterTransition.None else
                            fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
                                androidx.compose.animation.expandHorizontally(MaterialTheme.motionScheme.fastSpatialSpec()),
                        exit = if (reducedMotion) ExitTransition.None else
                            fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                                androidx.compose.animation.shrinkHorizontally(MaterialTheme.motionScheme.fastSpatialSpec())
                    ) {
                        Row {
                            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                    }
                    if (segment.icon != null) Icon(segment.icon, null, Modifier.padding(end = 6.dp).size(20.dp),
                        tint = segment.tone?.first?.takeUnless { segment.checked } ?: LocalContentColor.current)
                    Text(
                        text = segment.label,
                        style = if (segment.checked) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 160.dp)
                    )
                    if (segment.hasNew) {
                        val newMessages = stringResource(R.string.home_filter_new_messages)
                        Spacer(modifier = Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                // On the selected button the dot takes the content color so it stays visible.
                                .background(if (segment.checked) checkedFg else checkedBg)
                                .semantics { contentDescription = newMessages }
                        )
                    }
                }
                Box {
                    if (segment.onLongClick != null) {
                        val pillShape = if (segment.checked) CircleShape else when {
                            segments.size == 1 -> CircleShape
                            index == 0 -> RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp, topEnd = 8.dp, bottomEnd = 8.dp)
                            index == segments.lastIndex -> RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 20.dp, bottomEnd = 20.dp)
                            else -> RoundedCornerShape(8.dp)
                        }
                        val bg = if (segment.checked) checkedBg else scheme.secondaryContainer
                        val fg = if (segment.checked) checkedFg else scheme.onSecondaryContainer
                        val interaction = remember { MutableInteractionSource() }
                        Row(
                            modifier = Modifier
                                // The touch height a ToggleButton reserves, so both kinds line up.
                                .minimumInteractiveComponentSize()
                                .heightIn(min = 40.dp)
                                .clip(pillShape)
                                .background(bg)
                                .semantics { selected = segment.checked }
                                .combinedClickable(
                                    interactionSource = interaction,
                                    indication = ripple(),
                                    onClick = {
                                        filterTick(!segment.checked)
                                        segment.onClick()
                                    },
                                    onLongClick = segment.onLongClick,
                                    onLongClickLabel = segment.onLongClickLabel,
                                )
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompositionLocalProvider(LocalContentColor provides fg) { innerContent() }
                        }
                    } else {
                        ToggleButton(
                            checked = segment.checked,
                            onCheckedChange = { checked ->
                                filterTick(checked)
                                segment.onClick()
                            },
                            shapes = shapes,
                            colors = ToggleButtonDefaults.colors(
                                // Unselected filters are filled tonal buttons; the selected one is strong.
                                containerColor = scheme.secondaryContainer,
                                contentColor = scheme.onSecondaryContainer,
                                checkedContainerColor = checkedBg,
                                checkedContentColor = checkedFg
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            // A picked filter can be tapped off again (back to all chats), so it keeps the
                            // toggle button's own on/off semantics rather than reading as a radio button.
                            modifier = Modifier.heightIn(min = 40.dp),
                            content = innerContent,
                        )
                    }
                    segment.menu?.invoke()
                }
            }
        }
    }
}
