package com.ankit.whatsyap

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Diversity3
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.unit.Dp
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath

/** What the generated placeholder shows on top of its pattern. */
enum class AvatarPlaceholderGlyph { PERSON, GROUP, COMMUNITY, PHONE_NUMBER }

/**
 * A picture for a chat that has none. Each chat gets its own pattern, made from two Material 3
 * Expressive shapes, picked, placed, turned and coloured from its ID, so the same chat always looks
 * the same and two chats rarely match. Colours come from the theme, so it follows dynamic colour
 * and dark mode. A person, group or dial-pad sign sits on top so the kind of chat stays clear.
 *
 * Drawn on the phone only; nothing is fetched.
 */
@Composable
fun GeneratedAvatarPlaceholder(
    seedKey: String,
    glyph: AvatarPlaceholderGlyph,
    size: Dp,
    modifier: Modifier = Modifier,
    /**
     * A person's own colour scheme (a group sender's): the picture then takes that scheme's primary
     * colours, so it matches their bubble. Null uses the app's theme.
     */
    personalScheme: ColorScheme? = null,
) {
    val scheme = personalScheme ?: MaterialTheme.colorScheme
    val personal = personalScheme != null
    val spec = remember(seedKey, scheme, personal) { placeholderSpec(seedKey, scheme, personal) }
    Box(
        modifier = modifier
            .size(size)
            .background(spec.background)
            .drawWithCache {
                val dim = this.size.minDimension
                val big = spec.big.toComposePath(dim)
                val small = spec.small.toComposePath(dim)
                onDrawBehind {
                    drawPath(big, spec.bigColor)
                    drawPath(small, spec.smallColor)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        when (glyph) {
            // A big silhouette whose shoulders run off the bottom edge.
            AvatarPlaceholderGlyph.PERSON -> Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = null,
                tint = spec.glyph,
                modifier = Modifier
                    .requiredSize(size * 1.2f)
                    .offset(y = size * 0.12f)
            )
            AvatarPlaceholderGlyph.GROUP -> Icon(
                imageVector = Icons.Rounded.Groups,
                contentDescription = null,
                tint = spec.glyph,
                modifier = Modifier
                    .requiredSize(size * 0.92f)
                    .offset(y = size * 0.14f)
            )
            AvatarPlaceholderGlyph.COMMUNITY -> Icon(
                imageVector = Icons.Rounded.Diversity3,
                contentDescription = null,
                tint = spec.glyph,
                modifier = Modifier.size(size * 0.54f)
            )
            AvatarPlaceholderGlyph.PHONE_NUMBER -> Icon(
                imageVector = Icons.Rounded.Dialpad,
                contentDescription = null,
                tint = spec.glyph,
                modifier = Modifier.size(size * 0.46f)
            )
        }
    }
}

/** One shape of the pattern, in fractions of the avatar's side. */
@Immutable
private class PlacedShape(
    val polygon: RoundedPolygon,
    val scale: Float,
    val centerX: Float,
    val centerY: Float,
    val rotationDeg: Float
) {
    fun toComposePath(side: Float): Path {
        val path = polygon.toPath()
        val matrix = android.graphics.Matrix().apply {
            // MaterialShapes sit in a 0..1 box: centre it, size it, turn it, then place it.
            setTranslate(-0.5f, -0.5f)
            postScale(scale * side, scale * side)
            postRotate(rotationDeg)
            postTranslate(centerX * side, centerY * side)
        }
        path.transform(matrix)
        return path.asComposePath()
    }
}

@Immutable
private class PlaceholderSpec(
    val background: Color,
    val bigColor: Color,
    val smallColor: Color,
    val glyph: Color,
    val big: PlacedShape,
    val small: PlacedShape
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val placeholderShapes: List<RoundedPolygon> by lazy {
    listOf(
        MaterialShapes.Cookie4Sided,
        MaterialShapes.Cookie6Sided,
        MaterialShapes.Cookie9Sided,
        MaterialShapes.Sunny,
        MaterialShapes.Clover4Leaf,
        MaterialShapes.Clover8Leaf,
        MaterialShapes.Flower,
        MaterialShapes.SoftBurst,
        MaterialShapes.Puffy,
        MaterialShapes.Gem,
        MaterialShapes.Pentagon,
        MaterialShapes.Pill,
        MaterialShapes.Arch,
        MaterialShapes.Oval
    )
}

private fun placeholderSpec(seedKey: String, scheme: ColorScheme, personal: Boolean = false): PlaceholderSpec {
    val rng = SeededRandom(stableSeed(seedKey))
    // The "fixed" roles stay bright in light and dark mode alike, so placeholders don't sink into
    // a dark list. Each family: light tone, deeper tone, and the ink that reads on both.
    // A person's own scheme (a group sender) uses the dynamic container roles instead, like their
    // bubble: primaryContainer behind, a secondary or tertiary container shape, onPrimaryContainer ink.
    val families = if (personal) listOf(
        Triple(scheme.primaryContainer, scheme.primaryContainer, scheme.onPrimaryContainer),
        Triple(scheme.secondaryContainer, scheme.secondaryContainer, scheme.onSecondaryContainer),
        Triple(scheme.tertiaryContainer, scheme.tertiaryContainer, scheme.onTertiaryContainer)
    ) else listOf(
        Triple(scheme.primaryFixed, scheme.primaryFixedDim, scheme.onPrimaryFixedVariant),
        Triple(scheme.secondaryFixed, scheme.secondaryFixedDim, scheme.onSecondaryFixedVariant),
        Triple(scheme.tertiaryFixed, scheme.tertiaryFixedDim, scheme.onTertiaryFixedVariant)
    )
    // Always drawn, so the rest of the pattern is the same whichever colours it takes.
    val drawnMain = rng.nextInt(families.size)
    // A personal scheme leads with its primary colours, so the picture matches the person's bubble.
    val main = if (personal) 0 else drawnMain
    val other = (main + 1 + rng.nextInt(families.size - 1)) % families.size
    val (light, _, ink) = families[main]

    // The big shape leans into one corner; the small one sits across from it.
    val cornerX = if (rng.nextBoolean()) 0.18f else 0.82f
    val cornerY = if (rng.nextBoolean()) 0.2f else 0.8f
    val bigIndex = rng.nextInt(placeholderShapes.size)
    var smallIndex = rng.nextInt(placeholderShapes.size - 1)
    if (smallIndex >= bigIndex) smallIndex++
    val big = PlacedShape(
        polygon = placeholderShapes[bigIndex],
        scale = 0.95f + rng.nextFloat() * 0.3f,
        centerX = cornerX + (rng.nextFloat() - 0.5f) * 0.16f,
        centerY = cornerY + (rng.nextFloat() - 0.5f) * 0.16f,
        rotationDeg = rng.nextFloat() * 360f
    )
    val small = PlacedShape(
        polygon = placeholderShapes[smallIndex],
        scale = 0.34f + rng.nextFloat() * 0.16f,
        centerX = 1f - cornerX + (rng.nextFloat() - 0.5f) * 0.12f,
        centerY = 1f - cornerY + (rng.nextFloat() - 0.5f) * 0.12f,
        rotationDeg = rng.nextFloat() * 360f
    )
    return PlaceholderSpec(
        background = light,
        bigColor = families[other].second,
        smallColor = ink.copy(alpha = 0.22f),
        glyph = ink,
        big = big,
        small = small
    )
}

/**
 * The same number for the same chat on every launch and every phone (FNV-1a over the user part of
 * the ID, so a person looks the same in a group as in their own chat).
 */
private fun stableSeed(key: String): Long {
    val user = key.substringBefore("@").substringBefore(":").ifBlank { key }
    var hash = 0xcbf29ce484222325uL.toLong()
    for (ch in user) {
        hash = hash xor ch.code.toLong()
        hash *= 0x100000001b3L
    }
    return hash
}

/** A tiny fixed random sequence (SplitMix64), so the pattern never changes between versions. */
private class SeededRandom(seed: Long) {
    private var state = seed

    private fun next(): Long {
        state += -0x61c8864680b583ebL
        var z = state
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    fun nextInt(bound: Int): Int = ((next() ushr 1) % bound).toInt()
    fun nextBoolean(): Boolean = next() < 0
    fun nextFloat(): Float = (next() ushr 40).toFloat() / (1L shl 24).toFloat()
}
