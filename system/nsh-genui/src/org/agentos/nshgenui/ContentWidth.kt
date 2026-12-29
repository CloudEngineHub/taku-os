package org.agentos.nshgenui

import android.view.View
import android.view.ViewGroup

/**
 * How wide a project is in a surface that leaves it more room than it takes: a capsule holds on to its words and
 * its frame closes around it, while its surface stays as wide as the row, where longer words find room again.
 */
internal object ContentWidth {
    /** One view as it is laid out, [left] and [right] within its parent. */
    class Frame(val left: Int, val right: Int, val children: List<Frame> = emptyList())

    fun frame(view: View): Frame {
        val children = if (view.javaClass.name == ContentHeight.LAYOUT && view is ViewGroup) (0 until view.childCount).map(view::getChildAt).filter { it.visibility != View.GONE && it.width > 0 } else emptyList()
        return Frame(view.left, view.right, children.map(::frame))
    }

    /** The right edge of the content of [screens] in a surface [hostWidth] pixels wide; 0 while there is none. */
    fun of(screens: List<Frame>, hostWidth: Int): Int = if (hostWidth <= 0) 0 else screens.maxOfOrNull { reach(it, 0, hostWidth) } ?: 0

    /** A box that goes on to the edge of the surface is only stretched, so what is in it says how far it is filled. */
    private fun reach(frame: Frame, parentLeft: Int, hostWidth: Int): Int {
        val right = parentLeft + frame.right
        if (right < hostWidth || frame.children.isEmpty()) return right.coerceAtMost(hostWidth)
        return frame.children.maxOf { reach(it, parentLeft + frame.left, hostWidth) }
    }
}
