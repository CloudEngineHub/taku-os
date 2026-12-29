package org.agentos.nshgenui.activation

import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Tells a gesture that scrolls the page a card is on from one that is the card's: one finger that leaves [touchSlopPx]
 * up or down while nothing in the card claims it. What is in a card claims a gesture as it begins to follow it, and a
 * list lets go of it again at its end, if the page [takes] it. A gesture that sets off sideways stays the card's.
 */
internal class PageScroll(private val touchSlopPx: Int) {
    private var undecided = false
    private var downX = 0f
    private var downY = 0f
    private var right = 0f
    private var down = 0f
    private val leftSlop get() = hypot(right, down) > touchSlopPx

    /** The page scrolls with the gesture followed so far as soon as nothing in the card claims it. */
    val takes get() = undecided && leftSlop && abs(down) > abs(right)

    /** To be told before the card has [event], which may ask whether the page [takes] it. */
    fun follow(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                undecided = true
                downX = event.x
                downY = event.y
                right = 0f
                down = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                right = event.x - downX
                down = event.y - downY
            }
            else -> undecided = false
        }
    }

    /** True once for a gesture that scrolls the page. The card has had the event followed last and may have [claimed] it. */
    fun begins(claimed: Boolean): Boolean {
        if (claimed || !leftSlop) return false
        return takes.also { undecided = false }
    }
}
