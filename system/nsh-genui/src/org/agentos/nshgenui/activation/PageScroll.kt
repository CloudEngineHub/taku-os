package org.agentos.nshgenui.activation

import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Tells a gesture that scrolls the page a card is on from one that is the card's: one finger that leaves [touchSlopPx]
 * up or down while nothing in the card claims it. What is in a card claims a gesture as it begins to follow it, and a
 * list lets go of it again at its end. A gesture that sets off sideways stays the card's.
 */
internal class PageScroll(private val touchSlopPx: Int) {
    private var undecided = false
    private var downX = 0f
    private var downY = 0f

    /** True once for a gesture, when [event] shows that it scrolls the page. The card has had [event] and may have [claimed] it. */
    fun begins(event: MotionEvent, claimed: Boolean): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                undecided = true
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_MOVE -> if (undecided && !claimed) {
                val (right, down) = event.x - downX to event.y - downY
                if (hypot(right, down) <= touchSlopPx) return false
                undecided = false
                return abs(down) > abs(right)
            }
            else -> undecided = false
        }
        return false
    }
}
