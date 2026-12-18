package com.orion.app.ui.motion

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orion.app.R

/**
 * FluidMotion — Apple-inspired physical motion & tactile feedback for Android.
 *
 * Principles:
 * 1. Response on pointer-down (ACTION_DOWN), not release — zero perceived latency.
 * 2. Interruptible springs that always animate from the live presentation value.
 * 3. Critically damped (dampingRatio = 1.0f) by default; under-damped (~0.8f) only
 *    for momentum/flick-driven gestures.
 * 4. Respects system reduced-motion (`ValueAnimator.areAnimatorsEnabled()`).
 */
object FluidMotion {

    const val DAMPING_CRITICALLY_DAMPED = 1.0f
    const val DAMPING_MOMENTUM = 0.8f
    const val STIFFNESS_SNAPPY = 460f
    const val STIFFNESS_DEFAULT = 380f
    const val STIFFNESS_GENTLE = 260f

    private fun isReducedMotion(): Boolean = !ValueAnimator.areAnimatorsEnabled()

    /**
     * Attaches instant pointer-down scale feedback + synchronized haptic tap
     * using interruptible SpringAnimations on scaleX/scaleY.
     * Does NOT consume click events; preserves TalkBack and View.OnClickListener.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attachPressSpring(
        view: View,
        pressedScale: Float = 0.965f,
        withHaptic: Boolean = true
    ) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (withHaptic) {
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    animateScale(v, pressedScale, STIFFNESS_SNAPPY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    animateScale(v, 1.0f, STIFFNESS_DEFAULT)
                }
            }
            // Return false so normal click, ripple, and accessibility listeners still fire.
            false
        }
    }

    /**
     * Recursively attaches press springs to clickable MaterialCardViews and Buttons
     * inside a root view hierarchy (opt-out safe, skips already-wired views).
     */
    fun attachInteractiveSpringsIn(root: View) {
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                attachInteractiveSpringsIn(root.getChildAt(i))
            }
        }
        val isButtonOrCard = root.isClickable && (
            root is com.google.android.material.card.MaterialCardView ||
            root is android.widget.Button ||
            root is android.widget.ImageButton ||
            root is com.google.android.material.floatingactionbutton.FloatingActionButton
        )
        if (isButtonOrCard && root.getTag(R.id.tag_fluid_motion_wired) == null) {
            root.setTag(R.id.tag_fluid_motion_wired, true)
            attachPressSpring(root)
        }
    }

    /**
     * Interruptibly animates scaleX and scaleY to [targetScale] from the current
     * live presentation value.
     */
    fun animateScale(
        view: View,
        targetScale: Float,
        stiffness: Float = STIFFNESS_DEFAULT,
        dampingRatio: Float = DAMPING_CRITICALLY_DAMPED
    ) {
        if (isReducedMotion()) {
            view.scaleX = targetScale
            view.scaleY = targetScale
            return
        }
        springProperty(view, DynamicAnimation.SCALE_X, targetScale, dampingRatio, stiffness)
        springProperty(view, DynamicAnimation.SCALE_Y, targetScale, dampingRatio, stiffness)
    }

    /**
     * Interruptibly animates a view property with spring physics.
     */
    fun springProperty(
        view: View,
        property: DynamicAnimation.ViewProperty,
        finalPosition: Float,
        dampingRatio: Float = DAMPING_CRITICALLY_DAMPED,
        stiffness: Float = STIFFNESS_DEFAULT,
        startVelocity: Float? = null
    ): SpringAnimation? {
        if (isReducedMotion()) {
            property.setValue(view, finalPosition)
            return null
        }
        val tagKey = when (property) {
            DynamicAnimation.SCALE_X -> R.id.tag_spring_scale_x
            DynamicAnimation.SCALE_Y -> R.id.tag_spring_scale_y
            DynamicAnimation.TRANSLATION_Y -> R.id.tag_spring_translation_y
            DynamicAnimation.TRANSLATION_X -> R.id.tag_spring_translation_x
            DynamicAnimation.ROTATION -> R.id.tag_spring_rotation
            DynamicAnimation.ALPHA -> R.id.tag_spring_alpha
            else -> R.id.tag_spring_generic
        }

        val existing = view.getTag(tagKey) as? SpringAnimation
        val anim = existing ?: SpringAnimation(view, property).also {
            view.setTag(tagKey, it)
        }
        val force = anim.spring ?: SpringForce().also { anim.spring = it }
        force.dampingRatio = dampingRatio
        force.stiffness = stiffness
        force.finalPosition = finalPosition
        if (startVelocity != null) {
            anim.setStartVelocity(startVelocity)
        }
        anim.animateToFinalPosition(finalPosition)
        return anim
    }

    /**
     * Staggers a list of views into place with a calm, critically damped upward spring.
     * Under reduced motion, views appear immediately with zero translation.
     */
    fun staggerEnter(views: List<View>, delayStepMs: Long = 45L, offsetDp: Float = 18f) {
        if (isReducedMotion()) {
            views.forEach {
                it.alpha = 1f
                it.translationY = 0f
            }
            return
        }
        val density = views.firstOrNull()?.resources?.displayMetrics?.density ?: 2f
        val offsetPx = offsetDp * density
        views.forEachIndexed { index, view ->
            view.alpha = 0f
            view.translationY = offsetPx
            view.postDelayed({
                springProperty(view, DynamicAnimation.ALPHA, 1f, DAMPING_CRITICALLY_DAMPED, STIFFNESS_GENTLE)
                springProperty(view, DynamicAnimation.TRANSLATION_Y, 0f, DAMPING_CRITICALLY_DAMPED, STIFFNESS_DEFAULT)
            }, index * delayStepMs)
        }
    }

    /**
     * Smoothly rotates a compass needle or directional indicator using a spring,
     * handling 360->0 wrap-around so it always takes the shortest angular path.
     */
    fun springRotationShortestPath(
        view: View,
        targetDegrees: Float,
        dampingRatio: Float = DAMPING_MOMENTUM,
        stiffness: Float = STIFFNESS_GENTLE
    ) {
        val current = view.rotation
        var delta = ((targetDegrees - current) % 360f + 540f) % 360f - 180f
        if (delta == -180f) delta = 180f
        val unwrappedTarget = current + delta

        if (isReducedMotion()) {
            view.rotation = unwrappedTarget
            return
        }
        springProperty(view, DynamicAnimation.ROTATION, unwrappedTarget, dampingRatio, stiffness)
    }

    /**
     * Fires a causal haptic confirmation (e.g., navigation start, safe zone saved).
     */
    fun performConfirmHaptic(view: View) {
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(constant)
    }

    /**
     * Fires a causal haptic warning/reject (e.g., error, stop).
     */
    fun performRejectHaptic(view: View) {
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(constant)
    }
}

