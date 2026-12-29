package org.agentos.nshgenui

import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The height a project would take if its surface were as high as it likes. The runtime lays it out in the
 * height the surface has now, and nothing in it gives way: what does not fit reaches out of its parent.
 */
internal object ContentHeight {
    /** One view as it is laid out, [top] and [bottom] within its parent. */
    class Frame(
        val top: Int, val bottom: Int, val children: List<Frame> = emptyList(), val decoration: Boolean = false,
        /** It cuts off what reaches out of it, as `overflow-hidden` does. */
        val clips: Boolean = false,
    ) {
        val height get() = bottom - top
    }

    /**
     * The runtime's view that lays out what is in it. Every other one is as high as its own frame: a scroll
     * view moves the rest of its content, and text, inputs and drawings have no layout of the project inside.
     * The class is not public, so `test-host.sh` looks for it in the pinned release.
     */
    const val LAYOUT = "com.longbridge.nsh.Box"

    fun frame(view: View): Frame {
        val layout = view.javaClass.name == LAYOUT
        val children = if (layout && view is ViewGroup) (0 until view.childCount).map(view::getChildAt).filter { it.visibility != View.GONE && it.height > 0 } else emptyList()
        return Frame(view.top, view.bottom, children.map(::frame), decoration = layout && children.isEmpty(), clips = view.clipToOutline)
    }

    /** What [screens], the runtime's own roots, need in a surface of [hostHeight] pixels; 0 while there is nothing to measure. */
    fun of(screens: List<Frame>, hostHeight: Int, density: Float): Int {
        if (hostHeight <= 0) return 0
        return screens.maxOfOrNull { screen ->
            if (screen.children.isEmpty() || !reaches(screen.bottom, hostHeight)) screen.top + depth(screen) + apart(density)
            else screen.children.maxOf { root -> screen.top + root.top + need(root, screen.top + root.bottom, hostHeight, density) }
        } ?: 0
    }

    private fun need(root: Frame, bottom: Int, hostHeight: Int, density: Float): Int {
        if (!reaches(bottom, hostHeight)) return depth(root) + apart(density)
        // It is as high as the surface whatever is in it, so its content says what it needs.
        // The runtime keeps the padding to itself. The one above the content is taken for the one below.
        val padding = (root.children.minOfOrNull { it.top } ?: 0).coerceIn(0, (MAX_PADDING_DP * density).toInt())
        var content = 0
        var cutAtTheEnd = false
        for (child in root.children) {
            // Stretched to the end of the surface, it cuts off only what the surface has no room for yet. One line is always a line.
            val stretched = child.cuts && child.height > LINE_DP * density && abs(root.height - padding - child.bottom) <= 2
            val end = if (stretched) child.top + contentBottom(child) else bottom(child, root)
            if (end >= content) cutAtTheEnd = child.cuts && !stretched
            content = max(content, end)
        }
        if (content <= 0) return root.height
        val padded = content + padding + if (cutAtTheEnd) apart(density) else 0
        // Content that fits may stand on the bottom edge and would move down with it, on and on.
        return if (content <= root.height) min(padded, root.height) else padded
    }

    /**
     * From the top of [frame] to the bottom of the lowest thing to be seen in it. Its own height always counts: whether
     * it is stretched or has padding below its content cannot be told, and guessing would go back and forth. What it
     * cuts off is not seen: the digits a counter turns through stand below each other, and one line of them shows.
     */
    private fun depth(frame: Frame): Int = if (frame.clips) frame.height else max(frame.height, contentBottom(frame))

    private fun contentBottom(frame: Frame): Int = frame.children.maxOfOrNull { bottom(it, frame) } ?: 0

    /** An empty box is only a shape. It may bleed out of the card, even from its bottom edge, and adds no content there. */
    private fun bottom(child: Frame, parent: Frame) = if (child.decoration) min(child.bottom, parent.height) else child.top + depth(child)

    private val Frame.cuts get() = clips && contentBottom(this) > height

    private fun reaches(bottom: Int, hostHeight: Int) = abs(bottom - hostHeight) <= 2

    /** Keeps what has a height of its own from the end of the surface once that fits it, where it would be taken for stretched. */
    private fun apart(density: Float) = ceil(APART_DP * density).toInt()

    private const val MAX_PADDING_DP = 24f
    private const val APART_DP = 2f
    /** The highest line of text a card sets, in the largest text the user can choose. */
    private const val LINE_DP = 96f
}
