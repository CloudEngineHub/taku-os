package org.agentos.agent.shared.nsh

import android.os.SystemClock
import android.view.MotionEvent

/**
 * Remembers whether the user just touched a card, the way a browser's transient activation does:
 * a touch admits one action within [WINDOW_MS], and the action uses it up.
 *
 * The host sees a gesture begin and then hands it to the card's own window, so the CANCEL that
 * follows a hand-over is not a cancelled touch. A CANCEL without one means a list or pager took the
 * gesture to scroll.
 */
internal class NshTouchGate(private val now: () -> Long = SystemClock::uptimeMillis) {
  private var touchedAt: Long? = null
  private var handedOver = false

  fun onTouch(actionMasked: Int) {
    when (actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        touchedAt = now()
        handedOver = false
      }
      // Lifting the finger is when a tap acts; it renews the touch unless an action already used it.
      MotionEvent.ACTION_UP -> if (touchedAt != null) touchedAt = now()
      MotionEvent.ACTION_CANCEL -> if (!handedOver) clear()
    }
  }

  fun onHandedOver() {
    handedOver = true
  }

  /** Whether an action may run now; a true answer spends the touch. */
  fun takeTouch(): Boolean {
    val at = touchedAt ?: return false
    clear()
    return now() - at <= WINDOW_MS
  }

  fun clear() {
    touchedAt = null
    handedOver = false
  }

  companion object {
    const val WINDOW_MS = 5_000L
  }
}
