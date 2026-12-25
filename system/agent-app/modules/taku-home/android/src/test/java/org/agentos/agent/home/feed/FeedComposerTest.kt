package org.agentos.agent.home.feed

import android.os.Looper
import org.agentos.agent.home.assistant.GatewayException
import org.agentos.agent.home.ui.project
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Cards published with a brief: on the Feed at once, and with a body once the Agent has designed one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class FeedComposerTest {
  private val asked = CopyOnWriteArrayList<JSONObject>()
  private val made = AtomicInteger()
  @Volatile private var failure: String? = null
  private var invitations = JSONObject().put("cards", JSONArray()).put("retained", JSONArray())

  private fun feed() = FeedRepository(RuntimeEnvironment.getApplication(), emptyList(), { invitations }) { request ->
    asked += request
    failure?.let { throw GatewayException(it, it) }
    JSONObject().put("presentationRef", "feed:${request.getString("cardId")}").put("projectId", "card-1").put("projectRevision", 1)
      .put("artifactKey", "art-${made.incrementAndGet()}")
  }

  private fun card(id: String = "dining.calendar.1", say: String = "Dinner at Nobu") = JSONObject("""
    {"schema":"taku.feed-card/1","id":"$id","source":{"id":"agent","app":"Calendar","package":"org.agentos.memory"},"summary":"$say.","createdAt":7,
     "expiresAt":${System.currentTimeMillis() + 3_600_000},"pin":{"label":"Dinner","icon":{"kind":"pixel","glyph":"chat"}},
     "ui":{"catalog":"taku-nsh-1","brief":"A saved event.","params":{"restaurant":"$say","days":[{"day":3,"selected":true}],
       "state":{"decisions":[{"decisionId":"d-1","decisionRevision":2}]}}},
     "actions":{"open-calendar":{"label":"View event","intent":{"type":"open-app","package":"com.google.android.calendar","uri":"content://com.android.calendar/events/42"}}}}
  """)

  private fun until(what: String, met: () -> Boolean) {
    val deadline = System.currentTimeMillis() + 5_000
    while (!met() && System.currentTimeMillis() < deadline) { Thread.sleep(5); shadowOf(Looper.getMainLooper()).idle() }
    assertTrue(what, met())
  }

  @Test fun aPublishedCardIsThereAtOnceAndGetsItsBodyLater() {
    val feed = feed()
    failure = "GATEWAY_UNAVAILABLE"
    feed.publishCard(card(), FeedOrigin.AGENT)
    until("asked") { asked.size == 1 }
    val bare = feed.card("dining.calendar.1")!!
    assertEquals("Dinner at Nobu.", bare.summary)
    assertNull(bare.project)
    assertTrue(bare.actions.getValue("open-calendar").intent is Intent.OpenApp)
    assertEquals(listOf("dining.calendar.1"), feed.state.value.cards.map { it.id })

    failure = null
    feed.onHomeResume()
    until("the phone is back") { feed.card("dining.calendar.1")!!.project != null }
    val whole = feed.card("dining.calendar.1")!!
    val params = JSONObject(whole.project!!.paramsJson)
    assertEquals("art-1", whole.project!!.artifactKey)
    assertEquals("Dinner at Nobu", params.getString("restaurant"))
    assertEquals("View event", params.getJSONObject("actions").getJSONObject("open-calendar").getString("label"))
    assertEquals("the design changed only the body", bare.json.toString(), whole.withBody(null).json.toString())

    val again = feed()
    assertEquals("stored with the card", "art-1", again.card("dining.calendar.1")!!.project!!.artifactKey)
  }

  @Test fun theDesignerIsToldTheShapeAndNotTheText() {
    val feed = feed()
    feed.publishCard(card(), FeedOrigin.AGENT)
    until("asked") { asked.size == 1 }
    val request = asked.single()
    assertEquals("""{"days":[{"day":"number","selected":"true or false"}],"restaurant":"text"}""", request.getJSONObject("data").toString())
    assertEquals("""[{"id":"open-calendar","does":"open-app"}]""", request.getJSONArray("actions").toString())
    assertFalse(request.toString().contains("Nobu") || request.toString().contains("d-1"))
  }

  @Test fun publishedAgainForTheSamePurposeItKeepsItsBody() {
    val feed = feed()
    feed.publishCard(card(), FeedOrigin.AGENT)
    until("designed") { feed.card("dining.calendar.1")!!.project != null }
    feed.publishCard(card(say = "Dinner at Odette"), FeedOrigin.AGENT)
    val next = feed.card("dining.calendar.1")!!
    assertEquals("art-1", next.project!!.artifactKey)
    assertTrue(next.project!!.paramsJson.contains("Odette"))
    feed.publishCard(card().apply { getJSONObject("ui").put("brief", "Another purpose.") }, FeedOrigin.AGENT)
    until("another design") { feed.card("dining.calendar.1")!!.project?.artifactKey == "art-2" }
  }

  @Test fun aBodyThatCannotBeShownIsReplacedAndAnUnusableDesignIsNotAskedForForever() {
    val feed = feed()
    feed.publishCard(card(), FeedOrigin.AGENT)
    until("designed") { feed.card("dining.calendar.1")!!.project != null }
    feed.refuseBody("dining.calendar.1", "art-other", null)
    val stable = JSONObject().put("presentationRef", "feed:dining.calendar.1").put("projectId", "card-1").put("projectRevision", 1).put("artifactKey", "art-0")
    feed.refuseBody("dining.calendar.1", "art-1", stable)
    until("the version before it") { feed.card("dining.calendar.1")!!.project?.artifactKey == "art-0" }
    feed.refuseBody("dining.calendar.1", "art-0", null)
    until("none, until the next design") { feed.card("dining.calendar.1")!!.project == null }
    assertNotNull(feed.card("dining.calendar.1")!!.actions["open-calendar"])
    assertEquals(1, asked.size)
  }

  @Test fun aRetractedCardDoesNotComeBackWithItsBody() {
    lateinit var feed: FeedRepository
    feed = FeedRepository(RuntimeEnvironment.getApplication(), emptyList(), { invitations }) { request ->
      feed.retract(request.getString("cardId"), FeedOrigin.AGENT)
      asked += request
      JSONObject().put("presentationRef", "feed:x").put("projectId", "card-1").put("projectRevision", 1).put("artifactKey", "art-1")
    }
    feed.publishCard(card(), FeedOrigin.AGENT)
    until("designed too late") { asked.size == 1 }
    Thread.sleep(50)
    assertNull(feed.card("dining.calendar.1"))
  }

  @Test fun anInvitationKeepsItsBodyAcrossMemorysRefreshes() {
    val id = "memory.invite.test.1"
    invitations = JSONObject().put("cards", JSONArray().put(card(id))).put("retained", JSONArray().put(id))
    val feed = feed()
    until("designed") { feed.card(id)?.project != null }
    feed.onHomeResume()
    until("read again") { feed.card(id)?.project?.artifactKey == "art-1" }
    assertEquals(1, asked.size)
    assertEquals("d-1", feed.card(id)!!.state.getJSONArray("decisions").getJSONObject(0).getString("decisionId"))
    assertEquals(listOf("art-1"), feed.projects().getJSONArray("artifactKeys").strings())
  }
}
