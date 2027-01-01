package org.agentos.design

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.PathInterpolator

/**
 * A value that eases to its target from wherever it is, so a change midway turns around without a jump
 * and never blocks input. It lands at once while [view] is not on screen or animations are off (Reduce
 * Motion). [onFrame] draws the value; it must not lay out.
 */
internal class EasedValue(private val view: View, private val durationMs: Long, private val onFrame: (Float) -> Unit) {
    var value = 0f
        private set
    private var animator: ValueAnimator? = null

    fun moveTo(target: Float, animate: Boolean = true, onArrive: (() -> Unit)? = null) {
        animator?.cancel()
        animator = null
        if (value == target || !animate || !view.isAttachedToWindow || !view.isLaidOut || !ValueAnimator.areAnimatorsEnabled()) {
            value = target
            onFrame(value)
            onArrive?.invoke()
            return
        }
        animator = ValueAnimator.ofFloat(value, target).apply {
            duration = durationMs
            interpolator = EASE_OUT
            addUpdateListener {
                val arrived = it.animatedFraction >= 1f
                value = if (arrived) target else it.animatedValue as Float
                onFrame(value)
                if (arrived) onArrive?.invoke()
            }
            start()
        }
    }

    /** Lands on the target now; call when the view leaves the window. */
    fun finish() {
        animator?.end()
        animator = null
    }

    companion object {
        /** A control's own state: checked, selected. */
        const val STATE_MS = 150L
        /** Something that travels: a segment's thumb, a drawer. */
        const val TRAVEL_MS = 220L
        private val EASE_OUT = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
