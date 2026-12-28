package org.taku.actionrecorder

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * The **AI Sidekick** overlay for the Taku Shortcut Engine, following the "Long Press" design
 * (Figma 1064:1026).
 *
 * It polls authoritative Sidekick state from `taku_broker` (`shortcuts/sidekick/status`) and shows:
 * - an edge rail on the right with **Save** and **Translate** while text is selected outside an
 *   input field (`status.selection`), with a glow around the screen; Save turns orange once that
 *   selection is saved (`status.lastQuickAction`);
 * - otherwise the Sidekick Shortcuts that match the foreground app (`status.matchedShortcuts`);
 * - an island card at the top for results, failures and Shortcut suggestions
 *   (`status.pendingSuggestion`).
 *
 * Every action goes through the same Broker methods agents use (`shortcuts/sidekick/quickAction`,
 * `run` and `respond`).
 */
class SidekickOverlayService : Service() {
    companion object {
        const val ACTION_START = "org.taku.actionrecorder.SIDEKICK_START"
        const val ACTION_STOP = "org.taku.actionrecorder.SIDEKICK_STOP"
        private const val CHANNEL_ID = "taku_ai_sidekick"
        private const val NOTIFICATION_ID = 4108
        private const val POLL_MS = 450L
        private const val FEEDBACK_MS = 3_200L
        private const val SAVED_MS = 5_000L
        private const val FAILURE_MS = 8_000L
        private const val TRANSLATION_MS = 60_000L
        private const val MAX_SHORTCUTS = 5
        /** Figma places the resting rail 159dp down a 917dp screen. */
        private const val RAIL_TOP_FRACTION = 159f / 917f
        private const val KEY_SAVE = "quick:save"
        private const val KEY_TRANSLATE = "quick:translate"
        private const val KEY_SHORTCUT = "shortcut:"
        private val NOTEBOOK = ComponentName("org.agentos.notebook", "org.agentos.notebook.NotebookLauncher")

        @Volatile
        var running: Boolean = false
            private set
    }

    private enum class IslandKind { NONE, SUGGESTION, TRANSIENT }

    private val main = Handler(Looper.getMainLooper())
    private val pollIo = Executors.newSingleThreadExecutor { r -> Thread(r, "taku-sidekick-poll").apply { isDaemon = true } }
    private val actionIo = Executors.newSingleThreadExecutor { r -> Thread(r, "taku-sidekick-act").apply { isDaemon = true } }
    private val pollInFlight = AtomicBoolean(false)
    private lateinit var client: ShortcutClient
    private lateinit var overlayContext: Context
    private lateinit var wm: WindowManager
    private lateinit var style: RecorderStyle

    private var glow: SidekickGlowView? = null
    private var hint: SidekickPressHint? = null
    private var rail: SidekickRail? = null
    private var island: SidekickIsland? = null
    private var hintParams: WindowManager.LayoutParams? = null
    private var railParams: WindowManager.LayoutParams? = null

    private var railActions: List<RailAction> = emptyList()
    private var selection: JSONObject? = null
    /** The visible selection was saved: Save shows the confirmation again instead of a second card. */
    private var selectionSaved = false
    private var railTop: Int? = null
    private var lastRenderSignature = ""
    private var lastFeedbackAtMs = 0L
    private var executing = false
    private var polling = false
    private var islandKind = IslandKind.NONE
    private var islandSuggestionId = ""
    private val hideIslandRunnable = Runnable { hideIsland() }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!polling) return
            pollSidekick()
            main.postDelayed(this, POLL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        client = ShortcutClient(this)
        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        overlayContext = createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        wm = overlayContext.getSystemService(WindowManager::class.java)
        style = RecorderStyle(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCleanly()
            return START_NOT_STICKY
        }
        running = true
        startForegroundQuiet()
        ensureOverlayAttached()
        if (!polling) {
            polling = true
            main.removeCallbacks(pollRunnable)
            main.post(pollRunnable)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        polling = false
        running = false
        main.removeCallbacksAndMessages(null)
        removeOverlay()
        pollIo.shutdownNow()
        actionIo.shutdownNow()
        super.onDestroy()
    }

    private fun stopCleanly() {
        polling = false
        running = false
        main.removeCallbacksAndMessages(null)
        removeOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundQuiet() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.sidekick_channel), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
        }
        // The rail no longer has a badge to open Shortcuts; the notification does.
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, ActionRecorderActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notif = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.sidekick_notification_title))
            .setContentText(getString(R.string.sidekick_notification_text))
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }

    // ---- Windows ----

    private fun overlayParams(width: Int, height: Int, touchable: Boolean, gravity: Int, title: String) =
        WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
            PixelFormat.TRANSLUCENT,
        ).apply {
            this.gravity = gravity
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            this.title = title
            if (!touchable) markSystemOverlay(this)
        }

    /** Added bottom to top: glow, press hint (behind the rail), rail, island. */
    private fun ensureOverlayAttached() {
        if (rail != null) return
        val glowView = SidekickGlowView(overlayContext).apply { visibility = View.GONE }
        val hintView = SidekickPressHint(overlayContext, style)
        val railView = SidekickRail(overlayContext, object : SidekickRail.Listener {
            override fun onPressedChanged(index: Int) {
                hint?.show(index, railActions.getOrNull(index)?.label.orEmpty())
            }

            override fun onActivate(index: Int) {
                railActions.getOrNull(index)?.let { activate(it) }
            }

            override fun onDrag(dy: Int) = moveRail(dy)
        }).apply { visibility = View.GONE }
        val islandView = SidekickIsland(overlayContext, style).apply { visibility = View.GONE }

        // The rail shapes grow out of the right edge in every language.
        val top = Gravity.TOP or Gravity.RIGHT
        val glowLp = overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, false, Gravity.TOP or Gravity.START, "Taku Sidekick Glow")
        val hintLp = overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, false, top, "Taku Sidekick Label")
        val railLp = overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, true, top, "Taku Sidekick Rail")
        val islandLp = overlayParams(islandWidth(), WindowManager.LayoutParams.WRAP_CONTENT, true, Gravity.TOP or Gravity.CENTER_HORIZONTAL, "Taku Sidekick Island").apply {
            y = dp(SidekickIsland.TOP)
        }
        runCatching {
            wm.addView(glowView, glowLp)
            wm.addView(hintView, hintLp)
            wm.addView(railView, railLp)
            wm.addView(islandView, islandLp)
        }.onFailure {
            listOf(glowView, hintView, railView, islandView).forEach { v -> runCatching { wm.removeView(v) } }
            return
        }
        glow = glowView
        hint = hintView
        rail = railView
        island = islandView
        hintParams = hintLp
        railParams = railLp
    }

    private fun removeOverlay() {
        listOf(island, rail, hint, glow).forEach { v -> v?.let { runCatching { wm.removeView(it) } } }
        glow = null
        hint = null
        rail = null
        island = null
        hintParams = null
        railParams = null
        railActions = emptyList()
        islandKind = IslandKind.NONE
        islandSuggestionId = ""
        lastRenderSignature = ""
    }

    private fun screenHeight(): Int = wm.currentWindowMetrics.bounds.height()

    private fun islandWidth(): Int =
        minOf(dp(SidekickIsland.WIDTH), wm.currentWindowMetrics.bounds.width() - dp(16))

    private fun systemBars() = wm.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.systemBars())

    /** Places the rail (and the label frame 24dp above it), keeping it between the system bars. */
    private fun placeRail(requestedTop: Int) {
        val railLp = railParams ?: return
        val hintLp = hintParams ?: return
        val windowHeight = dp(RailGeometry.pressedHeight(railActions.size))
        val bars = systemBars()
        val top = requestedTop.coerceIn(bars.top, maxOf(bars.top, screenHeight() - bars.bottom - windowHeight))
        railTop = top
        railLp.y = top
        hintLp.y = top - dp(SidekickPressHint.OUTSET)
        rail?.let { runCatching { wm.updateViewLayout(it, railLp) } }
        hint?.let { runCatching { wm.updateViewLayout(it, hintLp) } }
    }

    private fun moveRail(dy: Int) = placeRail((railTop ?: 0) + dy)

    // ---- State ----

    private fun pollSidekick() {
        if (!pollInFlight.compareAndSet(false, true)) return
        pollIo.execute {
            try {
                val res = client.sidekickStatus()
                if (res !is ShortcutClient.Result.Ok) return@execute
                val data = res.data
                if (!data.optBoolean("enabled", false)) {
                    main.post { stopCleanly() }
                    return@execute
                }
                main.post { renderState(data) }
            } finally {
                pollInFlight.set(false)
            }
        }
    }

    private fun renderState(data: JSONObject) {
        val pausedForRec = data.optBoolean("pausedForRecording", false)
        data.optJSONObject("lastExecution")?.let(::announceExecution)

        val nextSelection = data.optJSONObject("selection")
        val nextMatched = data.optJSONArray("matchedShortcuts") ?: JSONArray()
        val suggestion = data.optJSONObject("pendingSuggestion")
        val saved = savedSelectionId(data.optJSONObject("lastQuickAction"))
        val sig = buildString {
            append(pausedForRec).append('|')
            append(nextSelection?.optString("selectionId").orEmpty()).append('|')
            append(saved).append('|')
            append(nextMatched.toString()).append('|')
            append(suggestion?.optString("suggestionId").orEmpty()).append('|')
            append(executing).append('|')
            append(islandKind)
        }
        if (sig == lastRenderSignature) return
        lastRenderSignature = sig

        if (pausedForRec) {
            selection = null
            showRail(emptyList(), glowing = false)
            hideIsland()
            return
        }
        selection = nextSelection
        selectionSaved = nextSelection != null && saved == nextSelection.optString("selectionId")
        val actions = when {
            nextSelection != null -> listOf(
                RailAction(
                    KEY_SAVE,
                    getString(R.string.sidekick_action_save),
                    drawable(if (selectionSaved) R.drawable.ic_sidekick_saved else R.drawable.ic_sidekick_save),
                ),
                RailAction(KEY_TRANSLATE, getString(R.string.sidekick_action_translate), drawable(R.drawable.ic_sidekick_translate)),
            )
            else -> (0 until minOf(nextMatched.length(), MAX_SHORTCUTS)).mapNotNull { i ->
                val item = nextMatched.optJSONObject(i) ?: return@mapNotNull null
                val title = item.optString("title", "Shortcut")
                RailAction(
                    KEY_SHORTCUT + item.optString("shortcutId"),
                    item.optString("shortLabel").ifEmpty { title },
                    shortcutIcon(item.optString("icon", "sparkles")),
                )
            }
        }
        showRail(actions, glowing = nextSelection != null || executing)
        renderSuggestion(suggestion)
    }

    /** The selection id the last successful Save stored, so its icon turns orange. */
    private fun savedSelectionId(last: JSONObject?): String? =
        last?.takeIf { it.optString("action") == "save" && it.optString("status") == "succeeded" }
            ?.optString("selectionId")?.takeIf { it.isNotEmpty() && it != "null" }

    private fun showRail(actions: List<RailAction>, glowing: Boolean) {
        val railView = rail ?: return
        val shapeChanged = actions.size != railActions.size
        railActions = actions
        railView.setActions(actions)
        hint?.setActionCount(actions.size)
        val visible = actions.isNotEmpty()
        railView.visibility = if (visible) View.VISIBLE else View.GONE
        // The hint shows itself only while an action is pressed.
        if (!visible) hint?.show(-1, "")
        if (visible && (shapeChanged || railTop == null)) {
            val windowHeight = dp(RailGeometry.pressedHeight(actions.size))
            val restingOffset = (windowHeight - dp(RailGeometry.restingHeight(actions.size))) / 2
            val defaultTop = (screenHeight() * RAIL_TOP_FRACTION).roundToInt() - restingOffset
            placeRail(railTop ?: defaultTop)
        }
        setGlow(glowing)
    }

    private fun setGlow(on: Boolean) {
        val view = glow ?: return
        val visible = view.visibility == View.VISIBLE
        if (on == visible) return
        view.animate().cancel()
        if (on) {
            view.alpha = 0f
            view.visibility = View.VISIBLE
            view.animate().alpha(1f).setDuration(if (ValueAnimator.areAnimatorsEnabled()) 220L else 0L).start()
        } else {
            view.animate().alpha(0f).setDuration(if (ValueAnimator.areAnimatorsEnabled()) 220L else 0L)
                .withEndAction { view.visibility = View.GONE }.start()
        }
    }

    private fun drawable(res: Int): Drawable = overlayContext.getDrawable(res)!!

    private fun shortcutIcon(name: String): Drawable = when (name) {
        "bookmark" -> drawable(R.drawable.ic_sidekick_save)
        "translate" -> drawable(R.drawable.ic_sidekick_translate)
        "copy" -> drawable(R.drawable.ic_taku_copy).mutate().apply { setTint(android.graphics.Color.WHITE) }
        "play" -> drawable(R.drawable.ic_taku_play).mutate().apply { setTint(android.graphics.Color.WHITE) }
        "note" -> drawable(R.drawable.ic_taku_edit).mutate().apply { setTint(android.graphics.Color.WHITE) }
        else -> SidekickGlyphDrawable(name, android.graphics.Color.WHITE)
    }

    // ---- Actions ----

    private fun activate(action: RailAction) {
        when {
            action.key == KEY_SAVE -> {
                val current = selection ?: return
                if (selectionSaved) showSaved() else runQuickAction("save", current.optString("selectionId"))
            }
            action.key == KEY_TRANSLATE -> selection?.let { runQuickAction("translate", it.optString("selectionId")) }
            action.key.startsWith(KEY_SHORTCUT) -> runShortcut(action.key.removePrefix(KEY_SHORTCUT), action.label)
        }
    }

    private fun runQuickAction(action: String, selectionId: String) {
        if (executing || selectionId.isEmpty()) return
        executing = true
        setGlow(true)
        if (action == "translate") showTransient(getString(R.string.sidekick_translating), emptyList(), null)
        val language = if (action == "translate") Locale.getDefault().toLanguageTag() else null
        actionIo.execute {
            val res = client.sidekickQuickAction(action, selectionId, language)
            main.post {
                executing = false
                when (res) {
                    is ShortcutClient.Result.Ok -> {
                        if (action == "save") showSaved() else showTranslation(res.data.optString("translation"))
                        res.data.optJSONObject("status")?.let {
                            lastRenderSignature = ""
                            renderState(it)
                        }
                    }
                    is ShortcutClient.Result.Error -> {
                        showQuickActionFailure(action, selectionId, res)
                        lastRenderSignature = ""
                    }
                }
            }
        }
    }

    private fun showSaved() {
        showTransient(
            getString(R.string.sidekick_saved),
            listOf(SidekickIsland.Chip(getString(R.string.sidekick_go_to_notebook)) {
                hideIsland()
                openNotebook()
            }),
            SAVED_MS,
        )
    }

    private fun showTranslation(text: String) {
        showTransient(
            text,
            listOf(
                SidekickIsland.Chip(getString(R.string.sidekick_copy)) {
                    getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(getString(R.string.sidekick_action_translate), text))
                    hideIsland()
                },
                SidekickIsland.Chip(getString(R.string.sidekick_done)) { hideIsland() },
            ),
            TRANSLATION_MS,
        )
    }

    private fun showQuickActionFailure(action: String, selectionId: String, error: ShortcutClient.Result.Error) {
        val expired = error.code == "SIDEKICK_SELECTION_EXPIRED"
        val message = when {
            expired -> getString(R.string.sidekick_selection_gone)
            error.reason != null -> error.message
            action == "save" -> getString(R.string.sidekick_save_failed)
            else -> getString(R.string.sidekick_translate_failed)
        }
        val chips = buildList {
            if (!expired) add(SidekickIsland.Chip(getString(R.string.sidekick_try_again)) { runQuickAction(action, selectionId) })
            add(SidekickIsland.Chip(getString(R.string.sidekick_done)) { hideIsland() })
        }
        showTransient(message, chips, FAILURE_MS)
    }

    private fun openNotebook() {
        // The merged Memory app owns the library on new images. Older builds still ship
        // the standalone Notebook launcher and do not understand the saved-page intent.
        val opened = runCatching {
            startActivity(Intent().setComponent(NOTEBOOK).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.recoverCatching {
            startActivity(Intent().setClassName("org.agentos.memory", "org.agentos.memory.MemoryActivity")
                .putExtra("page", "saved").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!opened) showTransient(getString(R.string.sidekick_notebook_unavailable), emptyList(), FEEDBACK_MS)
    }

    private fun runShortcut(shortcutId: String, label: String) {
        if (executing) return
        executing = true
        showTransient(getString(R.string.sidekick_running, label), emptyList(), null)
        actionIo.execute {
            val res = client.sidekickRun(shortcutId)
            main.post {
                executing = false
                when (res) {
                    is ShortcutClient.Result.Ok -> announceStatus(res.data.optJSONObject("execution"), label)
                    is ShortcutClient.Result.Error -> showTransient(getString(R.string.sidekick_failed, label, res.code), emptyList(), FEEDBACK_MS)
                }
                lastRenderSignature = ""
            }
        }
    }

    private fun respondToSuggestion(suggestionId: String, action: String, title: String) {
        if (executing) return
        executing = true
        if (action == "confirm") showTransient(getString(R.string.sidekick_running, title), emptyList(), null) else hideIsland()
        actionIo.execute {
            val res = client.sidekickRespond(suggestionId, action)
            main.post {
                executing = false
                when (res) {
                    is ShortcutClient.Result.Ok -> {
                        if (action == "confirm") announceStatus(res.data.optJSONObject("execution"), title)
                        res.data.optJSONObject("status")?.let {
                            lastRenderSignature = ""
                            renderState(it)
                        }
                    }
                    is ShortcutClient.Result.Error -> {
                        if (action == "confirm") showTransient(getString(R.string.sidekick_failed, title, res.code), emptyList(), FEEDBACK_MS)
                        lastRenderSignature = ""
                    }
                }
            }
        }
    }

    /** A Shortcut run finished elsewhere (an automatic Sidekick run): say how it went. */
    private fun announceExecution(lastExec: JSONObject) {
        val doneAt = lastExec.optLong("completedAtMs", 0L)
        if (doneAt <= lastFeedbackAtMs || doneAt <= 0L) return
        lastFeedbackAtMs = doneAt
        if (islandKind == IslandKind.TRANSIENT) return
        when (lastExec.optString("status")) {
            "succeeded", "failed" -> announceStatus(lastExec, lastExec.optString("title", "Shortcut"))
        }
    }

    private fun announceStatus(exec: JSONObject?, title: String) {
        exec?.optLong("completedAtMs", 0L)?.takeIf { it > lastFeedbackAtMs }?.let { lastFeedbackAtMs = it }
        val message = when (exec?.optString("status")) {
            "succeeded" -> getString(R.string.sidekick_succeeded, title)
            "queued", "running", "stopping" -> getString(R.string.sidekick_running_background, title)
            "cancelled" -> getString(R.string.sidekick_cancelled, title)
            else -> getString(R.string.sidekick_failed, title, exec?.optString("error", "error") ?: "error")
        }
        showTransient(message, emptyList(), FEEDBACK_MS)
    }

    // ---- Island ----

    private fun renderSuggestion(suggestion: JSONObject?) {
        if (islandKind == IslandKind.TRANSIENT) return
        if (suggestion == null) {
            if (islandKind == IslandKind.SUGGESTION) hideIsland()
            return
        }
        val suggestionId = suggestion.optString("suggestionId")
        if (islandKind == IslandKind.SUGGESTION && suggestionId == islandSuggestionId) return
        val title = suggestion.optString("title", "AI Sidekick")
        val prompt = suggestion.optString("prompt", "Run this shortcut?")
        val snippet = suggestion.optString("snippet")
        val body = if (snippet.isEmpty()) prompt else "$prompt\n“$snippet”"
        showIsland(
            body,
            listOf(
                SidekickIsland.Chip(suggestion.optString("confirmLabel", "Confirm")) { respondToSuggestion(suggestionId, "confirm", title) },
                SidekickIsland.Chip(getString(R.string.sidekick_not_now)) { respondToSuggestion(suggestionId, "dismiss", title) },
            ),
            IslandKind.SUGGESTION,
            null,
        )
        islandSuggestionId = suggestionId
    }

    private fun showTransient(text: CharSequence, chips: List<SidekickIsland.Chip>, autoHideMs: Long?) =
        showIsland(text, chips, IslandKind.TRANSIENT, autoHideMs)

    private fun showIsland(text: CharSequence, chips: List<SidekickIsland.Chip>, kind: IslandKind, autoHideMs: Long?) {
        val view = island ?: return
        main.removeCallbacks(hideIslandRunnable)
        view.show(text, chips)
        val wasHidden = view.visibility != View.VISIBLE
        islandKind = kind
        if (kind != IslandKind.SUGGESTION) islandSuggestionId = ""
        view.visibility = View.VISIBLE
        if (wasHidden && ValueAnimator.areAnimatorsEnabled()) {
            view.alpha = 0f
            view.scaleX = 0.94f
            view.scaleY = 0.94f
            view.pivotY = 0f
            view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180L).start()
        }
        if (autoHideMs != null) main.postDelayed(hideIslandRunnable, autoHideMs)
    }

    private fun hideIsland() {
        main.removeCallbacks(hideIslandRunnable)
        island?.visibility = View.GONE
        val wasTransient = islandKind == IslandKind.TRANSIENT
        islandKind = IslandKind.NONE
        islandSuggestionId = ""
        if (!executing && selection == null) setGlow(false)
        // A suggestion that waited behind a result shows again on the next poll.
        if (wasTransient) lastRenderSignature = ""
    }

    private fun dp(v: Int): Int = style.dp(v)
}
