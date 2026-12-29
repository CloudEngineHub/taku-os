package org.agentos.agent.home.ui

import androidx.compose.animation.core.VectorConverter
import androidx.compose.ui.unit.IntOffset
import org.agentos.agent.home.feed.FeedCard
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FeedMotionTest {
  private fun card(id: String, span: String = "full", surface: String = "card") = FeedCard.parse(JSONObject("""
    {"schema":"taku.feed-card/1","id":"$id","source":{"id":"agent","app":"Notes"},"summary":"$id",
     "layout":{"span":"$span","surface":"$surface"},"pin":{"label":"$id","icon":{"kind":"pixel","glyph":"chat"}},
     "ui":{"catalog":"taku-nsh-1","project":{"projectId":"taku.test","projectRevision":1,"artifactKey":"key"}}}
  """))

  @Test fun onlySquaresStandSideBySide() {
    val cards = listOf(card("a", "half"), card("b", "half", "control"), card("c", "half"), card("d", "half", "media"), card("e"))
    assertEquals(listOf("a", "b", "c|d", "e"), rows(cards).map { it.key })
    assertEquals(4, feedIndex(cards, "d"))
  }

  @Test fun aRowIsNewOnceAndOnlyAboveOneThatWasThere() {
    val arrivals = FeedArrivals()
    arrivals.update(rows(listOf(card("a"), card("b"))))
    assertFalse("the first page", arrivals.take("a"))
    arrivals.update(rows(listOf(card("new"), card("a"), card("b"), card("older"))))
    assertFalse("a page loaded below", arrivals.take("older"))
    assertTrue(arrivals.take("new"))
    assertFalse("scrolled away and back", arrivals.take("new"))
  }

  @Test fun rowsThatMakeRoomGoAStepTooFarAndComeBackEitherWay() {
    val spec = MakeRoom(past = 4f).vectorize(IntOffset.VectorConverter)
    val still = IntOffset.VectorConverter.convertToVector(IntOffset.Zero)
    fun at(ms: Long, from: Int) = IntOffset.VectorConverter.convertFromVector(
      spec.getValueFromNanos(ms * 1_000_000, IntOffset.VectorConverter.convertToVector(IntOffset(0, from)), still, still)).y
    for (way in listOf(-1, 1)) {
      assertEquals(200 * way, at(0, 200 * way))
      assertEquals(-4 * way, at(265, 200 * way))
      assertEquals(0, at(340, 200 * way))
    }
    assertEquals(340_000_000L, spec.getDurationNanos(still, still, still))
  }
}
