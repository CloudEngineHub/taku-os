package org.agentos.agent.shared.nsh

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import android.view.SurfaceControlViewHost
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.InputTransferToken
import org.agentos.genui.CardGround
import org.agentos.genui.InlineRenderContract.ARTIFACT_OUTDATED
import org.agentos.genui.InlineRenderContract.MSG_CONTENT_SIZE
import org.agentos.genui.InlineRenderContract.MSG_FIRST_FRAME
import org.agentos.genui.InlineRenderContract.MSG_GROUND
import org.agentos.genui.InlineRenderContract.MSG_HOST_ACTION
import org.agentos.genui.InlineRenderContract.MSG_HOST_ACTION_REPLY
import org.agentos.genui.InlineRenderContract.MSG_MOUNT
import org.agentos.genui.InlineRenderContract.MSG_MOUNT_ERROR
import org.agentos.genui.InlineRenderContract.MSG_MOUNT_REPLY
import org.agentos.genui.InlineRenderContract.MSG_PUSH_DATA
import org.agentos.genui.InlineRenderContract.MSG_RELAYOUT
import org.agentos.genui.InlineRenderContract.MSG_RELEASE
import org.agentos.genui.MountIdentity
import org.agentos.genui.UserActivation
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

/**
 * Shows one compiled NSH project inside this app's window. Chat (through its React Native wrapper),
 * the Feed and Panels all use this view.
 *
 * It binds `org.agentos.nshgenui/.InlineRenderService`, which mounts the project in a non-privileged
 * [SurfaceControlViewHost], and attaches the returned [SurfaceControlViewHost.SurfacePackage] to its
 * [SurfaceView]. [show] is idempotent, so a recycled view may call it on every update; [clear] ends
 * the session and leaves the view ready for another project.
 *
 * A project that ends before its first frame never replaces one that worked: the view reports it to
 * Taku Assistant and shows the version it is given back, if there is one.
 */
class NshGenUiHostView(context: Context) : FrameLayout(context) {
  interface Listener {
    /** The project has drawn. Until then, and after [onFailed], the space is the owner's to fill. */
    fun onMounted(presentationRef: String, mountId: String)
    fun onFailed(presentationRef: String, code: String, message: String?)
    /** Nothing is shown for now: after an update the project is being compiled again, and is mounted then. */
    fun onRecompiling(presentationRef: String)
    /** The project ended with [code] before it drew, and the view shows [project], the last version that did, in its place. */
    fun onRolledBack(code: String, project: NshProject) = Unit
    /** The project's natural height at the current width. */
    fun onContentHeight(presentationRef: String, heightDp: Int)
  }

  private data class Shown(val project: NshProject, val surface: NshSurface, val ground: CardGround, val grantsJson: String) {
    /** Everything but the data and the color behind, which a mounted project takes without mounting again. */
    val mountKey get() = Triple(project.copy(paramsJson = ""), surface, ground.dark)
  }

  /**
   * One attempt to show the project. Everything that is only valid for it lives here, so ending or
   * replacing the mount also ends its replies' say over this view and the user's touches on it.
   */
  private inner class Mount(val identity: MountIdentity) {
    /** The card's surface is in this view: from here on the user can touch it. */
    var attached = false
    var drawn = false
    /** Where the card's own window takes over a gesture, on Android 15 and later. */
    var inputToken: InputTransferToken? = null
    val touches = NshTouchGate(ViewConfiguration.get(context).scaledTouchSlop)
  }

  /** The mounts tried in a row until one succeeds or [MAX_MOUNT_RETRIES] are spent. */
  private class Attempts {
    var retries = 0
    /** Taku Assistant has been told that the project is outdated; asking at every retry would only repeat it. */
    val recompilationRequested = AtomicBoolean()
  }

  /** [shown] in place of [refused], which its owner may go on asking for. */
  private class Rollback(val refused: NshProject, val shown: NshProject)

  var listener: Listener? = null
  /** What the shown card may ask Taku to do; null refuses every action. */
  var actions: NshCardActions? = null

  private val instanceId = UUID.randomUUID().toString()
  private val mainHandler = Handler(Looper.getMainLooper())
  private var shown: Shown? = null
  private var surfaceOnTop = false
  private var surfaceReady = false
  private var serviceMessenger: Messenger? = null
  private var bound = false
  private var mount: Mount? = null
  private var mountCount = 0L
  private var attempts = Attempts()
  private val reports = NshProjectReports(context.applicationContext.contentResolver)
  private var retryRunnable: Runnable? = null
  private var rollback: Rollback? = null
  /** How often the render host went away under the shown project before it drew. */
  private var hostLosses = 0
  /** The shown project never drew; only another one is mounted from here on. */
  private var refused = false
  private val firstFrameDeadline = Runnable(::onFirstFrameDeadline)

  private val surfaceView = SurfaceView(context).apply {
    setZOrderOnTop(false)
    holder.setFormat(PixelFormat.TRANSLUCENT)
    setBackgroundColor(Color.TRANSPARENT)
    isClickable = true
    isFocusable = true
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
  }

  private val replyMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
    override fun handleMessage(msg: Message) = onReply(msg.what, msg.data)
  })

  private val connection = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
      serviceMessenger = Messenger(service)
      attempts = Attempts()
      maybeMount(force = true)
    }

    override fun onServiceDisconnected(name: ComponentName?) = onConnectionLost(retryDelayMs = 180L)

    override fun onBindingDied(name: ComponentName?) = onConnectionLost(retryDelayMs = 250L)
  }

  init {
    addView(surfaceView)
    surfaceView.setOnTouchListener { view, event ->
      val card = mount
      if (event.actionMasked != MotionEvent.ACTION_DOWN || card == null || !handGestureTo(card)) return@setOnTouchListener false
      card.touches.onHandedOver()
      view.parent?.requestDisallowInterceptTouchEvent(true)
      true
    }
    surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
      override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        attempts = Attempts()
        maybeMount(force = true)
      }

      override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (mount != null) sendRelayout(width, height) else maybeMount(force = false)
      }

      override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        endSession()
      }
    })
  }

  /**
   * Shows [project]. New data, or another color of [ground], is sent to the mounted project; any other
   * change mounts again, with every retry ahead of it.
   */
  fun show(project: NshProject, surface: NshSurface, ground: CardGround, grantsJson: String = "{}") {
    val replacement = rollback?.takeIf { it.refused.copy(paramsJson = "") == project.copy(paramsJson = "") }?.shown
    if (replacement == null) rollback = null
    display(Shown(replacement ?: project, surface, ground, grantsJson.ifBlank { "{}" }))
  }

  private fun display(next: Shown) {
    val previous = shown
    if (next == previous) return
    if (previous == null || previous.mountKey != next.mountKey) {
      endSession()
      attempts = Attempts()
      hostLosses = 0
      refused = false
      shown = next
      placeSurface(onTop = next.surface == NshSurface.PANELS)
      maybeMount(force = false)
      return
    }
    shown = next
    if (previous.ground != next.ground) sendToSession(MSG_GROUND, next.ground::writeTo)
    if (previous.project.paramsJson != next.project.paramsJson) sendData(next.project.paramsJson)
  }

  /** Ends the render session, drops its surface and forgets the project and its callbacks. */
  fun clear() {
    endSession()
    unbind()
    dropSurfacePackage()
    shown = null
    rollback = null
    listener = null
    actions = null
  }

  override fun dispatchTouchEvent(event: MotionEvent): Boolean {
    mount?.takeIf { it.attached }?.touches?.onTouch(event)
    return super.dispatchTouchEvent(event)
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    if (mount == null) maybeMount(force = true)
  }

  override fun onWindowVisibilityChanged(visibility: Int) {
    super.onWindowVisibilityChanged(visibility)
    if (visibility == View.VISIBLE && isAttachedToWindow && mount == null) maybeMount(force = true)
  }

  override fun onDetachedFromWindow() {
    endSession()
    unbind()
    dropSurfacePackage()
    super.onDetachedFromWindow()
  }

  /** Only the current mount may change this view; what any other one still sends is let go. */
  private fun onReply(what: Int, data: Bundle) {
    val current = mount?.takeIf { it.identity == MountIdentity.from(data) }
    if (current == null) {
      data.surfacePackage()?.release()
      if (what == MSG_HOST_ACTION) replyToAction(data.actionRequestId, NshActionReply.refused("CARD_REPLACED", "The card is no longer shown"))
      return
    }
    val ref = current.identity.presentationRef
    when (what) {
      MSG_HOST_ACTION -> runCardAction(current, data)
      MSG_CONTENT_SIZE -> {
        val heightPx = data.getInt("heightPx", 0)
        if (heightPx > 0) listener?.onContentHeight(ref, ceil(heightPx / resources.displayMetrics.density.coerceAtLeast(1f)).toInt())
      }
      MSG_FIRST_FRAME -> onFirstFrame(current)
      MSG_MOUNT_ERROR -> {
        val code = data.getString("code", "RUNTIME_ERROR")
        val message = data.getString("message", "NSH runtime error")
        if (current.drawn) listener?.onFailed(ref, code, message) else refuse(code, message)
      }
      MSG_MOUNT_REPLY -> onMountReply(current, data)
    }
  }

  private fun onMountReply(current: Mount, data: Bundle) {
    val ref = current.identity.presentationRef
    if (!data.getBoolean("ok", false)) {
      mount = null
      val code = data.getString("code", MOUNT_FAILED)
      if (code == ARTIFACT_OUTDATED) {
        requestRecompilation()
        // The card is only late: it is mounted once it is compiled again.
        if (scheduleMountRetry(delayMs = RECOMPILE_CHECK_MS)) {
          listener?.onRecompiling(ref)
          return
        }
      }
      val message = data.getString("message", "Unable to mount NSH view")
      if (code == MOUNT_FAILED) refuse(code, message) else listener?.onFailed(ref, code, message)
      return
    }
    val pkg = data.surfacePackage()
    if (pkg == null) {
      mount = null
      scheduleMountRetry(delayMs = 150L)
      listener?.onFailed(ref, "NO_SURFACE_PACKAGE", null)
      return
    }
    attempts = Attempts()
    if (Build.VERSION.SDK_INT >= 35) current.inputToken = pkg.inputTransferToken
    surfaceView.setChildSurfacePackage(pkg)
    current.attached = true
    mainHandler.removeCallbacks(firstFrameDeadline)
    mainHandler.postDelayed(firstFrameDeadline, FIRST_FRAME_MS)
  }

  private fun onFirstFrame(current: Mount) {
    if (current.drawn) return
    current.drawn = true
    hostLosses = 0
    mainHandler.removeCallbacks(firstFrameDeadline)
    shown?.project?.let { project ->
      remember(project)
      worker.execute { reports.mounted(project) }
    }
    listener?.onMounted(current.identity.presentationRef, current.identity.key)
  }

  private fun onFirstFrameDeadline() {
    val current = mount?.takeIf { it.attached && !it.drawn } ?: return
    // A view nobody sees need not draw, which says nothing about the project. A hidden window has no surface.
    if (isShown) refuse("FIRST_FRAME_TIMEOUT", "${current.identity.presentationRef} did not draw in $FIRST_FRAME_MS ms")
    else mainHandler.postDelayed(firstFrameDeadline, FIRST_FRAME_MS)
  }

  /** The shown project ended before it drew: the version before it takes its place, or its owner is told. */
  private fun refuse(code: String, message: String) {
    val ended = shown ?: return
    endSession()
    refused = true
    worker.execute {
      val stable = reports.failed(ended.project, code, message)
      mainHandler.post {
        val current = shown?.takeIf { it.mountKey == ended.mountKey } ?: return@post
        if (stable == null) {
          listener?.onFailed(ended.project.presentationRef, code, message)
          return@post
        }
        rollback = Rollback(ended.project, stable)
        display(current.copy(project = stable))
        listener?.onRolledBack(code, stable)
      }
    }
  }

  /** Once for these [attempts], unless Taku Assistant did not take it: then the next answer asks again. */
  private fun requestRecompilation() {
    val project = shown?.project ?: return
    val requested = attempts.recompilationRequested
    if (!requested.compareAndSet(false, true)) return
    worker.execute { if (!reports.outdated(project)) requested.set(false) }
  }

  private val Bundle.actionRequestId get() = getString("actionRequestId").orEmpty()

  private fun Bundle.surfacePackage(): SurfaceControlViewHost.SurfacePackage? =
    getParcelable("surfacePackage", SurfaceControlViewHost.SurfacePackage::class.java)

  /**
   * Runs an action the card's script asked for. The script is the card author's code and can ask at
   * any moment, so only the user having just activated this card lets one through.
   */
  private fun runCardAction(card: Mount, data: Bundle) {
    val requestId = data.actionRequestId
    val actionId = data.getString("actionId").orEmpty()
    val valuesJson = data.getString("valuesJson").orEmpty().ifBlank { "{}" }
    val handler = actions
    if (handler == null || actionId.isEmpty()) {
      replyToAction(requestId, NshActionReply.refused("ACTION_UNSUPPORTED", "No host action handler for ${card.identity.presentationRef}"))
      return
    }
    if (!card.attached || !card.touches.admit(UserActivation.from(data))) {
      replyToAction(requestId, NshActionReply.refused("USER_GESTURE_REQUIRED", "A card action needs the user's touch on the card"))
      return
    }
    worker.execute {
      val reply = runCatching { handler.run(actionId, valuesJson) }
        .getOrElse { NshActionReply.refused("ACTION_FAILED", it.message ?: "Action dispatch failed") }
      mainHandler.post { replyToAction(requestId, reply) }
    }
  }

  private fun replyToAction(requestId: String, reply: NshActionReply) = send(MSG_HOST_ACTION_REPLY) {
    putString("actionRequestId", requestId)
    putBoolean("ok", reply.ok)
    putString("code", reply.code)
    putString("message", reply.message)
    putString("resultJson", reply.resultJson)
  }

  /** Gives the gesture that just started to the card's own window; false keeps it in this one. */
  private fun handGestureTo(card: Mount): Boolean {
    if (Build.VERSION.SDK_INT < 35) return false
    val hostToken = surfaceView.rootSurfaceControl?.inputTransferToken ?: return false
    val childToken = card.inputToken ?: return false
    return runCatching {
      context.getSystemService(WindowManager::class.java)?.transferTouchGesture(hostToken, childToken) == true
    }.getOrDefault(false)
  }

  private fun placeSurface(onTop: Boolean) {
    if (onTop == surfaceOnTop) return
    surfaceOnTop = onTop
    // The order is read when the surface view attaches.
    removeView(surfaceView)
    surfaceView.setZOrderOnTop(onTop)
    surfaceView.holder.setFormat(PixelFormat.TRANSLUCENT)
    addView(surfaceView)
  }

  private fun ensureBound() {
    if (bound) return
    val intent = Intent().setComponent(ComponentName(HOST_PACKAGE, "$HOST_PACKAGE.InlineRenderService"))
    bound = runCatching {
      context.applicationContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }.onFailure { Log.w(TAG, "bindService to $HOST_PACKAGE failed: ${it.message}", it) }.getOrDefault(false)
    if (bound) return
    // A refused bind still registers the connection.
    runCatching { context.applicationContext.unbindService(connection) }
    Log.w(TAG, "InlineRenderService of $HOST_PACKAGE is unavailable")
    shown?.let { listener?.onFailed(it.project.presentationRef, "BIND_FAILED", null) }
  }

  private fun unbind() {
    if (bound) runCatching { context.applicationContext.unbindService(connection) }
    bound = false
    serviceMessenger = null
  }

  private fun onConnectionLost(retryDelayMs: Long) {
    val project = shown?.project
    val undrawn = mount?.takeIf { it.attached && !it.drawn } != null && project != null && !hasDrawn(project)
    unbind()
    mount = null
    // One loss may be another card's doing, or an update of the render host; the same end twice is this project's.
    if (undrawn && ++hostLosses >= MAX_HOST_LOSSES) refuse("RENDER_HOST_CRASHED", "The render host ended $hostLosses times before the project drew")
    else scheduleMountRetry(retryDelayMs)
  }

  private fun cancelMountRetry() {
    retryRunnable?.let { mainHandler.removeCallbacks(it) }
    retryRunnable = null
  }

  /** False when the view shows nothing to retry, or has retried enough. */
  private fun scheduleMountRetry(delayMs: Long): Boolean {
    if (!isAttachedToWindow || !surfaceReady || shown == null || refused || attempts.retries >= MAX_MOUNT_RETRIES) return false
    cancelMountRetry()
    attempts.retries += 1
    val task = Runnable {
      retryRunnable = null
      maybeMount(force = true)
    }
    retryRunnable = task
    mainHandler.postDelayed(task, delayMs)
    return true
  }

  private fun maybeMount(force: Boolean) {
    val target = shown ?: return
    if (!surfaceReady || refused) return
    if (serviceMessenger == null) {
      ensureBound()
      if (bound) scheduleMountRetry(delayMs = 80L)
      return
    }
    @Suppress("DEPRECATION")
    val hostToken = surfaceView.hostToken
    val hostInputTransferToken = if (Build.VERSION.SDK_INT >= 35) surfaceView.rootSurfaceControl?.inputTransferToken else null
    val width = surfaceView.width
    val height = surfaceView.height
    if ((hostToken == null && hostInputTransferToken == null) || width <= 0 || height <= 0) {
      scheduleMountRetry(delayMs = 60L)
      return
    }
    if (!force && mount != null) return
    cancelMountRetry()
    val identity = MountIdentity(target.project.presentationRef, instanceId, ++mountCount)
    mount = Mount(identity)
    val sent = send(MSG_MOUNT) {
      identity.writeTo(this)
      target.ground.writeTo(this)
      putString("artifactKey", target.project.artifactKey)
      if (hostToken != null) putBinder("hostToken", hostToken)
      if (hostInputTransferToken != null) putParcelable("hostInputTransferToken", hostInputTransferToken)
      putInt("displayId", display?.displayId ?: Display.DEFAULT_DISPLAY)
      putInt("width", width)
      putInt("height", height)
      putString("projectId", target.project.projectId)
      putLong("projectRevision", target.project.projectRevision)
      putString("surface", target.surface.wire)
      putString("paramsJson", target.project.paramsJson)
      putString("grantsJson", target.grantsJson)
    }
    if (!sent) onConnectionLost(retryDelayMs = 150L)
  }

  private fun sendRelayout(width: Int, height: Int) = sendToSession(MSG_RELAYOUT) {
    putInt("width", width)
    putInt("height", height)
  }

  private fun sendData(dataJson: String) = sendToSession(MSG_PUSH_DATA) {
    putLong("dataRevision", System.currentTimeMillis())
    putString("dataJson", dataJson)
  }

  /** Tells the render host to drop this view's session; the service and the project stay. */
  private fun endSession() {
    cancelMountRetry()
    mainHandler.removeCallbacks(firstFrameDeadline)
    sendToSession(MSG_RELEASE) {}
    mount = null
  }

  private fun dropSurfacePackage() {
    if (Build.VERSION.SDK_INT >= 36) surfaceView.clearChildSurfacePackage()
  }

  private fun sendToSession(what: Int, fill: Bundle.() -> Unit) {
    val identity = mount?.identity ?: return
    send(what) {
      identity.writeTo(this)
      fill()
    }
  }

  /** False when the service has gone away. */
  private fun send(what: Int, fill: Bundle.() -> Unit): Boolean {
    val messenger = serviceMessenger ?: return false
    val message = Message.obtain(null, what).apply {
      // The session keeps the messenger it was mounted with; nothing else is answered.
      if (what == MSG_MOUNT) replyTo = replyMessenger
      data = Bundle().apply(fill)
    }
    return runCatching { messenger.send(message) }.onFailure { Log.w(TAG, "message $what was not sent: ${it.message}") }.isSuccess
  }

  private companion object {
    val worker = Executors.newCachedThreadPool()
    const val TAG = "NshGenUiHostView"
    const val HOST_PACKAGE = "org.agentos.nshgenui"
    const val MOUNT_FAILED = "MOUNT_FAILED"
    const val MAX_MOUNT_RETRIES = 15
    const val MAX_HOST_LOSSES = 2
    const val FIRST_FRAME_MS = 8_000L
    const val RECOMPILE_CHECK_MS = 2_000L
    private const val MAX_REMEMBERED = 256

    /** What has drawn in this process: the render host ending under it later is not its doing. */
    private val drawn = object : LinkedHashMap<String, Unit>() {
      override fun removeEldestEntry(eldest: Map.Entry<String, Unit>) = size > MAX_REMEMBERED
    }

    private val NshProject.drawnKey get() = "$presentationRef $projectId@$projectRevision $artifactKey"
    fun hasDrawn(project: NshProject) = synchronized(drawn) { project.drawnKey in drawn }
    fun remember(project: NshProject) = synchronized(drawn) { drawn[project.drawnKey] = Unit }
  }
}
