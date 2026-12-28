package org.agentos.agent.home

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.UserManager
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.agentos.agent.home.assistant.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class AssistantSessionIslandTest {
  private val app = RuntimeEnvironment.getApplication()
  private val session = AssistantSession.get(app)
  private val state get() = session.state.value
  private val input = object : PipedInputStream() {
    @Volatile var reads = 0
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
      reads++
      return super.read(buffer, offset, length)
    }
  }
  private val events = PipedOutputStream(input)
  private lateinit var gateway: ChatGateway

  @Before fun connect() {
    Settings.Global.putInt(app.contentResolver, Settings.Global.DEVICE_PROVISIONED, 1)
    Settings.Secure.putInt(app.contentResolver, DeviceSetup.USER_SETUP_COMPLETE, 1)
    shadowOf(app.getSystemService(UserManager::class.java)!!).setUserUnlocked(true)
    gateway = Robolectric.setupContentProvider(ChatGateway::class.java, AgentGateway.AUTHORITY)
    shadowOf(app.contentResolver).registerInputStream(Uri.parse(STREAM), input)
  }

  @After fun finish() {
    // Each Robolectric test has its own Application and main looper.
    ReflectionHelpers.getField<CoroutineScope>(session, "scope").cancel()
    ReflectionHelpers.setStaticField(AssistantSession::class.java, "instance", null)
    events.close()
    input.close()
  }

  private fun snapshot(seq: Int, status: String = "completed", id: String = "last", answer: String = "Answer") {
    val message = """{"schema":"taku.session-events/1","brokerEpoch":"epoch","threadId":"chat","seq":$seq,
      "method":"session/snapshot","params":{"thread":{"id":"chat","turns":[
        {"id":"first","status":"completed","items":[{"id":"a","type":"agentMessage","text":"Earlier"}]},
        {"id":"$id","status":"$status","items":[{"id":"q","type":"userMessage","text":"Question"},
          {"id":"b","type":"agentMessage","text":${JSONObject.quote(answer)}}]}
      ]}}}"""
    events.write((JSONObject(message).toString() + "\n").toByteArray())
    events.flush()
    // The reader waits for main-thread publication before requesting the next line.
    await { input.reads > seq }
  }

  private fun await(condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (!condition()) {
      check(System.nanoTime() < deadline) { "Session did not settle: $state" }
      shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(1)
    }
  }

  private fun showReply(status: String = "completed") {
    session.resume("chat")
    snapshot(1, status)
    await { state.turn?.turnId == "last" && state.draft == "draft" && state.task == gateway.task }
  }

  @Test fun desktopTextAndHoldWaitForSetupAndRecoverWithoutRestart() {
    Settings.Secure.putInt(app.contentResolver, DeviceSetup.USER_SETUP_COMPLETE, 0)
    session.open(EntryMode.Text)
    session.beginDesktopHold()
    session.startDictation()
    assertFalse(session.voiceStartPending)
    assertEquals(EntryMode.None, state.entry)
    assertFalse(session.gesture.held)
    Settings.Secure.putInt(app.contentResolver, DeviceSetup.USER_SETUP_COMPLETE, 1)
    session.open(EntryMode.Text)
    assertEquals(EntryMode.Text, state.entry)
  }

  @Test fun aVisibleChatCannotStartDictationOrSpeechDuringSetup() {
    val chat = ChatVoiceSession.get(app)
    chat.enter("owner", "chat")
    try {
      Settings.Secure.putInt(app.contentResolver, DeviceSetup.USER_SETUP_COMPLETE, 0)
      assertEquals("PHONE_NOT_READY", assertThrows(AssistantException::class.java) { chat.start("chat") }.code)
      assertEquals("PHONE_NOT_READY", assertThrows(AssistantException::class.java) { chat.speak("chat", "reply", "Read me") }.code)
      assertNull(chat.dictation.value)
      assertNull(chat.speech.value)
    } finally {
      chat.leave("owner")
    }
  }

  @Test fun openingConversationThenPowerKeyLeavesOnlyInputUntilExplicitResume() {
    showReply()
    val request = state.expansionRequest
    session.openConversation()
    await { state.island == IslandMode.Hidden }
    assertEquals("chat", shadowOf(app).nextStartedActivity.getStringExtra("threadId"))
    assertNull(state.turn)
    session.open(EntryMode.Text)
    assertEquals(EntryMode.Text, state.entry)
    assertEquals(IslandMode.Hidden, state.island)
    assertEquals(request, state.expansionRequest)
    assertNull(state.turn)
    assertEquals("chat", state.threadId)
    assertEquals("draft", state.draft)
    snapshot(2)
    assertNull("reconnect must not restore either old reply", state.turn)
    assertEquals(IslandMode.Hidden, state.island)
    session.closeEntry()
    session.resume("chat")
    assertEquals(IslandMode.Expanded, state.island)
    assertTrue(state.expansionRequest > request)
    assertEquals("Answer", state.turn?.reply)
  }

  @Test fun onlyTheMatchingChatConsumesTheResult() {
    showReply()
    session.onChatVoiceFocus("another")
    session.onChatVoiceFocus(null)
    assertEquals("Answer", state.turn?.reply)
    session.onChatVoiceFocus("chat")
    assertEquals(IslandMode.Hidden, state.island)
    assertNull(state.turn)
    assertFalse(session.reclaim("chat"))
  }

  @Test fun textEntryConsumesATurnThatFinishedWhileHidden() {
    showReply("inProgress")
    assertTrue(session.reclaim("chat"))
    assertTrue(state.working)
    snapshot(2)
    assertEquals("Answer", state.turn?.reply)
    session.open(EntryMode.Text)
    assertNull(state.turn)
    assertEquals(IslandMode.Hidden, state.island)
    snapshot(3, "inProgress", "new")
    assertEquals("new", state.turn?.turnId)
    assertTrue(state.working)
  }

  @Test fun reclaimRetiresFailureActionsButKeepsTheDraft() {
    showReply("failed")
    assertEquals("TURN_FAILED", state.error)
    assertEquals("Question", state.failedText)
    assertTrue(session.reclaim("chat"))
    assertNull(state.failedText)
    assertNull(state.error)
    assertNull(state.turn)
    assertEquals("draft", state.draft)
  }

  @Test fun aNewHandoffCanStillRevealItsOwnAnswer() {
    showReply()
    assertTrue(session.reclaim("chat"))
    session.handoff("chat", "new", "job")
    snapshot(2, id = "new")
    await { state.turn?.turnId == "new" && state.revealPending }
    assertEquals(IslandMode.Expanded, state.island)
  }

  // Retest of Astra R1 #1: a request Home sends in the handed-off conversation ends the wait for the
  // earlier figurine reply. That wait neither claims the island for the old app nor opens its card.
  @Test fun aNewRequestInTheSameConversationEndsTheReminderWait() {
    val figurine = "org.agentos.localapp.figurine.f${"ab".repeat(16)}"
    session.handoff("chat", "fig", "job")
    snapshot(1, id = "fig", answer = "Your figurine is ready.\ntaku-figurine-app:$figurine")
    await { state.handoff?.reminder?.packageName == figurine && gateway.islandCalls.isNotEmpty() }
    session.send("Make another")
    assertNull(state.handoff)
    // Well past the 10 s reminder deadline and every claim retry.
    repeat(20) {
      shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
      Thread.sleep(10)
    }
    assertTrue(gateway.islandCalls.none { it.optBoolean("claim") })
    assertFalse(state.revealPending)
    assertNull(state.handoff)
  }

  @Test fun openingInputStillShowsApprovalCards() {
    gateway.task = "needs_user"
    showReply()
    session.openConversation()
    await { state.island == IslandMode.Hidden }
    session.open(EntryMode.Text)
    assertTrue(state.needsUser)
    assertEquals("last", state.turn?.turnId)
    assertEquals(IslandMode.Expanded, state.island)
  }

  @Test fun openingInputDuringWorkKeepsFollowingItsProgress() {
    showReply("inProgress")
    session.openConversation()
    await { state.island == IslandMode.Hidden }
    session.open(EntryMode.Text)
    assertTrue(state.working)
    assertEquals("last", state.turn?.turnId)
    assertEquals(IslandMode.Expanded, state.island)
  }

  @Test fun missedUnlockBroadcastDoesNotLeaveDynamicIslandReportingPollStatusUnavailable() {
    val sourceThread = "01a2ba99-f2d2-75a2-8fb8-71088e91ec10"
    val executionThread = "01a2baa2-0ce8-7620-8581-3503bae3a241"
    val intentId = "9535850d-afc2-49fa-b795-8577de7ac006"
    val options = ReplyOptions(
      replyId = "reply-452ed6cb9e9cbed724402f1fd55bfbcf",
      key = "candidates",
      turnId = "01a2ba9e-8b64-7992-8dfc-d76a198b6f39",
      revision = 21L,
      contractHash = "a5d0abfa72ba0fa48dc0e3638709b735ba60d286ccf64199a594c8f5973b958d",
      title = "Restaurants",
      summary = "",
      items = listOf("Polenta Restaurant", "Piccolo Forno", "AltoVino").mapIndexed { index, label ->
        ReplyOption("opt-$index", label, "", "", listOf(OptionFact("rating", "4.5", "Yelp", "", "")))
      },
    )
    val source = PollPreparationSource(sourceThread, options, "newtest", "Where should we eat?", intentId)
    val contentHash = PollSendRestoration.hash(PollSendRestoration.binding(source))
    PollSendResumeStore.save(app, executionThread, source)
    gateway.pollStatusResult = JSONObject()
      .put("intentId", intentId)
      .put("sourceThreadId", sourceThread)
      .put("executionThreadId", executionThread)
      .put("groupName", "newtest")
      .put("question", "Where should we eat?")
      .put("options", org.json.JSONArray(listOf("Polenta Restaurant", "Piccolo Forno", "AltoVino")))
      .put("contentHash", contentHash)
      .put("status", "sent")
      .put("sent", true)
      .put("anchor", "poll-send-code:85108080af15b14e8e21c2fa5694ecb5f82f2a75917663b490dd376758439f2e")
      .put("sentAt", 1798427526157L)

    // Simulate SCREEN_OFF setting cached usableScreen=false, followed by unlock without USER_PRESENT.
    val usableScreen = ReflectionHelpers.getField<MutableStateFlow<Boolean>>(session, "usableScreen")
    val keyguard = app.getSystemService(android.app.KeyguardManager::class.java)!!
    shadowOf(keyguard).setKeyguardLocked(true)
    usableScreen.value = false

    val flow = ReflectionHelpers.getField<MutableStateFlow<AssistantState>>(session, "flow")
    flow.value = AssistantState(
      requestGeneration = 7L,
      threadId = executionThread,
      island = IslandMode.Expanded,
      task = "completed",
      pollPreparation = true,
      pollSource = source,
    )

    val serviceController = Robolectric.buildService(org.agentos.agent.home.island.IslandPublisherService::class.java).create()
    val service = serviceController.get()
    try {
      // While truly locked, watchPollStatus must not poll the gateway.
      shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(50)
      shadowOf(Looper.getMainLooper()).idle()
      assertEquals(0, gateway.pollStatusCalls.get())

      // Now unlock the screen without sending ACTION_USER_PRESENT, and trigger a demand/expand.
      shadowOf(keyguard).setKeyguardLocked(false)
      flow.value = flow.value.copy(expansionRequest = flow.value.expansionRequest + 1)

      val observation = ReflectionHelpers.getField<MutableStateFlow<org.agentos.agent.home.island.PollSendObservation?>>(
        service, "pollObservation")
      await { observation.value?.receipt?.sent == true }
      assertTrue(session.screenUsable.value)
      assertEquals("Sent to “newtest”.",
        org.agentos.agent.home.island.pollSendPresentation(session.state.value, observation.value)?.body)
      // Advance past the publisher's 250 ms sample tick on an SDK without notification promotion.
      shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
      val notifications = app.getSystemService(android.app.NotificationManager::class.java)!!
      assertTrue(notifications.activeNotifications.any { entry ->
        val payload = entry.notification.extras.getString("taku.island.v2") ?: return@any false
        JSONObject(payload).getJSONObject("expanded").getString("body") == "Sent to “newtest”."
      })
      assertEquals(1798427526157L, PollSendResumeStore.read(app, executionThread)?.optLong("confirmedAt"))
    } finally {
      serviceController.destroy()
    }
  }

  class ChatGateway : ContentProvider() {
    @Volatile var task = "completed"
    @Volatile var pollStatusResult: JSONObject? = null
    val pollStatusCalls = java.util.concurrent.atomic.AtomicInteger()
    /** Every `figurine/island` call's params; the reminder stays pending, and a claim would get the card. */
    val islandCalls = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
      val result = when (method) {
        "subscribeSession" -> """{"streamUri":"$STREAM"}"""
        "figurine/island" -> {
          val params = JSONObject(arg ?: "{}").also { islandCalls += it }
          """{"island":"${if (params.optBoolean("claim")) "card" else "pending"}"}"""
        }
        "diningPoll" -> {
          pollStatusCalls.incrementAndGet()
          (pollStatusResult ?: return null).toString()
        }
        "readSession" -> """{"task":{"id":"job","state":"$task"}}"""
        "composer/read" -> """{"threadId":"chat","revision":"1","text":"draft","attachments":[],"pendingReceipts":[]}"""
        else -> return null
      }
      return Bundle().apply { putString("result", """{"ok":true,"result":$result}""") }
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
      sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
  }

  companion object {
    private const val STREAM = "content://${AgentGateway.AUTHORITY}/events/chat"
  }
}
