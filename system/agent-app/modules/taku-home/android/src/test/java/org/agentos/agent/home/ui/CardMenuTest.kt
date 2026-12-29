package org.agentos.agent.home.ui

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.agentos.agent.home.design.TakuTheme
import org.agentos.agent.home.feed.FeedOrigin
import org.agentos.agent.home.feed.FeedRepository
import org.agentos.agent.shared.nsh.NshGenUiHostView
import org.json.JSONObject
import org.junit.After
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
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** The menu of a tapped pin over the real Feed repository. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class CardMenuTest {
  private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
  private val scope = MainScope()
  private val repo = FeedRepository(activity.get(), emptyList()) { JSONObject("""{"cards":[]}""") }
  private val controller = HomeController(activity.get(), repo, ReactCardPool(activity.get()), scope)

  private fun publish(revision: Int, summary: String) = repo.publishCard(JSONObject("""
    {"schema":"taku.feed-card/1","id":"note","source":{"id":"agent","app":"Notes"},"summary":"$summary","pinned":true,
     "pin":{"label":"Note","icon":{"kind":"pixel","glyph":"chat"},"trailing":{"icon":"play","actionId":"play"}},
     "actions":{"play":{"label":"Play","intent":{"type":"none"}}},
     "ui":{"catalog":"taku-nsh-1","project":{"projectId":"taku.test","projectRevision":$revision,"artifactKey":"key-$revision"}}}
  """), FeedOrigin.GUI)

  private fun settle() {
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
    // Compose lays out while drawing when its own size stays, and Robolectric does not draw.
    views().filterIsInstance<RootForTest>().forEach { it.measureAndLayoutForTest() }
  }
  private fun views(view: View = activity.get().window.decorView): List<View> =
    listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } } ?: emptyList())
  private fun host() = views().filterIsInstance<NshGenUiHostView>().singleOrNull()
  private fun shows(text: String) = views().filterIsInstance<RootForTest>()
    .flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
    .any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }

  @Before fun openPin() {
    publish(1, "Rain today.")
    controller.openMenu("note", fromPin = true)
    activity.get().setContent { TakuTheme { CardMenu(controller, null, 1f, 0f) } }
    settle()
  }

  @After fun close() {
    activity.pause().stop().destroy()
    scope.cancel()
    settle()
  }

  @Test fun thePreviewFollowsTheCardWhenItIsPublishedAgain() {
    assertTrue(shows("Rain today."))
    repo.setHeight("note", 120f)
    settle()
    val density = activity.get().resources.displayMetrics.density
    assertEquals(120f, host()!!.height / density, 1f)

    publish(2, "Dry now.")
    settle()
    assertTrue(shows("Dry now.") && !shows("Rain today."))
    repo.setHeight("note", 200f)
    settle()
    assertEquals(200f, host()!!.height / density, 1f)
    assertNotNull(controller.menu)
  }

  /** Frames in the time they take; otherwise an animation is over within one turn of the looper. */
  private fun frames(count: Int) = repeat(count) {
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    views().filterIsInstance<RootForTest>().forEach { it.measureAndLayoutForTest() }
  }

  /** What is seen of the live card and the edge around it are never more than the frame [place]d for it. */
  private fun assertWithinItsFrame(width: Float) {
    val density = activity.get().resources.displayMetrics.density
    val part = host()!!.visiblePart!!
    assertTrue("$part", part.width() < host()!!.width && part.width() + 24 * density <= width + 1f)
  }

  @Test fun theCardComesOutOfItsPillAndGoesBackIntoIt() {
    ShadowChoreographer.setPaused(true)
    ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    controller.closeMenu()
    frames(5)
    assertNotNull("on its way back", host())
    frames(60)
    assertNull("in its pill again", host())
    assertNull(controller.expandedPin)

    controller.placePin("note", Rect(100f, 40f, 220f, 104f))
    controller.openMenu("note", fromPin = true)
    frames(3)
    assertEquals("the pill has become the card", "note", controller.expandedPin)
    val laidOut = host()!!.height
    assertWithinItsFrame(200 * activity.get().resources.displayMetrics.density)
    frames(60)
    assertNull("all of it, once it is open", host()!!.visiblePart)
    assertEquals("the live card is laid out once", laidOut, host()!!.height)

    controller.closeMenu()
    frames(5)
    controller.openMenu("note", fromPin = true)
    frames(60)
    assertNotNull("called out again on its way", host())
    assertEquals("note", controller.expandedPin)
    // Compose's dispatcher outlives the test and must not be left waiting for a frame.
    controller.closeMenu()
    frames(60)
    ShadowChoreographer.setPaused(false)
  }

  @Test fun theOpenCardIsTouchedWhereItsPillHadAButton() {
    val touched = mutableListOf<Float>()
    val density = activity.get().resources.displayMetrics.density
    host()!!.getChildAt(0).setOnTouchListener { _, event -> if (event.actionMasked == MotionEvent.ACTION_DOWN) touched += event.rawX; true }
    // Along the middle of where the pill was: under the pinned row, 64 high.
    val across = (40..260 step 10).map { it * density }
    for (x in across) for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
      val at = SystemClock.uptimeMillis()
      MotionEvent.obtain(at, at, action, x, (136 + 32) * density, 0).let { activity.get().window.decorView.dispatchTouchEvent(it); it.recycle() }
    }
    assertEquals(across.size, touched.size)
  }

  @Test fun thePreviewClosesWhenItsCardIsWithdrawn() {
    repo.retract("note", FeedOrigin.GUI)
    settle()
    assertNull(controller.menu)
    assertNull(host())
  }

  @Test fun thePreviewClosesWhenItsCardIsNoLongerPinned() {
    repo.unpin("note", FeedOrigin.GUI)
    settle()
    assertNotNull("the card itself is still in the Feed", repo.card("note"))
    assertNull(controller.menu)
  }
}
