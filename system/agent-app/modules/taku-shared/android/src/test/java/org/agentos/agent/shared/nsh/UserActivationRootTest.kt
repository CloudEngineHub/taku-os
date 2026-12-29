package org.agentos.agent.shared.nsh

import android.app.Activity
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import org.agentos.genui.UserActivation
import org.agentos.nshgenui.activation.UserActivationRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The card's own window (system/nsh-genui) with a view that takes presses the way NSH's do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class UserActivationRootTest {
  private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
  private val root = UserActivationRoot(activity)
  private val button = View(activity)
  private val slop = ViewConfiguration.get(activity).scaledTouchSlop
  /** What the script found when the press reached it. */
  private val seenByScript = mutableListOf<UserActivation?>()

  /** NSH answers an accessibility click itself: no `performClick`, no click event. */
  private inner class NshDelegate : View.AccessibilityDelegate() {
    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
      if (action != AccessibilityNodeInfo.ACTION_CLICK) return super.performAccessibilityAction(host, action, args)
      seenByScript += root.takeActivation()
      return true
    }
  }

  @Before fun show() {
    root.addView(button, FrameLayout.LayoutParams(400, 300))
    activity.setContentView(root, FrameLayout.LayoutParams(400, 300))
    settle()
  }

  private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

  private fun touch(vararg steps: Pair<Int, Float>) {
    val at = SystemClock.uptimeMillis()
    for ((action, x) in steps) MotionEvent.obtain(at, at, action, x, 50f, 0).let { root.dispatchTouchEvent(it); it.recycle() }
    settle()
  }

  private fun key(action: Int, code: Int, flags: Int = 0) {
    val at = SystemClock.uptimeMillis()
    root.dispatchKeyEvent(KeyEvent(at, at, action, code, 0, 0, 0, 0, flags))
  }

  private fun enableAccessibility() {
    shadowOf(activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
    nextFrame()
  }

  private fun nextFrame() {
    root.viewTreeObserver.dispatchOnPreDraw()
  }

  @Test fun aTapIsOneActivationAndTheScriptCanUseItWhileItIsHandled() {
    button.setOnClickListener { seenByScript += root.takeActivation() }
    touch(MotionEvent.ACTION_DOWN to 50f, MotionEvent.ACTION_UP to 50f)
    assertNotNull(seenByScript.single())
    assertNull(root.takeActivation())
  }

  @Test fun aTapIsStillOneActivationWhileAnAccessibilityServiceRuns() {
    enableAccessibility()
    button.setOnClickListener { seenByScript += root.takeActivation() }
    nextFrame()
    touch(MotionEvent.ACTION_DOWN to 50f, MotionEvent.ACTION_UP to 50f)
    assertNotNull(seenByScript.single())
    assertNull(root.takeActivation())
  }

  @Test fun aFingerDownASwipeASecondFingerAndACancelledGestureAreNot() {
    touch(MotionEvent.ACTION_DOWN to 50f)
    assertNull(root.takeActivation())
    touch(MotionEvent.ACTION_MOVE to 51f + slop, MotionEvent.ACTION_UP to 51f + slop)
    assertNull(root.takeActivation())
    touch(MotionEvent.ACTION_DOWN to 50f, MotionEvent.ACTION_POINTER_DOWN to 50f, MotionEvent.ACTION_UP to 50f)
    assertNull(root.takeActivation())
    touch(MotionEvent.ACTION_DOWN to 50f, MotionEvent.ACTION_CANCEL to 50f)
    assertNull(root.takeActivation())
  }

  /** [steps] from 50, 50; the button claims the gesture after the ones in [claims], or lets go of it. */
  private fun drag(vararg steps: Pair<Float, Float>, claims: Map<Int, Boolean> = emptyMap()): Int {
    var given = 0
    root.onPageScroll = { given++ }
    button.isClickable = true
    val at = SystemClock.uptimeMillis()
    fun send(action: Int, x: Float, y: Float) = MotionEvent.obtain(at, at, action, 50f + x, 50f + y, 0).let { root.dispatchTouchEvent(it); it.recycle() }
    send(MotionEvent.ACTION_DOWN, 0f, 0f)
    steps.forEachIndexed { step, (x, y) ->
      claims[step]?.let { claim -> button.setOnTouchListener { view, _ -> view.parent.requestDisallowInterceptTouchEvent(claim); false } }
      send(MotionEvent.ACTION_MOVE, x, y)
    }
    button.setOnTouchListener(null)
    send(MotionEvent.ACTION_UP, steps.last().first, steps.last().second)
    return given
  }

  @Test fun aFingerThatGoesUpOrDownScrollsThePageOnce() {
    val far = slop + 1f
    assertEquals(1, drag(0f to far, 0f to 3 * far))
    assertEquals(1, drag(far / 2 to -far))
    assertNull("and activates nothing", root.takeActivation())
    assertEquals("a tap is the card's", 0, drag(0f to slop / 2f))
    assertEquals("and so is what sets off sideways", 0, drag(far to far / 2, far to 5 * far))
  }

  @Test fun whatTheCardFollowsItselfScrollsNoPage() {
    val far = slop + 1f
    assertEquals("a slider or a list with more to show", 0, drag(0f to far, 0f to 3 * far, claims = mapOf(0 to true)))
    assertEquals("the list is at its end", 1, drag(0f to far, 0f to 3 * far, claims = mapOf(0 to true, 1 to false)))
    assertEquals("the next gesture is claimed anew", 1, drag(0f to far))
  }

  @Test fun anActivationIsNumberedAndExpires() {
    touch(MotionEvent.ACTION_DOWN to 50f, MotionEvent.ACTION_UP to 50f)
    assertEquals(1L, root.takeActivation()!!.number)
    touch(MotionEvent.ACTION_DOWN to 50f, MotionEvent.ACTION_UP to 50f)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(UserActivation.WINDOW_MS + 1))
    assertNull(root.takeActivation())
    touch(MotionEvent.ACTION_DOWN to 50f, MotionEvent.ACTION_UP to 50f)
    assertEquals(3L, root.takeActivation()!!.number)
  }

  @Test fun aConfirmKeyPressedAndReleasedIsAnActivation() {
    key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
    assertNull(root.takeActivation())
    key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)
    assertNotNull(root.takeActivation())
  }

  @Test fun otherKeysAndIncompletePressesAreNot() {
    key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)
    key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A)
    key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)
    key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE)
    key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE, KeyEvent.FLAG_CANCELED)
    assertNull(root.takeActivation())
  }

  @Test fun anAccessibilityClickIsAnActivationAlsoAfterNshReplacesItsDelegate() {
    button.accessibilityDelegate = NshDelegate()
    enableAccessibility()
    assertTrue(button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
    button.accessibilityDelegate = NshDelegate()
    nextFrame()
    assertTrue(button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
    assertEquals(listOf(1L, 2L), seenByScript.map { it?.number })
  }

  @Test fun anotherAccessibilityActionOrAClickOnlyTheScriptMadeIsNot() {
    enableAccessibility()
    button.setOnClickListener { seenByScript += root.takeActivation() }
    nextFrame()
    button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    button.performClick()
    assertEquals(listOf<UserActivation?>(null), seenByScript)
  }
}
