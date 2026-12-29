package org.agentos.agent.home.ui

import android.os.Looper
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.agentos.agent.home.design.TakuTheme
import org.agentos.agent.home.feed.FeedOrigin
import org.agentos.agent.home.feed.FeedRepository
import org.agentos.agent.shared.nsh.NshGenUiHostView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import kotlin.math.abs

/** Where the rows of the Feed stand, frame by frame. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, qualifiers = "w412dp-h1600dp")
class FeedPageTest {
  private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
  private val scope = MainScope()
  private val repo = FeedRepository(activity.get(), emptyList()) { JSONObject("""{"cards":[]}""") }
  private val controller = HomeController(activity.get(), repo, ReactCardPool(activity.get()), scope)
  private val density = activity.get().resources.displayMetrics.density
  private var onScreen by mutableStateOf(true)

  private fun publish(id: String, rank: Double, surface: String = "card") = repo.publishCard(JSONObject("""
    {"schema":"taku.feed-card/1","id":"$id","rank":$rank,"source":{"id":"agent","app":"Notes"},"summary":"$id",
     "layout":{"span":"full","surface":"$surface"},"pin":{"label":"$id","icon":{"kind":"pixel","glyph":"chat"}},
     "ui":{"catalog":"taku-nsh-1","project":{"projectId":"taku.$id","projectRevision":1,"artifactKey":"key"}}}
  """), FeedOrigin.GUI)

  private fun views(view: View): List<View> =
    listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } } ?: emptyList())

  private fun frame() {
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    // Compose lays out while drawing when its own size stays, and Robolectric does not draw.
    views(activity.get().window.decorView).filterIsInstance<RootForTest>().forEach { it.measureAndLayoutForTest() }
  }
  private fun hosts() = views(activity.get().window.decorView).filterIsInstance<NshGenUiHostView>().toSet()
  private fun top(id: String) = controller.bounds(id)!!.top / density
  private fun gap(above: String, below: String) = (controller.bounds(below)!!.top - controller.bounds(above)!!.bottom) / density

  @Before fun showTwoCards() {
    ShadowChoreographer.setPaused(true)
    ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    publish("a", 2.0)
    publish("b", 1.0)
    activity.get().setContent {
      TakuTheme {
        CompositionLocalProvider(LocalPageOnScreen provides onScreen) {
          FeedPage(repo.state.collectAsState().value, controller, null, LazyListState(), 0.dp, 0.dp)
        }
      }
    }
    repeat(40) { frame() }
  }

  @After fun close() {
    repeat(40) { frame() }
    activity.pause().stop().destroy()
    scope.cancel()
    frame()
    ShadowChoreographer.setPaused(false)
  }

  @Test fun theCardBelowKeepsItsDistanceWhileOneGrowsAndShrinks() {
    for (height in listOf(420f, 160f)) {
      val before = top("b")
      repo.setHeight("a", height)
      val tops = List(30) { frame(); assertEquals(16f, gap("a", "b"), 1f); top("b") }
      assertTrue("it takes a moment", tops.any { it != before && it != tops.last() })
      assertEquals(height - (tops.last() - top("a") - 16f - 24f), 0f, 1f)
    }
  }

  @Test fun aNewCardMakesRoomForItselfWithASmallStepTooFar() {
    val before = top("a")
    publish("new", 3.0)
    val tops = List(30) { frame(); assertEquals(16f, gap("a", "b"), 1f); top("a") }
    assertTrue("from where it was", tops.first() - before < 60f)
    assertEquals(16f, gap("new", "a"), 1f)
    assertEquals("past its place and back", 2f, tops.max() - tops.last(), 1f)
  }

  /** Its surface would show through the holes of the cards below, which look empty then. */
  @Test fun aNewCardIsNeverSeenBeyondTheRoomItHasAndTheOthersStayAsTheyAre() {
    val there = hosts()
    val padding = 12 * density
    publish("new", 3.0)
    val seen = List(30) {
      frame()
      assertTrue("the cards below are the same views", hosts().containsAll(there))
      val host = (hosts() - there).singleOrNull() ?: return@List null
      val frame = controller.bounds("new")!!
      assertTrue("$frame", frame.isEmpty || frame.bottom <= controller.bounds("a")!!.top)
      assertTrue("its surface waits for all of its room", host.concealed || gap("new", "a") == 16f && host.visiblePart == null)
      val part = host.visiblePart ?: Rect(0, 0, host.width, host.height)
      assertTrue("$part in $frame", part.isEmpty || part.bottom + padding <= frame.height + 1f)
      part.height()
    }.filterNotNull()
    assertTrue("$seen", seen.first() < 60 * density && seen.zipWithNext().all { (one, next) -> next >= one - 1 })
    assertEquals("and then all of it", 280 * density, seen.last().toFloat(), 1f)
    assertTrue(hosts().all { it.visiblePart == null && !it.concealed })
  }

  @Test fun aCardOnItsWayToAnotherHeightIsSeenAsFarAsItsFrameHasCome() {
    val shell = 24 * density
    for (height in listOf(420f, 160f)) {
      repo.setHeight("a", height)
      val seen = List(30) {
        frame()
        val host = hosts().single { it.height > 0 && abs(it.height - height * density) <= 1f }
        val part = host.visiblePart ?: Rect(0, 0, host.width, host.height)
        assertEquals(minOf(controller.bounds("a")!!.height - shell, height * density), part.height().toFloat(), 1f)
        part.height()
      }
      assertEquals(height * density, seen.last().toFloat(), 1f)
      if (height == 420f) assertTrue("cut off on the way: $seen", seen.any { it < seen.last() - 1 })
    }
  }

  /** A surface is not blurred with the page, and shows through the buttons of the menu. */
  @Test fun onlyTheCardOfTheMenuIsSeenWhileItIsOpen() {
    repo.setHeight("a", 420f)
    repo.setHeight("b", 160f)
    repeat(30) { frame() }
    val there = hosts()
    fun host(dp: Int) = there.single { abs(it.height - dp * density) <= 1f }
    val (a, b) = host(420) to host(160)
    fun concealed() = a.concealed to b.concealed
    assertEquals(false to false, concealed())

    controller.openMenu("a")
    frame()
    assertEquals("the card above the scrim, and the one below it", false to true, concealed())
    controller.openMenu("b")
    frame()
    assertEquals(true to false, concealed())
    controller.closeMenu()
    frame()
    assertEquals("back at once", false to false, concealed())

    controller.openMenu("c", fromPin = true)
    frame()
    assertEquals("a pinned card is opened over all of them", true to true, concealed())
    controller.closeMenu()
    frame()
    assertEquals(false to false, concealed())
    assertEquals("none of them was mounted again", there, hosts())
  }

  @Test fun aControlClosesAroundWhatItSaysAndItsProjectKeepsTheWholeRow() {
    val there = hosts()
    publish("pill", 3.0, surface = "control")
    repeat(30) { frame() }
    val host = (hosts() - there).single()
    val row = controller.bounds("a")!!.width
    assertEquals("the row, until it is known", row, controller.bounds("pill")!!.width, 1f)
    for (words in listOf(190, 260)) {
      host.listener!!.onContentWidth("feed:pill", words)
      val widths = List(30) { frame(); controller.bounds("pill")!!.width }
      assertEquals((words + 8) * density, widths.last(), 1f)
      assertTrue("it takes a moment: $widths", widths.any { it != widths.last() })
      assertEquals(controller.bounds("a")!!.left, controller.bounds("pill")!!.left, 1f)
      assertEquals("words that grow find their room", row - 8 * density, host.width.toFloat(), 2f)
      assertEquals(words * density, host.visiblePart!!.width().toFloat(), 2f)
    }
  }

  @Test fun aControlForgetsItsWidthWithItsWords() {
    fun closed(why: String) = repo.setWidth("pill", 190f).also { assertEquals(why, 190f, repo.state.value.widths["pill"]) }
    publish("pill", 3.0, surface = "control")
    closed("told by its project")
    repo.setHeight("pill", 64f)
    publish("pill", 3.0, surface = "control")
    assertEquals("published again", null, repo.state.value.widths["pill"])
    assertEquals("it starts from the height it had", 64f, repo.state.value.heights["pill"])
    repeat(30) { frame() }
    assertEquals("the row, until its new words are measured", controller.bounds("a")!!.width, controller.bounds("pill")!!.width, 1f)

    closed("told again")
    repo.retract("pill", FeedOrigin.AGENT)
    assertTrue("retracted", "pill" !in repo.state.value.widths && "pill" !in repo.state.value.heights)

    publish("pill", 3.0, surface = "control")
    closed("a new one")
    repo.reset(FeedOrigin.GUI)
    assertTrue("reset", repo.state.value.widths.isEmpty() && repo.state.value.heights.isEmpty())
  }

  @Test fun aNewCardWaitsForTheUserToTurnToTheFeed() {
    onScreen = false
    frame()
    val before = top("a")
    publish("new", 3.0)
    repeat(30) { frame() }
    assertEquals(before, top("a"), 1f)
    onScreen = true
    repeat(30) { frame() }
    assertEquals(16f, gap("new", "a"), 1f)
  }

  @Test fun aCardHeldInItsOwnWindowOpensItsMenuOverTheLiveCard() {
    val before = hosts()
    val held = before.single { host -> IntArray(2).also(host::getLocationInWindow)[1] < controller.bounds("b")!!.top }
    held.touches!!.onTap()
    frame()
    assertNull("a tap opens none", controller.menu)
    held.touches!!.onLongPress()
    repeat(30) { frame() }
    assertEquals("a", controller.menu!!.cardId)
    assertEquals("the card is still mounted where it was", before, hosts())
  }

  @Test fun theDayIsWrittenAsItsLanguageDoes() {
    val day = GregorianCalendar(2026, Calendar.DECEMBER, 29).time
    assertEquals("星期二，12月29日", feedDate(day, Locale.SIMPLIFIED_CHINESE))
    assertEquals("星期二，12月29日", feedDate(day, Locale.forLanguageTag("zh-Hans-CN")))
    assertEquals("Tuesday, Dec 29", feedDate(day, Locale.US))
  }
}
