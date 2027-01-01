package org.agentos.design

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A place in a [TakuDrawer]; [dividerBefore] starts a new group. */
class TakuDrawerItem @JvmOverloads constructor(
    @JvmField val label: CharSequence,
    @JvmField val icon: TakuIcon?,
    @JvmField val dividerBefore: Boolean = false,
    @JvmField val onClick: Runnable,
)

/**
 * The app's navigation, sliding in from the start edge over the scrim: a title with a close button,
 * [TakuMenuItem]s with the current place filled, and a note at the bottom. Back, the scrim, the close
 * button or a choice slides it out the way it came, from wherever it is; the app takes touches again at once.
 */
class TakuDrawer(context: Context) : Dialog(context, android.R.style.Theme_DeviceDefault_NoActionBar) {
    private val colors = TakuTheme.colors(context)
    private val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
    private val root = FrameLayout(context)
    private val scrim = View(context)
    private val panel = LinearLayout(context)
    private val title = TextView(context)
    private val items = LinearLayout(context)
    private val footer = TextView(context)
    /** Describe it in the app's language; "Close" until then. */
    @JvmField val closeButton = TakuIconButton(context)
    private val openness = EasedValue(root, EasedValue.TRAVEL_MS) { open ->
        scrim.alpha = open
        val travel = if (root.layoutDirection == View.LAYOUT_DIRECTION_RTL) root.width - panel.left else -panel.right
        panel.translationX = travel * (1f - open)
    }
    private var closing = false

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        scrim.setBackgroundColor(colors.overlaysScrim)
        scrim.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        scrim.setOnClickListener { cancel() }
        root.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        panel.orientation = LinearLayout.VERTICAL
        panel.background = TakuShapes.fill(context, colors.backgroundsPrimary, TakuRadius.CARDS_AND_MENUS)
        panel.isClickable = true
        val room = context.resources.displayMetrics.widthPixels - TakuTheme.dpInt(context, TakuSize.TOUCH_TARGET)
        val width = minOf(TakuTheme.dpInt(context, WIDTH_DP), room)
        root.addView(panel, FrameLayout.LayoutParams(width + bleed, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START).apply { marginStart = -bleed })
        pad(0, 0, 0)

        val gap = TakuTheme.dpInt(context, TakuSpace.SMALL)
        title.isSingleLine = true
        title.isAccessibilityHeading = true
        closeButton.size = TakuButtonSize.COMPACT
        closeButton.icon = TakuIcon.CLOSE
        closeButton.contentDescription = "Close"
        closeButton.setOnClickListener { cancel() }
        val heading = LinearLayout(context)
        heading.gravity = Gravity.CENTER_VERTICAL
        heading.minimumHeight = TakuTheme.dpInt(context, TakuSize.HEADER_CONTROL)
        heading.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        heading.addView(closeButton)
        panel.addView(heading, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(TakuDivider(context), dividerLayout(gap))

        items.orientation = LinearLayout.VERTICAL
        val scroll = ScrollView(context)
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        scroll.addView(items, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        footer.gravity = Gravity.CENTER
        footer.visibility = View.GONE
        panel.addView(footer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
        setContentView(root)
    }

    /** How far the panel reaches past the screen's edge, so only its inner corners are round. */
    private val bleed: Int get() = TakuTheme.dpInt(context, TakuRadius.CARDS_AND_MENUS * (1f + TakuShape.CORNER_SMOOTHING))

    private fun pad(startInset: Int, topInset: Int, bottomInset: Int) {
        val side = TakuTheme.dpInt(context, TakuSpace.STANDARD)
        panel.setPaddingRelative(bleed + startInset + side, topInset + TakuTheme.dpInt(context, TakuSpace.REGULAR), side, bottomInset + side)
    }

    private fun dividerLayout(gap: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = gap; bottomMargin = gap }

    override fun setTitle(text: CharSequence?) {
        super.setTitle(text)
        title.text = text
        TakuTheme.text(title, TakuText.TITLE_20, colors.labelsSolid)
    }

    /**
     * The places, with the one at [selected] filled (-1 for none). A choice closes the drawer and runs the
     * item's action while it slides away; the current place only closes it.
     */
    fun setItems(places: List<TakuDrawerItem>, selected: Int) {
        items.removeAllViews()
        val gap = TakuTheme.dpInt(context, TakuSpace.SMALL)
        places.forEachIndexed { index, place ->
            val divided = place.dividerBefore && index > 0
            if (divided) items.addView(TakuDivider(context), dividerLayout(gap))
            items.addView(TakuMenuItem(context).apply {
                setText(place.label)
                icon = place.icon
                isSelected = index == selected
                setOnClickListener {
                    if (closing) return@setOnClickListener
                    dismiss()
                    if (index != selected) place.onClick.run()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { if (index > 0 && !divided) topMargin = gap })
        }
    }

    /** A note at the bottom, such as where the data is kept; null hides it. */
    fun setFooter(text: CharSequence?) {
        footer.text = text
        footer.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        TakuTheme.text(footer, TakuText.BODY_12, colors.labelsTertiary)
    }

    override fun onStart() {
        super.onStart()
        val window = window ?: return
        window.setBackgroundDrawable(ColorDrawable(0))
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window.setWindowAnimations(0)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND or PASS_THROUGH)
        edgeToEdge(window)
        openness.moveTo(0f, animate = false)
        // The slide starts from the first laid-out frame, when the panel has its width.
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                if (!closing) openness.moveTo(1f)
                return true
            }
        })
    }

    @Suppress("DEPRECATION") // Edge to edge is the default from API 35; the library supports 33.
    private fun edgeToEdge(window: Window) {
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = 0
        window.navigationBarColor = 0
        window.isNavigationBarContrastEnforced = false
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        val darkIcons = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (TakuTheme.isDark(context)) 0 else darkIcons, darkIcons)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            pad(if (root.layoutDirection == View.LAYOUT_DIRECTION_RTL) bars.right else bars.left, bars.top, bars.bottom)
            insets
        }
    }

    override fun show() {
        if (!closing) return super.show()
        // Asked back while it was leaving: it turns around.
        closing = false
        window?.clearFlags(PASS_THROUGH)
        openness.moveTo(1f)
    }

    override fun dismiss() {
        if (closing) return
        // A window must be gone before its activity is.
        if (!isShowing || activity?.isDestroyed == true || activity?.isFinishing == true) return super.dismiss()
        closing = true
        window?.addFlags(PASS_THROUGH)
        openness.moveTo(0f) {
            closing = false
            super.dismiss()
        }
    }

    private companion object {
        /** Raw in Figma (Memory / 06 Menu), like the library's other panel widths. */
        const val WIDTH_DP = 320f
        /** While it slides away, touches and Back already belong to the app behind it. */
        const val PASS_THROUGH = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
    }
}
