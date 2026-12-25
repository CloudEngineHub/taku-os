package org.agentos.agent.shared.nsh

import android.app.Activity
import android.content.ComponentName
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import android.view.MotionEvent
import android.view.SurfaceView
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSurfaceView
import java.time.Duration

/** Robolectric windows have no input channel, so the surface has no token of its own to embed with. */
@Implements(SurfaceView::class)
class TokenSurfaceView : ShadowSurfaceView() {
  @Implementation fun getHostToken(): IBinder = Binder()
}

/** The host view against a stand-in render service that records what it is sent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, shadows = [TokenSurfaceView::class])
class NshGenUiHostViewTest {
  private class Sent(val what: Int, val data: Bundle, val replyTo: Messenger?)

  private val sent = mutableListOf<Sent>()
  private val service = Messenger(object : Handler(Looper.getMainLooper()) {
    override fun handleMessage(msg: Message) { sent += Sent(msg.what, Bundle(msg.data), msg.replyTo) }
  })
  private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
  private val host = NshGenUiHostView(activity)
  private val ran = mutableListOf<String>()
  private val events = mutableListOf<String>()

  private val card = NshProject("feed:a", "key-1", "taku.sample", 1L, """{"n":1}""")
  private val mounts get() = sent.filter { it.what == MOUNT }
  private val releases get() = sent.filter { it.what == RELEASE }

  @Before fun mountCard() {
    shadowOf(activity.application).setComponentNameAndServiceForBindService(
      ComponentName("org.agentos.nshgenui", "org.agentos.nshgenui.InlineRenderService"), service.binder)
    activity.setContentView(host, FrameLayout.LayoutParams(400, 300))
    listen()
    host.show(card, NshSurface.FEED)
    val surface = host.getChildAt(0) as SurfaceView
    settle()
    val callbacks = shadowOf(surface).fakeSurfaceHolder.callbacks
    callbacks.forEach { it.surfaceCreated(surface.holder) }
    callbacks.forEach { it.surfaceChanged(surface.holder, 0, surface.width, surface.height) }
    settle()
  }

  private fun listen() {
    host.actions = NshCardActions { action, _ -> synchronized(ran) { ran += action }; NshActionReply(ok = true) }
    host.listener = object : NshGenUiHostView.Listener {
      override fun onMounted(presentationRef: String, mountId: String) { events += "mounted $presentationRef" }
      override fun onFailed(presentationRef: String, code: String, message: String?) { events += "failed $presentationRef $code" }
      override fun onContentHeight(presentationRef: String, heightDp: Int) { events += "height $presentationRef $heightDp" }
    }
  }

  private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

  /** The render service speaking to the mounted host. */
  private fun reply(what: Int, ref: String = "feed:a", fill: Bundle.() -> Unit = {}) {
    mounts.first().replyTo!!.send(Message.obtain(null, what).apply {
      data = Bundle().apply {
        putString("presentationRef", ref)
        putString("instanceId", mounts.first().data.getString("instanceId"))
        fill()
      }
    })
    settle()
  }

  private fun scriptActs(ref: String = "feed:a"): Bundle {
    val before = sent.size
    reply(HOST_ACTION, ref) { putString("actionRequestId", "r"); putString("actionId", "open") }
    val deadline = System.currentTimeMillis() + 5_000
    while (sent.drop(before).none { it.what == HOST_ACTION_REPLY } && System.currentTimeMillis() < deadline) { Thread.sleep(5); settle() }
    return sent.drop(before).single { it.what == HOST_ACTION_REPLY }.data
  }

  private fun touch(vararg actions: Int) {
    val at = SystemClock.uptimeMillis()
    for (action in actions) MotionEvent.obtain(at, at, action, 50f, 50f, 0).let { host.dispatchTouchEvent(it); it.recycle() }
  }

  @Test fun mountsTheProjectItShows() {
    val mount = mounts.last().data
    assertEquals("feed:a", mount.getString("presentationRef"))
    assertEquals("key-1", mount.getString("artifactKey"))
    assertEquals("feed", mount.getString("surface"))
    assertEquals("""{"n":1}""", mount.getString("paramsJson"))
    assertEquals(400, mount.getInt("width"))
  }

  @Test fun aScriptActingWithoutATouchIsRefused() {
    val answer = scriptActs()
    assertFalse(answer.getBoolean("ok"))
    assertEquals("USER_GESTURE_REQUIRED", answer.getString("code"))
    assertTrue(ran.isEmpty())
  }

  @Test fun aTapAdmitsOneAction() {
    touch(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)
    assertTrue(scriptActs().getBoolean("ok"))
    assertEquals("USER_GESTURE_REQUIRED", scriptActs().getString("code"))
    assertEquals(listOf("open"), ran)
  }

  @Test fun aTouchTheListTookToScrollAdmitsNothing() {
    touch(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)
    assertEquals("USER_GESTURE_REQUIRED", scriptActs().getString("code"))
  }

  @Test fun aTouchDoesNotCarryOverToTheNextCard() {
    touch(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)
    host.show(card.copy(presentationRef = "feed:b", artifactKey = "key-2"), NshSurface.FEED)
    settle()
    assertEquals("CARD_REPLACED", scriptActs("feed:a").getString("code"))
    assertEquals("USER_GESTURE_REQUIRED", scriptActs("feed:b").getString("code"))
    assertTrue(ran.isEmpty())
  }

  @Test fun aSurfaceWithoutActionsSaysSo() {
    host.actions = null
    touch(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)
    assertEquals("ACTION_UNSUPPORTED", scriptActs().getString("code"))
  }

  @Test fun heightAndErrorsNeedNoTouch() {
    reply(CONTENT_SIZE) { putInt("heightPx", 240) }
    reply(MOUNT_ERROR) { putString("code", "RUNTIME_ERROR") }
    assertEquals(listOf("height feed:a 240", "failed feed:a RUNTIME_ERROR"), events)
  }

  @Test fun newDataIsPushedWithoutMountingAgain() {
    val before = mounts.size
    host.show(card.copy(paramsJson = """{"n":2}"""), NshSurface.FEED)
    settle()
    assertEquals(before, mounts.size)
    assertEquals("""{"n":2}""", sent.last { it.what == PUSH_DATA }.data.getString("dataJson"))
  }

  @Test fun aNewRevisionMountsAgainAndShowingTheSameDoesNothing() {
    val before = mounts.size
    host.show(card.copy(), NshSurface.FEED)
    settle()
    assertEquals(before, mounts.size)
    host.show(card.copy(projectRevision = 2L), NshSurface.FEED)
    settle()
    assertEquals(before + 1, mounts.size)
  }

  @Test fun clearReleasesTheSessionAndTheViewCanBeUsedAgain() {
    host.clear()
    settle()
    assertEquals("feed:a", releases.last().data.getString("presentationRef"))
    assertNull(host.listener)
    assertEquals(1, shadowOf(activity.application).unboundServiceConnections.size)

    val before = mounts.size
    listen()
    host.show(card.copy(presentationRef = "feed:b"), NshSurface.FEED)
    settle()
    assertEquals(before + 1, mounts.size)
    assertEquals("feed:b", mounts.last().data.getString("presentationRef"))
  }

  @Test fun leavingTheWindowReleasesTheSession() {
    (host.parent as FrameLayout).removeView(host)
    settle()
    assertEquals("feed:a", releases.last().data.getString("presentationRef"))
    assertEquals(1, shadowOf(activity.application).unboundServiceConnections.size)
  }

  private companion object {
    const val MOUNT = 1
    const val PUSH_DATA = 4
    const val RELEASE = 5
    const val CONTENT_SIZE = 6
    const val HOST_ACTION = 7
    const val HOST_ACTION_REPLY = 8
    const val MOUNT_ERROR = 9
  }
}
