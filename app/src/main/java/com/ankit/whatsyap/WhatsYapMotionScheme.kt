package com.ankit.whatsyap

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material3.MotionScheme

/**
 * WhatsYap's motion: calm and quick, never bouncy.
 *
 * Same speeds as Material's standard scheme, but moves and shape changes are critically damped,
 * so they glide straight onto their target and stop, with no overshoot or wobble. Fades and color
 * changes come straight from the standard scheme, which never overshoots anyway.
 */
object WhatsYapMotionScheme : MotionScheme {

    private val standard = MotionScheme.standard()

    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 1400f)

    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 700f)

    override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 300f)

    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = standard.fastEffectsSpec()

    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = standard.defaultEffectsSpec()

    override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = standard.slowEffectsSpec()
}
