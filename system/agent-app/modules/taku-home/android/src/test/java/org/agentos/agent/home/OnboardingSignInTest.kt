package org.agentos.agent.home

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.UserManager
import android.provider.Settings
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.agentos.agent.home.assistant.AgentGateway
import org.agentos.agent.home.onboarding.Connection
import org.agentos.agent.home.onboarding.OnboardingRepository
import org.agentos.agent.home.onboarding.OnboardingRules
import org.agentos.agent.home.onboarding.OnboardingStep
import org.agentos.agent.home.onboarding.SignInFailure
import org.agentos.agent.home.ui.onboarding.OnboardingActions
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The ChatGPT card's own actions against a gateway whose answers come late. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class OnboardingSignInTest {
  private val app = RuntimeEnvironment.getApplication()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private lateinit var gateway: FakeGateway
  private lateinit var repository: OnboardingRepository
  private lateinit var actions: OnboardingActions

  @Before fun openTheAiStep() {
    shadowOf(app.getSystemService(UserManager::class.java)!!).setUserUnlocked(true)
    Settings.Global.putInt(app.contentResolver, Settings.Global.DEVICE_PROVISIONED, 1)
    Settings.Secure.putInt(app.contentResolver, "user_setup_complete", 1)
    Settings.Secure.putString(app.contentResolver, OnboardingRules.SETTING, OnboardingStep.CONNECT_AI.id)
    gateway = Robolectric.buildContentProvider(FakeGateway::class.java).create(AgentGateway.AUTHORITY).get()
    repository = OnboardingRepository(app)
    repository.chooseAgent("codex")
    actions = OnboardingActions(app, repository, scope)
    await("the card can ask for a code") { repository.state.value.asksForCode }
  }

  @After fun leave() {
    gateway.starts.forEach { it.answer.countDown() }
    actions.leaveAgent()
    scope.cancel()
  }

  @Test fun failedVerificationNeverStartsOrSelectsThePendingRuntime() {
    gateway.verified = false
    repository.chooseAgent("dsh")
    val failure = runCatching { repository.connectAgent() }.exceptionOrNull()
    assertEquals("INVALID_CREDENTIAL", (failure as org.agentos.agent.home.onboarding.OnboardingException).code)
    assertEquals(listOf("runtime/account/verify"), gateway.runtimeCalls)
    assertEquals(false, repository.describe().getBoolean("canFinish"))
    assertEquals("INVALID_CREDENTIAL", repository.state.value.agentFailure)
  }

  @Test fun backShowsTheListAndLaterStillReopensTheSameAgent() {
    repository.chooseAgent("dsh")
    assertEquals("dsh", repository.state.value.openAgent)
    actions.leaveAgent()
    assertNull("the list is open", repository.state.value.openAgent)
    assertEquals("the row to continue with", "dsh", repository.state.value.chosenAgent)
    repository.chooseAgent("dsh")
    assertEquals("the same row opens again", "dsh", repository.state.value.openAgent)
    actions.leaveAgent()
    repository.dismiss()
    repository.resumeSetup()
    assertEquals("dsh", repository.state.value.openAgent)
    assertTrue("nothing was selected", gateway.runtimeCalls.isEmpty())
  }

  @Test fun aReturnWithoutAChoiceOpensTheListOrTheOnlyAgent() {
    for (only in listOf(false, true)) {
      gateway.codexOnly = only
      repository.reset()
      Settings.Secure.putString(app.contentResolver, OnboardingRules.SETTING, OnboardingStep.DISMISSED.id)
      repository.resumeSetup()
      val state = repository.state.value
      assertTrue(state.resumed)
      assertEquals(if (only) "codex" else null, state.openAgent)
    }
  }

  @Test fun aRuntimeThatHasNotAnsweredIsNotMissingAi() {
    repository.dismiss()
    assertTrue(repository.canResume())
    gateway.checking = true
    // A new Home has no earlier answer to keep for its grace period.
    val restarted = OnboardingRepository(app)
    assertEquals(false, restarted.canResume())
    gateway.checking = false
    assertTrue(restarted.canResume())
  }

  @Test fun aRefusedCodeCanBePastedAgainAndALateSignInClearsIt() {
    gateway.claude = "pending"
    repository.chooseAgent("claude")
    repository.refresh()
    val failure = runCatching { repository.agentAction(repository.state.value.agent!!, "code", "wrong") }.exceptionOrNull()
    assertEquals("INVALID_CREDENTIAL", (failure as org.agentos.agent.home.onboarding.OnboardingException).code)
    val refused = repository.state.value
    assertEquals("INVALID_CREDENTIAL", refused.agentFailure)
    assertEquals("the link stays for another paste", "https://claude.ai/fixture", refused.agent!!.url)
    gateway.claude = "connected"
    repository.refresh()
    assertNull(repository.state.value.agentFailure)
    assertTrue(repository.state.value.agent!!.saved)
  }

  @Test fun laterKeepsTheChoiceAndResumeDoesNotChangeTheActiveRuntime() {
    repository.chooseAgent("dsh")
    repository.dismiss()
    assertTrue(repository.canResume())
    assertEquals("dsh", Settings.Secure.getString(app.contentResolver, OnboardingRules.AGENT_SETTING))
    repository.resumeSetup()
    val resumed = repository.describe()
    assertEquals("connect_ai", resumed.getString("step"))
    assertEquals("dsh", resumed.getString("chosenAgent"))
    assertTrue(gateway.runtimeCalls.isEmpty())
  }

  @Test fun selectingDoesNotCommitUntilVerifiedAndTested() {
    repository.refresh()
    repository.chooseAgent("dsh")
    assertTrue(gateway.runtimeCalls.isEmpty())
    repository.connectAgent()
    assertEquals(listOf("runtime/account/verify", "runtime/test", "runtime/select"), gateway.runtimeCalls)
    val result = repository.describe()
    assertTrue(result.getBoolean("canFinish"))
    assertEquals("dsh", result.getJSONObject("services").getJSONObject("agent").getString("runtime"))
    assertEquals(Connection.NOT_CONNECTED, repository.state.value.services.chatgpt)
    repository.dismiss()
    assertEquals("dsh", repository.state.value.chosenAgent)
    assertEquals("ALREADY_COMPLETED", (runCatching { repository.resumeSetup() }.exceptionOrNull()
      as org.agentos.agent.home.onboarding.OnboardingException).code)
  }

  @Test fun aLateErrorAfterBackStaysOffTheNextVisit() = backThenReopen { it.refuse() }

  @Test fun aLateCodeAfterBackIsCancelledAndNeverShown() = backThenReopen { it.accept() }

  /** Back while the first start is unanswered, reopen, and only then let [late] answer it. */
  private fun backThenReopen(late: (Start) -> Unit) {
    actions.connectChatGpt()
    val left = gateway.start(0)

    actions.leaveAgent()
    assertLeft("as soon as Back is pressed")
    // The broker still reports the start that was left; it does not speak for the card any more.
    gateway.phase = "starting"
    repository.refresh()
    assertLeft("while the start it left is still running")

    reopen()
    assertTrue("reopening asks again at once", actions.isStartingSignIn)
    late(left)

    val fresh = gateway.start(1)
    assertEquals("the start that was left is cancelled before the new one", listOf("connect", "cancel", "connect"), gateway.signInCalls)
    assertNull("no reason left over", repository.state.value.signInFailure)
    assertNull("no code left over", repository.state.value.signIn)

    fresh.accept()
    await("the new code") { repository.state.value.signIn != null }
    assertEquals("CODE-2", repository.state.value.signIn?.code)
    assertEquals(Connection.CONNECTING, repository.state.value.services.chatgpt)
    await("the start has ended") { !actions.isStartingSignIn }
    assertNull(repository.state.value.signInFailure)
    assertEquals("and it is not cancelled by the earlier Back", listOf("connect", "cancel", "connect"), gateway.signInCalls)
  }

  @Test fun backWithoutReopeningCancelsTheStartOnceItAnswers() {
    actions.connectChatGpt()
    val left = gateway.start(0)
    actions.leaveAgent()
    left.accept()
    await("the sign-in is cancelled") { gateway.signInCalls == listOf("connect", "cancel") }
    await("the broker has none left") { gateway.phase == "disconnected" }
    repository.refresh()
    assertLeft("after the cancel")
  }

  @Test fun backOnAShownCodeCancelsItAndComingBackGetsAnother() {
    actions.connectChatGpt()
    gateway.start(0).accept()
    await("the first code") { repository.state.value.signIn?.code == "CODE-1" }
    await("the start has ended") { !actions.isStartingSignIn }
    actions.leaveAgent()
    assertLeft("as soon as Back is pressed")
    reopen()
    gateway.start(1).accept()
    await("another code") { repository.state.value.signIn?.code == "CODE-2" }
    assertEquals(listOf("connect", "cancel", "connect"), gateway.signInCalls)
  }

  @Test fun aFailureOnThePageStaysUntilItIsLeft() {
    actions.connectChatGpt()
    gateway.start(0).refuse()
    await("the reason") { repository.state.value.signInFailure == SignInFailure.NETWORK }
    await("the start has ended") { !actions.isStartingSignIn }
    repository.refresh()
    assertEquals(SignInFailure.NETWORK, repository.state.value.signInFailure)
    actions.leaveAgent()
    assertLeft("once it is left")
    assertEquals("there is nothing to cancel", listOf("connect"), gateway.signInCalls)
  }

  /** The user picks Codex on the list again; its page asks for a code on arrival. */
  private fun reopen() {
    repository.chooseAgent("codex")
    actions.connectChatGpt()
  }

  private fun assertLeft(moment: String) {
    val state = repository.state.value
    assertNull("no reason $moment", state.signInFailure)
    assertNull("no code $moment", state.signIn)
    assertTrue("the card would ask again $moment", state.asksForCode && !actions.isStartingSignIn)
  }

  /** One `connectChatGpt` call, answered when the test says so. */
  class Start(private val number: Int, private val gateway: FakeGateway) {
    val answer = CountDownLatch(1)
    @Volatile private var accepted = false
    fun accept() { accepted = true; answer.countDown() }
    fun refuse() = answer.countDown()
    fun result(): JSONObject {
      check(answer.await(10, TimeUnit.SECONDS)) { "start $number was never answered" }
      gateway.phase = if (accepted) "pending" else "failed"
      if (accepted) gateway.code = "CODE-$number"
      return if (accepted) JSONObject().put("ok", true).put("result", gateway.account())
      else JSONObject().put("ok", false).put("code", "LOGIN_UNREACHABLE").put("message", "no answer")
    }
  }

  /** The assistant gateway and the broker's single account view behind it. */
  class FakeGateway : ContentProvider() {
    var verified = true
    var codexOnly = false
    var checking = false
    var claude = "idle"
    val runtimeCalls = CopyOnWriteArrayList<String>()
    val signInCalls = CopyOnWriteArrayList<String>()
    val starts = CopyOnWriteArrayList<Start>()
    @Volatile var phase = "disconnected"
    @Volatile var code = ""

    fun start(index: Int): Start {
      await("start ${index + 1}") { starts.size > index }
      return starts[index]
    }

    fun account(): JSONObject = JSONObject().put("agentRuntime", JSONObject().put("id", if ("runtime/select" in runtimeCalls) "dsh" else "codex").put("checking", checking))
      .put("aiAvailable", "runtime/select" in runtimeCalls).put("phase", phase).put("failure", if (phase == "failed") "network" else "").apply {
      if (phase == "pending") put("url", "https://auth.openai.com/codex/device").put("code", code)
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
      val envelope = when (method) {
        "runtime/list" -> JSONObject().put("ok", true).put("result", JSONObject()
          .put("active", if ("runtime/select" in runtimeCalls) "dsh" else "codex")
          .put("runtimes", org.json.JSONArray().put(JSONObject().put("id", "codex").put("installed", true)).apply {
            if (codexOnly) return@apply
            put(JSONObject().put("id", "dsh").put("installed", true)
              .put("account", JSONObject().put("configured", true).put("authKind", "api_key")))
            put(JSONObject().put("id", "claude").put("installed", true)
              .put("account", JSONObject().put("configured", claude == "connected").put("authKind", "subscription")
                .put("subscription", JSONObject().put("phase", claude).put("url", "https://claude.ai/fixture"))))
          }))
        "runtime/account/auth" -> JSONObject().put("ok", false).put("code", "INVALID_CREDENTIAL").put("message", "refused")
        "runtime/account/verify", "runtime/test", "runtime/select" -> {
          runtimeCalls += method
          JSONObject().put("ok", true).put("result", JSONObject().put("ok", true).put("verified", verified).put("active", "dsh"))
        }
        "connectChatGpt" -> {
          signInCalls += "connect"
          Start(starts.size + 1, this).also { starts += it }.result()
        }
        "cancelChatGpt" -> {
          signInCalls += "cancel"
          phase = "disconnected"
          JSONObject().put("ok", true).put("result", account())
        }
        "readAccount" -> JSONObject().put("ok", true).put("result", account())
        else -> JSONObject().put("ok", true).put("result", JSONObject())
      }
      return Bundle().apply { putString("result", envelope.toString()) }
    }

    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
  }

  private companion object {
    fun await(what: String, done: () -> Boolean) {
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
      while (!done()) {
        if (System.nanoTime() > deadline) throw AssertionError("Timed out waiting for $what")
        Thread.sleep(10)
      }
    }
  }
}
