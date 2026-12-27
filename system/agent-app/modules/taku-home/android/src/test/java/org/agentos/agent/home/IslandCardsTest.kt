package org.agentos.agent.home

import org.agentos.agent.home.island.IslandCards
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class IslandCardsTest {
  private enum class Event { NewShowing, Retry, UserCloses, Refresh, ReadsFail, Refuses, OtherCard }

  /** SystemUI, and a Home that asks it the way `SystemIslandBridge.requestKey` does. */
  private class World {
    val cards = IslandCards()
    var open: String? = null
    var readsFail = false
    var refuses = false
    /** The card asked for last, which is the one that is asked for again. */
    var card = "result"
    var showing: Any? = null
    val sent = HashMap<Any, Int>()

    fun read(): Boolean {
      cards.read(if (readsFail) null else JSONObject().put("ok", true)
        .put("presentation", JSONObject().put("card", open?.let { JSONObject().put("key", it) } ?: JSONObject.NULL)))
      return !readsFail
    }

    fun expand(key: String, showing: Any) {
      val visible = key.takeIf { read() }
      if (cards.done(visible, showing) || visible == null || refuses) return
      open = key
      sent.merge(showing, 1, Int::plus)
      cards.expanded(key, showing)
      assertEquals("accepted is open", key, cards.open)
    }

    fun happen(event: Event) {
      val before = cards.snapshots.value
      when (event) {
        Event.NewShowing -> { card = "result"; showing = Any(); expand(card, showing!!) }
        Event.Retry -> if (card == "result" || open != "result") showing?.let { expand(card, it) }
        Event.UserCloses -> open = null
        Event.Refresh -> if (!read()) assertEquals("a failed read says nothing", before, cards.snapshots.value)
        Event.ReadsFail -> readsFail = !readsFail
        Event.Refuses -> refuses = !refuses
        // Another conversation's card is asked for only once the result's is known to be closed.
        Event.OtherCard -> if (cards.snapshots.value != null && cards.open != "result") {
          assertNotEquals("the open result would be covered", "result", open)
          card = "other"; showing = Any(); expand(card, showing!!)
        }
      }
      assertTrue("a showing is expanded once", sent.values.all { it == 1 })
      if (open == "result") assertEquals("an open card is never taken for closed", "result", cards.open)
    }
  }

  @Test fun aCardOpensOnceAndIsNeverCoveredInEveryOrderOfSevenEvents() {
    val events = Event.entries
    var orders = 0
    for (n in 0 until Math.pow(events.size.toDouble(), 7.0).toInt()) {
      val order = generateSequence(n) { it / events.size }.take(7).map { events[it % events.size] }.toList()
      try { World().run { order.forEach(::happen) } }
      catch (failure: AssertionError) { throw AssertionError("$order: ${failure.message}", failure) }
      orders++
    }
    println("IslandCards: $orders orders")
  }

  @Test fun aCardThatIsAlreadyOpenIsNotAskedForAgain() {
    val cards = IslandCards()
    val showing = Any()
    cards.read(JSONObject("""{"presentation":{"card":{"key":"result"}}}"""))
    assertTrue(cards.done("result", showing))
    cards.read(JSONObject("""{"presentation":{"card":null}}"""))
    assertTrue("the user put it away since", cards.done("result", showing))
    assertFalse(cards.done("result", Any()))
  }
}
