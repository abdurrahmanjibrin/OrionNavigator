package com.orion.app.ui.motion

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import androidx.core.widget.NestedScrollView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs

/**
 * LiquidGlassSheetController — Apple Maps-style draggable, interruptible bottom sheet.
 *
 * Implements core principles from apple-design/SKILL.md:
 * - 1:1 direct manipulation respecting grab offset
 * - Interruptible live SpringAnimation (re-targets from current presentation translationY)
 * - Momentum projection: current + (v / 1000) * d / (1 - d), d = 0.998
 * - Velocity handoff into SpringAnimation (damping 0.8 on flick, 1.0 on gentle settle)
 * - Progressive rubber-banding past PEEK / EXPANDED bounds
 * - Depth scaling, dimming, and RenderEffect backdrop blur (API 31+) on the hero stage
 */
class LiquidGlassSheetController(
    private val sheetView: View,
    private val handleView: View,
    private val scrollView: NestedScrollView?,
    private val backgroundStage: View? = null,
    private val backgroundDimScrim: View? = null,
    private val peekHeightPx: Float,
    private val halfRatio: Float = 0.52f,
    private val expandedTopMarginPx: Float = 48f
) {

    enum class Detent { PEEK, HALF, EXPANDED }

    private var containerHeight = 0f
    private var expandedY = 0f
    private var halfY = 0f
    private var peekY = 0f

    private var currentDetent = Detent.HALF
    private var springAnim: SpringAnimation? = null
    private var velocityTracker: VelocityTracker? = null

    private var downRawY = 0f
    private var downTranslationY = 0f
    private var isDragging = false
    private val touchSlop = ViewConfiguration.get(sheetView.context).scaledTouchSlop

    init {
        setupLayout()
        setupTouch()
    }

    private fun setupLayout() {
        sheetView.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val parentHeight = (sheetView.parent as? View)?.height?.toFloat() ?: 0f
            val sheetHeight = (bottom - top).toFloat()
            if (parentHeight <= 0f || sheetHeight <= 0f) return@addOnLayoutChangeListener

            val changed = containerHeight != parentHeight
            containerHeight = parentHeight
            expandedY = expandedTopMarginPx
            halfY = (parentHeight * (1f - halfRatio)).coerceAtLeast(expandedY)
            peekY = (parentHeight - peekHeightPx).coerceAtLeast(halfY)

            if (changed) {
                val targetY = detentToY(currentDetent)
                sheetView.translationY = targetY
                updateDepthAndBlur(targetY)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouch() {
        // Tapping the grabber pill cycles detents cleanly
        handleView.setOnClickListener {
            val next = when (currentDetent) {
                Detent.PEEK -> Detent.HALF
                Detent.HALF -> Detent.EXPANDED
                Detent.EXPANDED -> Detent.PEEK
            }
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            snapTo(next, velocityY = 0f, isMomentumFlick = false)
        }

        val dragListener = View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Interrupt any active spring immediately from live presentation value
                    springAnim?.cancel()
                    downRawY = event.rawY
                    downTranslationY = sheetView.translationY
                    isDragging = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    val dy = event.rawY - downRawY
                    if (!isDragging && abs(dy) > touchSlop) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val rawTarget = downTranslationY + dy
                        val clamped = applyRubberBand(rawTarget)
                        sheetView.translationY = clamped
                        updateDepthAndBlur(clamped)
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDragging) {
                        velocityTracker?.addMovement(event)
                        velocityTracker?.computeCurrentVelocity(1000)
                        val vY = velocityTracker?.yVelocity ?: 0f
                        velocityTracker?.recycle()
                        velocityTracker = null

                        // §6 Momentum projection (Apple exponential decay)
                        val projectedY = sheetView.translationY + project(vY)
                        val targetDetent = nearestDetent(projectedY)
                        val hasMomentum = abs(vY) > 350f
                        if (targetDetent != currentDetent) {
                            sheetView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        }
                        snapTo(targetDetent, velocityY = vY, isMomentumFlick = hasMomentum)
                        isDragging = false
                        true
                    } else {
                        velocityTracker?.recycle()
                        velocityTracker = null
                        false
                    }
                }
                else -> false
            }
        }

        handleView.setOnTouchListener(dragListener)

        // Allow dragging down from the top of the sheet's scroll view when scrolled to top
        scrollView?.setOnTouchListener { sv, event ->
            val atTop = sv.scrollY <= 0
            if (atTop || isDragging) {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    dragListener.onTouch(sv, event)
                    false
                } else {
                    dragListener.onTouch(sv, event)
                }
            } else {
                false
            }
        }
    }

    fun snapTo(detent: Detent, velocityY: Float = 0f, isMomentumFlick: Boolean = false) {
        currentDetent = detent
        if (containerHeight <= 0f) return
        val targetY = detentToY(detent)

        if (!ValueAnimator.areAnimatorsEnabled()) {
            sheetView.translationY = targetY
            updateDepthAndBlur(targetY)
            return
        }

        springAnim?.cancel()
        val anim = SpringAnimation(sheetView, DynamicAnimation.TRANSLATION_Y, targetY).apply {
            spring = SpringForce(targetY).apply {
                dampingRatio = if (isMomentumFlick) {
                    FluidMotion.DAMPING_MOMENTUM
                } else {
                    FluidMotion.DAMPING_CRITICALLY_DAMPED
                }
                stiffness = FluidMotion.STIFFNESS_DEFAULT
            }
            if (velocityY != 0f) {
                setStartVelocity(velocityY)
            }
            addUpdateListener { _, value, _ ->
                updateDepthAndBlur(value)
            }
        }
        springAnim = anim
        anim.start()
    }

    private fun detentToY(detent: Detent): Float = when (detent) {
        Detent.PEEK -> peekY
        Detent.HALF -> halfY
        Detent.EXPANDED -> expandedY
    }

    private fun nearestDetent(projectedY: Float): Detent {
        val dPeek = abs(projectedY - peekY)
        val dHalf = abs(projectedY - halfY)
        val dExp = abs(projectedY - expandedY)
        return when {
            dExp <= dHalf && dExp <= dPeek -> Detent.EXPANDED
            dHalf <= dPeek -> Detent.HALF
            else -> Detent.PEEK
        }
    }

    /**
     * Apple's exact exponential-decay momentum projection:
     * (initialVelocity / 1000) * decelerationRate / (1 - decelerationRate)
     */
    private fun project(initialVelocityPxPerSec: Float, decelerationRate: Float = 0.998f): Float {
        return (initialVelocityPxPerSec / 1000f) * decelerationRate / (1f - decelerationRate)
    }

    /**
     * Apple's progressive rubber-banding past EXPANDED (top) or PEEK (bottom).
     */
    private fun applyRubberBand(rawY: Float): Float {
        val dim = (containerHeight * 0.35f).coerceAtLeast(240f)
        return when {
            rawY < expandedY -> {
                val overshoot = rawY - expandedY // negative
                expandedY + (overshoot * dim * 0.55f) / (dim + 0.55f * abs(overshoot))
            }
            rawY > peekY -> {
                val overshoot = rawY - peekY // positive
                peekY + (overshoot * dim * 0.55f) / (dim + 0.55f * abs(overshoot))
            }
            else -> rawY
        }
    }

    private fun updateDepthAndBlur(currentY: Float) {
        val span = (peekY - expandedY).coerceAtLeast(1f)
        // 0f at PEEK, 1f at EXPANDED
        val progress = ((peekY - currentY) / span).coerceIn(0f, 1f)

        // Subtle background depth push-back (§12: Dim to focus)
        backgroundStage?.let { stage ->
            val scale = 1f - (0.04f * progress)
            stage.scaleX = scale
            stage.scaleY = scale
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ValueAnimator.areAnimatorsEnabled()) {
                val blurRadius = (progress * 18f)
                if (blurRadius > 0.5f) {
                    stage.setRenderEffect(
                        RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP)
                    )
                } else {
                    stage.setRenderEffect(null)
                }
            }
        }
        backgroundDimScrim?.alpha = progress * 0.28f
    }
}

