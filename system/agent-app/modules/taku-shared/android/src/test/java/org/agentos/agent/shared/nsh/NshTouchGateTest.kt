package org.agentos.agent.shared.nsh

import android.view.MotionEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NshTouchGateTest {
  private var time = 1_000L
  private val gate = NshTouchGate { time }

  @Test fun anActionWithoutATouchIsRefused() = assertFalse(gate.takeTouch())

  @Test fun aTouchHandedToTheCardAdmitsOneAction() {
    gate.onTouch(MotionEvent.ACTION_DOWN)
    gate.onHandedOver()
    gate.onTouch(MotionEvent.ACTION_CANCEL)
    time += 120
    assertTrue(gate.takeTouch())
    assertFalse("the touch was used up", gate.takeTouch())
  }

  @Test fun liftingTheFingerDoesNotRenewATouchAnActionUsed() {
    gate.onTouch(MotionEvent.ACTION_DOWN)
    assertTrue(gate.takeTouch())
    gate.onTouch(MotionEvent.ACTION_UP)
    assertFalse(gate.takeTouch())
  }

  @Test fun theWindowCountsFromLiftingTheFinger() {
    gate.onTouch(MotionEvent.ACTION_DOWN)
    time += NshTouchGate.WINDOW_MS + 1
    gate.onTouch(MotionEvent.ACTION_UP)
    time += NshTouchGate.WINDOW_MS
    assertTrue(gate.takeTouch())
  }

  @Test fun anOldTouchIsRefused() {
    gate.onTouch(MotionEvent.ACTION_DOWN)
    time += NshTouchGate.WINDOW_MS + 1
    assertFalse(gate.takeTouch())
  }

  @Test fun scrollingTheListOverACardIsNotATouchOnIt() {
    gate.onTouch(MotionEvent.ACTION_DOWN)
    gate.onTouch(MotionEvent.ACTION_CANCEL)
    assertFalse(gate.takeTouch())
  }
}
