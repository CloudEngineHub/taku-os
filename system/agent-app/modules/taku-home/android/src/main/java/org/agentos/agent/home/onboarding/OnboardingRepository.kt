package org.agentos.agent.home.onboarding

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.agentos.agent.home.assistant.AgentGateway
import org.agentos.agent.home.assistant.GatewayException
import org.json.JSONObject

/**
 * The one onboarding state for this Android user, shared by the Home card and Agents
 * (`content://org.agentos.agent.home-onboarding`). Sources of truth:
 * - progress: `Settings.Secure` [OnboardingRules.SETTING] (per user; cleared by factory reset);
 * - AI and ChatGPT, including a pending device code: the broker account view through the
 *   assistant gateway (`readAccount`);
 * - Jev: the assistant's Jev switch and decision-model binding (gateway `readJev`);
 * - Fal: Taku Audio's key status (`content://org.agentos.audio.open-access` `settings`);
 * - name: Memory `userName` (`content://org.agentos.memory.open-access`).
 * Blocking methods run on the caller's thread: an IO dispatcher or a provider binder thread.
 */
class OnboardingRepository internal constructor(context: Context) {
  /** A one-off message for the screen setting up [service], such as why its connection failed. */
  data class Notice(val service: OnboardingService, val text: String)

  data class State(
    val facts: OnboardingFacts,
    val decision: OnboardingDecision,
    val userName: String?,
    val services: Services,
    /** The device code and official URL while a ChatGPT sign-in waits for them; else null. */
    val signIn: DeviceCodeSignIn?,
    /** Why the last ChatGPT sign-in did not connect, until it is retried or left. */
    val signInFailure: SignInFailure?,
    val agents: List<AgentOption> = emptyList(),
    val chosenAgent: String? = null,
    val agentFailure: String? = null,
    val magpie: Boolean = false,
    val agentBusy: Boolean = false,
    val validating: Boolean = false,
    val catalogFailed: Boolean = false,
    /** Back to the list; [chosenAgent] stays the one to continue with. */
    val browsing: Boolean = false,
    /** Setup was reopened after Set up later. */
    val resumed: Boolean = false,
  ) {
    val step: OnboardingStep? get() = (decision as? OnboardingDecision.Show)?.step
    val agent get() = agents.find { it.id == chosenAgent }
    /** The agent whose page is open; null on the greeting and the list. */
    val openAgent: String? get() = chosenAgent?.takeIf { !browsing && (agents.isEmpty() || agent != null) }
    val canFinish: Boolean get() = step == OnboardingStep.CONNECT_AI && OnboardingRules.canFinish(facts) &&
      (openAgent == null || agent?.connected == true && !validating && !agentBusy && agentFailure == null)
    /**
     * Arriving at the ChatGPT page asks for a device code right away, but only when there is no AI yet: starting a
     * sign-in switches a working Magpie away (and is refused while a task runs), so with Magpie serving, Connect waits
     * to be tapped. A sign-in that failed waits for Try again.
     */
    val asksForCode: Boolean get() = services.chatgpt == Connection.NOT_CONNECTED && signIn == null &&
      signInFailure == null && facts.ai == AiAccess.UNAVAILABLE
  }

  private val app = context.applicationContext
  private val resolver = app.contentResolver
  private val gateway = AgentGateway(resolver)
  // A failed background read or write is logged; it must never take Home down.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w(TAG, "onboarding update failed", e) })
  private val lock = Any()
  private val island = OnboardingIsland(app)

  @Volatile private var ai = AiAccess.UNKNOWN
  @Volatile private var availableAgent: String? = null
  @Volatile private var services = Services.UNKNOWN
  @Volatile private var signIn: DeviceCodeSignIn? = null
  @Volatile private var signInFailure: SignInFailure? = null
  /** Counts cancelled and abandoned sign-ins; a start or account read from before one no longer speaks for the card. */
  private var signInGeneration = 0L
  /** The [signInGeneration] of the sign-in this card last asked for or showed. */
  private var attempt = -1L
  /** The [signInGeneration] of a sign-in whose start has not been answered yet, else -1. */
  private var starting = -1L
  /** A retired sign-in may still run at the broker: until it is cancelled there, the account speaks for it, not for this card. */
  private var abandoned = false
  /** Held across each broker call that starts or cancels a sign-in, so a cancel never overtakes the start it is for, nor hits the next one. */
  private val signInCalls = Any()
  /** Guards read-modify-write of [ai], [services], [signInFailure], [signInGeneration], [attempt], [starting], [abandoned] and [settledAt] from concurrent readers. */
  private val factsLock = Any()
  /** When the account last gave a settled answer ([SystemClock.elapsedRealtime]). */
  private var settledAt = 0L
  /** Consecutive account reads the gateway could not answer; slows the poll down. */
  @Volatile private var accountFailures = 0
  @Volatile private var userName: String? = null
  @Volatile private var nameKnown = false
  @Volatile private var foreground = false

  private val runtimes = OnboardingAgents(app, gateway)
  private val agentCalls = Any()
  @Volatile private var generation = 0L
  @Volatile private var chosen = Settings.Secure.getString(resolver, OnboardingRules.AGENT_SETTING)
    ?.takeIf { it in OnboardingRules.agents }
  @Volatile private var options = emptyList<AgentOption>()
  @Volatile private var agentError: String? = null
  @Volatile private var magpie = false
  @Volatile private var agentBusy = false
  @Volatile private var validating = false
  @Volatile private var catalogFailed = false
  @Volatile private var browsing = false
  @Volatile private var resumed = false
  private var transferWatch: Job? = null

  private val mutable = MutableStateFlow(snapshotOf(facts()))
  val state: StateFlow<State> = mutable
  private val noticeFlow = MutableSharedFlow<Notice>(extraBufferCapacity = 4)
  /** One-off messages, each for the screen setting up its service (why a Jev key did not connect). */
  val notices: SharedFlow<Notice> = noticeFlow

  private var poll: Job? = null
  private var signInWatch: Job? = null
  /** Finishes a saved Jev key whose model Magpie had not listed yet ([finishJev]). */
  @Volatile private var jevWatch: Job? = null

  init {
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) { scope.launch {
        publish()
        // A completed run stops polling. Replaying it must resume real account updates.
        if (foreground && poll?.isActive != true) setForeground(true)
      } }
    }
    for (uri in listOf(
      Settings.Secure.getUriFor(OnboardingRules.SETTING),
      Settings.Secure.getUriFor(OnboardingRules.TEST_SETTING),
      Settings.Secure.getUriFor(USER_SETUP_COMPLETE),
      Settings.Global.getUriFor(Settings.Global.DEVICE_PROVISIONED),
    )) resolver.registerContentObserver(uri, false, observer)
    scope.launch { refresh() }
  }

  /**
   * Home in the foreground: re-read now, then poll while onboarding is pending, so the card
   * appears as soon as every condition is confirmed. The island pill is only for while Home is
   * away; the card itself shows progress when Home is visible.
   */
  fun setForeground(foreground: Boolean) {
    this.foreground = foreground
    if (foreground) {
      transferWatch?.cancel()
      island.clear()
    } else watchTransfer()
    poll?.cancel()
    poll = if (!foreground) null else scope.launch {
      runCatching { refresh() }.onFailure { Log.w(TAG, "onboarding refresh failed", it) }
      while (isActive && !OnboardingRules.isTerminal(state.value.facts.stored)) {
        // An unreachable gateway (no assistant on this build, broker down) backs off to 1 min.
        delay(if (options.any { it.transferring || it.pending }) SIGN_IN_POLL_MS
          else (POLL_MS shl accountFailures.coerceAtMost(4)).coerceAtMost(MAX_POLL_MS))
        runCatching { refresh() }.onFailure { Log.w(TAG, "onboarding refresh failed", it) }
      }
    }
  }

  /**
   * While onboarding is pending, re-reads the authoritative sources, then publishes. Completed
   * costs nothing, and "all set" needs no account read (its card does not depend on AI). [full]
   * (Agents' [describe]) reads every source once, whatever the step.
   */
  fun refresh(full: Boolean = false): State {
    val stored = stored()
    val pending = !OnboardingRules.isTerminal(stored) && stored != OnboardingStep.ALL_SET
    if (full || pending || stored == OnboardingStep.DISMISSED) readAccount()
    if (full || stored == OnboardingStep.CONNECT_AI) {
      readAgents()
      // A saved key still waiting for its model stays "connecting", not "not connected".
      val jev = readJev().let { if (it != Connection.CONNECTED && jevWatch?.isActive == true) Connection.CONNECTING else it }
      val fal = readFal()
      updateServices { it.copy(jev = jev, fal = fal) }
    }
    // Read the name once; re-read it only while the card shows the intro or name step (an Agent
    // may set it there). A hidden card does not call Memory on every poll.
    val shown = (OnboardingRules.decide(facts()) as? OnboardingDecision.Show)?.step
    if (!OnboardingRules.isTerminal(stored) && (!nameKnown || shown == OnboardingStep.INTRO || shown == OnboardingStep.NAME)) readName()
    return publish()
  }

  /** Runs one card action exactly as the GUI does; returns the new state. */
  fun perform(action: OnboardingAction, rawName: String? = null): State = synchronized(lock) {
    val facts = facts()
    val step = shownStep(facts)
    var next = OnboardingRules.advance(step, action)
    when (action) {
      OnboardingAction.SUBMIT_NAME -> saveName(OnboardingRules.name(rawName))
      OnboardingAction.SET_UP -> readName()
      OnboardingAction.SKIP_NAME, OnboardingAction.EXPLORE -> Unit
      OnboardingAction.FINISH -> if (!snapshotOf(facts).canFinish)
        throw OnboardingException("AI_NOT_CONNECTED", "connect the chosen agent before finishing")
    }
    next = OnboardingRules.resolve(next, nameSet(), facts.testMode)
    write(next)
    publish()
  }

  /**
   * Connects one service from the AI step, through the same operation as its settings page:
   * ChatGPT starts device-code sign-in and returns at once with the official URL and one-time
   * code in [State.signIn] (nothing opens: the card shows them, to use on another device), or
   * throws and keeps the reason in [State.signInFailure] (the card itself uses [beginSignIn] and
   * [startSignIn]); Jev and Fal save the pasted key. Jev
   * with no key switches on a Jev model Magpie already serves
   * (`NO_DECISION_MODEL` when there is none). A Jev key is saved even when Magpie has not listed
   * its model yet (the broker waits about 30 s): the chip then stays "connecting" while
   * [finishJev] keeps trying, rather than failing a key that will work in a moment.
   */
  fun connect(service: OnboardingService, rawKey: String? = null): State {
    if (shownStep(facts()) != OnboardingStep.CONNECT_AI)
      throw OnboardingException("WRONG_STEP", "services are connected on the connect_ai step")
    if (service == OnboardingService.CHATGPT) return startSignIn(beginSignIn())
    connectKeyed(service, rawKey)
    return refresh()
  }

  /**
   * Asks for a new sign-in, for [startSignIn] to carry out. Does not block, so that [leaveSignIn] retires a
   * sign-in from the moment it was asked for.
   */
  fun beginSignIn(): Long {
    if (chosen == "codex") validating = true
    val begun = synchronized(factsLock) {
      signInFailure = null
      attempt = signInGeneration
      starting = signInGeneration
      signInGeneration
    }
    publishSignIn()
    return begun
  }

  /** Starts the sign-in [begun] at the broker, unless it was retired; how a retired one ends changes nothing here. */
  fun startSignIn(begun: Long): State {
    try {
      val waiting = synchronized(signInCalls) {
        cancelAbandoned()
        if (synchronized(factsLock) { begun != signInGeneration }) return@synchronized false
        val result = call("connectChatGpt")
        result.optString("phase") == "pending" && showChallenge(begun, usableChallenge(result))
      }
      if (waiting) {
        publish()
        watchSignIn()
      }
    } catch (e: Exception) {
      val failure = OnboardingRules.startFailure((e as? OnboardingException)?.code)
      synchronized(factsLock) { if (begun == signInGeneration) signInFailure = failure }
      refresh()
      throw e
    } finally {
      synchronized(factsLock) { if (starting == begun) starting = -1L }
    }
    return refresh()
  }

  /** False when the sign-in [begun] was retired before its code came. */
  private fun showChallenge(begun: Long, challenge: DeviceCodeSignIn?): Boolean = synchronized(factsLock) {
    if (begun != signInGeneration) return@synchronized false
    signIn = challenge
    services = services.copy(chatgpt = Connection.CONNECTING)
    true
  }

  /**
   * The link and code of a started sign-in. Null without a code: that is a browser sign-in, which
   * belongs to the page that opened it. One the user must not be sent to is cancelled and refused.
   */
  private fun usableChallenge(result: JSONObject): DeviceCodeSignIn? {
    val code = result.optString("code")
    if (code.isEmpty()) return null
    OnboardingRules.deviceCode(result.optString("url"), code)?.let { return it }
    Log.w(TAG, "device-code challenge malformed or not on an OpenAI sign-in host")
    call("cancelChatGpt")
    throw OnboardingException("LOGIN_UNAVAILABLE", "the sign-in page or code is not usable")
  }

  /**
   * Leaving the ChatGPT page drops the reason its last sign-in failed and retires one still under way, at once;
   * coming back starts a new one. The broker's part is cancelled in the background, once its start has answered.
   */
  fun leaveSignIn() {
    val underWay = synchronized(factsLock) {
      (starting == signInGeneration || services.chatgpt == Connection.CONNECTING).also { if (it) abandonSignIn() else retireSignIn() }
    }
    publishSignIn()
    signInWatch?.cancel()
    island.clear()
    scope.launch {
      if (!underWay) { publish(); return@launch }
      runCatching { synchronized(signInCalls) { cancelAbandoned() } }.onFailure { Log.w(TAG, "could not cancel the sign-in that was left", it) }
      refresh()
    }
  }

  /** Retires the sign-in and leaves its broker part to [cancelAbandoned]. */
  private fun abandonSignIn() = synchronized(factsLock) {
    retireSignIn()
    services = services.copy(chatgpt = Connection.NOT_CONNECTED)
    abandoned = true
  }

  /** Under [signInCalls]: cancels what a retired sign-in left at the broker, before another one can start there. */
  private fun cancelAbandoned() {
    if (!synchronized(factsLock) { abandoned }) return
    try {
      call("cancelChatGpt")
    } finally {
      // Refused or not, the account now says what is left.
      synchronized(factsLock) { abandoned = false }
    }
  }

  /** The current sign-in is cancelled or abandoned: how it ends is no longer this card's failure. */
  private fun retireSignIn() = synchronized(factsLock) {
    signInGeneration++
    signIn = null
    signInFailure = null
  }

  /**
   * The Jev or Fal setup page reopened after onboarding (a GUI card that Jev could not compose, or
   * voice input that needs a Fal key): the same operations as [connect], with the same validation,
   * at any step. ChatGPT is not offered here; it has its own account page.
   */
  fun setUp(service: OnboardingService, rawKey: String?): Connection {
    if (service == OnboardingService.CHATGPT) throw OnboardingException("INVALID_SERVICE", "set up jev or fal here; chatgpt has its own account page")
    connectKeyed(service, rawKey)
    return serviceStatus(service)
  }

  /**
   * The current Jev or Fal connection, read from its authority. A saved Jev key whose model is
   * still being listed is `connecting`; Fal is `unknown` when Taku Audio is not installed.
   */
  fun serviceStatus(service: OnboardingService): Connection {
    val status = when (service) {
      OnboardingService.JEV -> readJev().let { if (it != Connection.CONNECTED && jevWatch?.isActive == true) Connection.CONNECTING else it }
      OnboardingService.FAL -> readFal() ?: Connection.UNKNOWN
      OnboardingService.CHATGPT -> throw OnboardingException("INVALID_SERVICE", "set up jev or fal here; chatgpt has its own account page")
    }
    updateServices { if (service == OnboardingService.JEV) it.copy(jev = status) else if (it.fal != null) it.copy(fal = status) else it }
    return status
  }

  /**
   * Whether Jev has a decision model bound (gateway `readJev` `model`), switched on or not. A bound
   * Jev that is off was turned off by the user; only an unbound one is "not set up".
   */
  fun jevBound(): Boolean = try {
    gateway.call("readJev").optString("model").isNotEmpty()
  } catch (e: GatewayException) {
    Log.w(TAG, "jev status unavailable: ${e.code}")
    // Unknown: treat as bound, so nothing is switched on without the user asking.
    true
  }

  /** Jev: the pasted key, or with none a Jev model Magpie already serves. Fal: the pasted key. */
  private fun connectKeyed(service: OnboardingService, rawKey: String?) {
    when (service) {
      OnboardingService.JEV -> if (rawKey == null) call("enableJev") else connectJev(OnboardingRules.jevKey(rawKey))
      OnboardingService.FAL -> saveFal(OnboardingRules.key(rawKey))
      OnboardingService.CHATGPT -> Unit
    }
  }

  /**
   * Saves a Jev key and switches Jev on. The chip shows working dots for the whole wait. When the
   * key is saved but its model is not listed yet (`NO_DECISION_MODEL`, or `MAGPIE_UNAVAILABLE`
   * when Magpie's catalog did not answer), this returns normally and [finishJev] takes over.
   */
  private fun connectJev(key: String) {
    jevWatch?.cancel()
    updateServices { it.copy(jev = Connection.CONNECTING) }
    publish()
    try {
      call("connectJev", JSONObject().put("key", key))
    } catch (e: OnboardingException) {
      if (e.code != "NO_DECISION_MODEL" && e.code != "MAGPIE_UNAVAILABLE") {
        // Not connecting after all: say so at once (the gateway read stays outside factsLock).
        val jev = readJev()
        updateServices { it.copy(jev = jev) }
        publish()
        throw e
      }
      Log.i(TAG, "jev key saved; waiting for its model (${e.code})")
      finishJev()
    }
  }

  /**
   * Keeps switching Jev on with the model Magpie serves (gateway `enableJev`) until one is listed,
   * for up to [JEV_WAIT_MS]; then says why it did not connect, once.
   */
  private fun finishJev() {
    jevWatch = scope.launch {
      val deadline = SystemClock.elapsedRealtime() + JEV_WAIT_MS
      var last = "NO_DECISION_MODEL"
      while (isActive && SystemClock.elapsedRealtime() < deadline) {
        delay(JEV_POLL_MS)
        try {
          call("enableJev")
          updateServices { it.copy(jev = Connection.CONNECTED) }
          publish()
          return@launch
        } catch (e: OnboardingException) {
          last = e.code
        }
      }
      if (!isActive) return@launch
      updateServices { it.copy(jev = Connection.NOT_CONNECTED) }
      publish()
      noticeFlow.tryEmit(Notice(OnboardingService.JEV, if (last == "MAGPIE_UNAVAILABLE") JEV_NO_MAGPIE else JEV_NO_MODEL))
    }
  }

  private fun readAgents() {
    val token = generation
    val rows = try { runtimes.list(availableAgent.takeIf { ai == AiAccess.AVAILABLE }) }
    catch (_: Exception) {
      catalogFailed = true
      return
    }
    if (token != generation) return
    catalogFailed = rows.isEmpty()
    val waited = options.find { it.id == chosen }?.pending == true
    options = rows
    if (chosen in listOf("opencode", "dsh")) {
      val hasModels = runCatching {
        call("manageSystemAi", JSONObject().put("operation", "readConnection")).optJSONArray("models")?.length() ?: 0
      }.getOrDefault(0) > 0
      if (token != generation) return
      magpie = hasModels
    }
    val agent = rows.find { it.id == chosen } ?: return
    if (agent.pending) validating = true
    // A sign-in that landed after its code was reported as refused is an account to check, not a failure.
    else if (waited && agent.saved) agentError = null
    if (agent.id != "codex" && agent.phase == "failed" && validating) {
      agentError = agent.failure.ifBlank { if (agent.id == "opencode") "EXPIRED" else "INVALID_CREDENTIAL" }
      validating = false
    }
    if (agent.id == "codex" && signInFailure != null) validating = false
  }

  private fun watchTransfer() {
    val agent = options.find { it.transferring } ?: return
    transferWatch?.cancel()
    transferWatch = scope.launch {
      while (isActive && !foreground && stored() == OnboardingStep.CONNECT_AI) {
        val current = runCatching { AgentOption(agent.id, call("runtime/read", JSONObject().put("id", agent.id)), false, false) }
          .getOrNull() ?: break
        if (!isActive || foreground || stored() != OnboardingStep.CONNECT_AI) return@launch
        if (current.installed) { island.ready(agent.name); return@launch }
        if (!current.transferring) break
        island.download(agent.name, current.percent)
        delay(SIGN_IN_POLL_MS)
      }
      island.clear()
    }
  }

  private fun saveChoice(id: String?) {
    if (!Settings.Secure.putString(resolver, OnboardingRules.AGENT_SETTING, id))
      throw OnboardingException("SETTINGS_WRITE_FAILED", "Could not save the agent")
    chosen = id
  }

  fun chooseAgent(id: String) {
    if (options.isEmpty()) readAgents()
    synchronized(lock) {
      if (stored() != OnboardingStep.CONNECT_AI) throw OnboardingException("WRONG_STEP", "Open Connect AI first")
      if (options.none { it.id == id }) throw OnboardingException("RUNTIME_NOT_FOUND", "Agent unavailable")
      if (chosen != id) {
        retireAgent()
        saveChoice(id)
      } else if (browsing) generation++ // Back's cancel must not reach the attempt that starts now.
      browsing = false
      publish()
    }
  }

  /** Back to the list. The choice stays, so the list can offer it and a later return reopens it. */
  fun leaveAgent(): Unit = synchronized(lock) {
    browsing = true
    retireAgent()
  }

  /** Ends what this agent's page has under way: a sign-in is cancelled, files and saved accounts stay. */
  fun retireAgent(): Unit = synchronized(lock) {
    val id = chosen
    val retired = ++generation
    if (id == "codex") leaveSignIn()
    if (id in listOf("opencode", "claude") && (agentBusy || options.any { it.id == id && it.pending })) {
      scope.launch {
        synchronized(agentCalls) {
          if (chosen == id && generation != retired && stored() == OnboardingStep.CONNECT_AI) return@synchronized
          runCatching { call("runtime/account/cancel", JSONObject().put("id", id)) }
        }
      }
    }
    agentBusy = false
    magpie = false
    validating = false
    agentError = null
    publish()
    Unit
  }

  fun connectAgent() {
    val s = refresh()
    val agent = s.agent ?: throw OnboardingException("CHOOSE_AGENT", "Choose an agent first")
    if (!agent.installed) throw OnboardingException("RUNTIME_NOT_INSTALLED", "Confirm the download with runtime/install")
    if (browsing) chooseAgent(agent.id)
    if (agent.connected && !validating || agent.pending) return
    when {
      agent.saved -> agentAction(agent, "activate")
      agent.id == "codex" -> connect(OnboardingService.CHATGPT)
      agent.id == "dsh" -> throw OnboardingException("KEY_SOURCE_REQUIRED", "Use runtime/account/save")
      else -> agentAction(agent, "login")
    }
  }

  /** A pending choice is never the system default. Only the last successful handoff may select it. */
  fun agentAction(agent: AgentOption, action: String, value: String = "") {
    val id = agent.id
    val token = synchronized(lock) {
      if (stored() != OnboardingStep.CONNECT_AI || id != chosen) throw OnboardingException("WRONG_STEP", "Agent changed")
      if (agentBusy) throw OnboardingException("BUSY", "Already connecting")
      agentBusy = true
      agentError = null
      publish()
      generation
    }
    fun current() = generation == token && chosen == id && stored() == OnboardingStep.CONNECT_AI
    val target = JSONObject().put("id", id)
    try {
      synchronized(agentCalls) {
        if (!current()) return
        when (action) {
          "download" -> runtimes.download(agent, value.ifEmpty { null })
          "pause" -> call("runtime/install/cancel", target)
          "login" -> {
            if (agent.id !in listOf("opencode", "claude")) throw OnboardingException("INVALID_SERVICE", "No subscription")
            if (!agent.pending || value == "restart") {
              if (agent.pending) call("runtime/account/cancel", target)
              call("runtime/account/login", target)
            }
            if (current()) validating = true
          }
          "cancel" -> {
            call("runtime/account/cancel", target)
            if (current()) validating = false
          }
          "code" -> {
            runtimes.credential(id, value, true)
            if (current()) validating = true
          }
          "key", "magpie", "activate" -> {
            if (action == "key") runtimes.credential(id, value, false)
            if (action == "magpie") {
              // An OpenCode Go attempt owns the account until it is cancelled.
              if (id == "opencode" && agent.pending) call("runtime/account/cancel", target)
              if (!current()) return
              call("runtime/account/save", JSONObject().put("id", id)
                .put("connectionMode", "magpie").put("magpieModel", ""))
            }
            OnboardingRules.activate(::current, {
              if (!call("runtime/account/verify", target).optBoolean("verified"))
                throw OnboardingException("INVALID_CREDENTIAL", "Account verification failed")
            }, { call("runtime/test", target).optBoolean("ok") }, {
              if (call("runtime/select", target).optString("active") != id)
                throw OnboardingException("RUNTIME_UNAVAILABLE", "Agent was not selected")
            })
            if (current()) validating = false
          }
          else -> throw OnboardingException("INVALID_ARGUMENT", "Unknown setup action")
        }
      }
    } catch (e: Exception) {
      val code = (e as? OnboardingException)?.code ?: (e as? GatewayException)?.code ?: "RUNTIME_UNAVAILABLE"
      if (current()) { agentError = code; validating = false }
      throw OnboardingException(code, "Agent setup failed")
    } finally {
      if (current()) {
        runCatching { refresh() }.onFailure { if (current()) agentError = "ACCOUNT_UNAVAILABLE" }
        synchronized(lock) {
          if (current()) {
            agentBusy = false
            publish()
            if (!foreground && action == "download") watchTransfer()
          }
        }
      }
    }
  }

  /** Cancels a pending ChatGPT sign-in, as the account page's "Cancel this sign-in". */
  fun cancelSignIn(): State {
    abandonSignIn()
    signInWatch?.cancel()
    island.clear()
    synchronized(signInCalls) { cancelAbandoned() }
    return refresh()
  }

  /** Exit immediately without calling the broker, changing credentials or waiting for a key save. */
  fun dismiss(): State = synchronized(lock) {
    write(OnboardingRules.dismiss(stored()))
    retireAgent()
    poll?.cancel()
    signInWatch?.cancel()
    retireSignIn()
    island.clear()
    publish()
  }

  fun canResume(): Boolean {
    if (stored() != OnboardingStep.DISMISSED) return false
    readAccount()
    return OnboardingRules.canResume(publish().facts)
  }

  /** A deliberate return from Settings. Never reset the name, credentials or test mode. */
  fun resumeSetup() = synchronized(lock) {
    readAccount()
    val step = OnboardingRules.resume(stored(), ai)
    if (!phoneReady()) throw OnboardingException("NOT_READY", "Unlock and finish device setup first")
    write(step)
    generation++ // The cancel that Set up later queued must not reach a sign-in started from here.
    browsing = false
    resumed = true
    if (chosen == null) {
      readAgents()
      if (OnboardingRules.codexOnly(options.map { it.id })) saveChoice("codex")
    }
    publish()
    if (foreground) setForeground(true)
  }

  /** Start over without clearing accounts or Memory. Test mode keeps the intro visible. */
  fun reset(): State = synchronized(lock) {
    retireAgent()
    saveChoice(null)
    browsing = false
    resumed = false
    write(OnboardingStep.INTRO)
    retireSignIn()
    refresh().also { if (foreground) setForeground(true) }
  }

  /** The authoritative snapshot for Agents; dismiss can return local progress without external reads. */
  fun describe(refreshSources: Boolean = true): JSONObject {
    val s = if (refreshSources) refresh(full = true) else publish()
    val decision = s.decision
    return JSONObject()
      .put("setting", OnboardingRules.SETTING)
      .put("testModeSetting", OnboardingRules.TEST_SETTING)
      .put("testMode", s.facts.testMode)
      .put("canResume", OnboardingRules.canResume(s.facts))
      .put("stored", s.facts.stored?.id ?: JSONObject.NULL)
      .put("visible", decision is OnboardingDecision.Show)
      .put("step", s.step?.id ?: JSONObject.NULL)
      .put("hiddenReason", (decision as? OnboardingDecision.Hidden)?.reason ?: JSONObject.NULL)
      .put("phoneReady", s.facts.phoneReady)
      .put("ai", s.facts.ai.id)
      .put("nameSet", s.facts.nameSet ?: JSONObject.NULL)
      .put("canFinish", s.canFinish)
      .put("canDismiss", s.step == OnboardingStep.CONNECT_AI)
      .put("services", JSONObject()
        .put("agent", JSONObject().put("runtime", s.chosenAgent ?: s.agents.find { it.active }?.id ?: JSONObject.NULL)
          .put("connection", (s.agent ?: s.agents.find { it.active })?.connection?.id ?: Connection.UNKNOWN.id))
        .put("jev", s.services.jev.id)
        .put("fal", s.services.fal?.id ?: JSONObject.NULL))
      .put("agents", org.json.JSONArray().also { list -> s.agents.forEach { list.put(it.describe()) } })
      .put("chosenAgent", s.chosenAgent ?: JSONObject.NULL)
      .put("agentSignIn", if (s.step == OnboardingStep.CONNECT_AI) challenge(s) else JSONObject.NULL)
      .put("agentFailure", s.agentFailure ?: s.agent?.failure?.takeIf { it.isNotEmpty() }
        ?: s.signInFailure?.id?.takeIf { s.chosenAgent == "codex" } ?: JSONObject.NULL)
  }

  private fun challenge(state: State): Any {
    val agent = state.agent ?: return JSONObject.NULL
    val codex = agent.id == "codex"
    val url = if (codex) state.signIn?.url else agent.url
    if (url.isNullOrBlank()) return JSONObject.NULL
    return JSONObject().put("runtime", agent.id).put("url", url)
      .put("kind", if (agent.id == "claude") "paste_code" else "device_code")
      .put("code", if (codex) state.signIn?.code else agent.code)
  }

  private fun shownStep(facts: OnboardingFacts): OnboardingStep = when (val decision = OnboardingRules.decide(facts)) {
    is OnboardingDecision.Show -> decision.step
    is OnboardingDecision.Hidden -> throw OnboardingException(
      when (decision.reason) {
        OnboardingRules.HIDDEN_PHONE -> "PHONE_NOT_READY"
        OnboardingRules.HIDDEN_AI_UNKNOWN -> "AI_STATUS_UNKNOWN"
        else -> "ALREADY_COMPLETED"
      },
      "onboarding is not showing (${decision.reason})",
    )
  }

  /**
   * Follows a device-code sign-in the user completes on another device: the card shows the code
   * while Home is in front; if they leave Home meanwhile, the island shows "Signing in…" and a
   * brief "Connected" when it lands, and the assistant brings Home back on success.
   */
  private fun watchSignIn() {
    signInWatch?.cancel()
    signInWatch = scope.launch {
      val deadline = SystemClock.elapsedRealtime() + SIGN_IN_MS
      try {
        while (isActive && !OnboardingRules.isTerminal(stored()) && SystemClock.elapsedRealtime() < deadline) {
          delay(SIGN_IN_POLL_MS)
          runCatching { readAccount(); publish() }
          if (!isActive || OnboardingRules.isTerminal(stored())) return@launch
          when (services.chatgpt) {
            Connection.CONNECTING, Connection.UNKNOWN -> if (foreground) island.clear() else island.signingIn()
            Connection.CONNECTED -> {
              // The pill is for while Home is away; in front, the card itself turns connected.
              if (!foreground) {
                island.connected()
                delay(CONNECTED_PILL_MS)
              }
              return@launch
            }
            Connection.NOT_CONNECTED -> return@launch
          }
        }
      } finally {
        island.clear()
      }
    }
  }

  private fun publish(): State = synchronized(lock) {
    var facts = facts()
    if (OnboardingRules.shouldComplete(facts)) {
      write(OnboardingStep.COMPLETED)
      facts = facts()
    } else {
      // Persist a skipped step so Agents and a later resume see where the card really is.
      val shown = (OnboardingRules.decide(facts) as? OnboardingDecision.Show)?.step
      if (shown != null && facts.stored != null && shown != facts.stored) { write(shown); facts = facts() }
    }
    return snapshotOf(facts).also { mutable.value = it }
  }

  /** Shows a sign-in change at once: [publish] can wait for another action's provider call. */
  private fun publishSignIn() = mutable.update { snapshotOf(it.facts) }

  private fun snapshotOf(facts: OnboardingFacts) =
    State(facts, OnboardingRules.decide(facts), userName.takeIf { OnboardingRules.isNameSet(it) }, services,
      signIn.takeIf { services.chatgpt == Connection.CONNECTING },
      signInFailure.takeIf { facts.stored == OnboardingStep.CONNECT_AI },
      options, chosen, agentError, magpie, agentBusy, validating, catalogFailed, browsing, resumed)

  private fun facts() = OnboardingFacts(stored(), phoneReady(), ai, nameSet(),
    Settings.Secure.getString(resolver, OnboardingRules.TEST_SETTING) == "1")

  private fun nameSet(): Boolean? = if (nameKnown) OnboardingRules.isNameSet(userName) else null

  private fun stored(): OnboardingStep? = OnboardingStep.parse(Settings.Secure.getString(resolver, OnboardingRules.SETTING))

  private fun write(step: OnboardingStep) {
    if (step == OnboardingStep.COMPLETED) saveChoice(null)
    val saved = try {
      Settings.Secure.putString(resolver, OnboardingRules.SETTING, step.id)
    } catch (e: SecurityException) {
      Log.w(TAG, "cannot write ${OnboardingRules.SETTING}", e)
      false
    }
    if (!saved) throw OnboardingException("SETTINGS_WRITE_FAILED", "could not save ${OnboardingRules.SETTING}")
  }

  private fun phoneReady(): Boolean {
    val provisioned = Settings.Global.getInt(resolver, Settings.Global.DEVICE_PROVISIONED, 0) == 1
    // Unreadable means unconfirmed, and unconfirmed keeps the card hidden.
    val setupComplete = try {
      Settings.Secure.getInt(resolver, USER_SETUP_COMPLETE, 0) == 1
    } catch (e: SecurityException) {
      Log.w(TAG, "cannot read $USER_SETUP_COMPLETE", e)
      false
    }
    val unlocked = app.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
    return provisioned && setupComplete && unlocked
  }

  /**
   * AI availability, the ChatGPT chip and why its sign-in failed, from one account read.
   * An unsettled or failed read keeps the last settled answer for [UNSETTLED_GRACE_MS], so one
   * busy gateway call or a broker restart does not hide a card the user is working in. Longer
   * than that, it is unknown again (and an unknown status never shows the card).
   */
  private fun readAccount() {
    val generation = synchronized(factsLock) { if (abandoned) return; signInGeneration }
    val account = try {
      gateway.call("readAccount").also { accountFailures = 0 }
    } catch (e: GatewayException) {
      Log.w(TAG, "account status unavailable: ${e.code}")
      accountFailures = (accountFailures + 1).coerceAtMost(8)
      synchronized(factsLock) { if (!withinGrace()) { ai = AiAccess.UNKNOWN; services = services.copy(chatgpt = Connection.UNKNOWN); signIn = null } }
      return
    }
    val phase = account.optString("phase", "loading")
    val runtime = account.optJSONObject("agentRuntime")
    val read = when {
      account.optBoolean("aiAvailable") -> AiAccess.AVAILABLE
      // The runtime host or Magpie has not answered yet, as during boot.
      runtime?.optBoolean("checking") == true -> AiAccess.UNKNOWN
      // Still reading, or a finished sign-in being confirmed: not settled either way.
      phase in UNSETTLED_PHASES && (runtime?.optString("id") ?: "codex") == "codex" -> AiAccess.UNKNOWN
      else -> AiAccess.UNAVAILABLE
    }
    val chatgpt = when {
      account.optBoolean("chatgptConnected") -> Connection.CONNECTED
      phase in SIGNING_IN_PHASES -> Connection.CONNECTING
      phase == "loading" -> Connection.UNKNOWN
      else -> Connection.NOT_CONNECTED
    }
    // Read the previous chip and write the new one atomically, so concurrent reads agree on
    // whether this card was signing in and neither overwrites the other's Jev or Fal update.
    synchronized(factsLock) {
      // Read before the sign-in was retired: it may still show it as pending.
      if (generation != signInGeneration) return
      if (read != AiAccess.UNKNOWN) {
        availableAgent = runtime?.optString("id") ?: "codex"
        ai = read
        settledAt = SystemClock.elapsedRealtime()
      }
      else if (!withinGrace()) ai = AiAccess.UNKNOWN
      if (chatgpt != Connection.UNKNOWN || !withinGrace()) {
        signInFailure = OnboardingRules.signInFailure(chatgpt, account.optString("failure"), signInFailure,
          attempted = attempt == generation && services.chatgpt == Connection.CONNECTING, shownCode = signIn != null)
        services = services.copy(chatgpt = chatgpt)
        // Only "pending" carries a code; starting, verifying and every settled phase clear it.
        signIn = if (phase == "pending") OnboardingRules.deviceCode(account.optString("url"), account.optString("code")) else null
        attempt = OnboardingRules.attempt(attempt, generation, signIn)
      }
    }
  }

  /** A settled account answer is recent enough to stand in for an unsettled or failed read. Under [factsLock]. */
  private fun withinGrace(): Boolean = ai != AiAccess.UNKNOWN && SystemClock.elapsedRealtime() - settledAt < UNSETTLED_GRACE_MS

  private fun updateServices(change: (Services) -> Services) = synchronized(factsLock) { services = change(services) }

  private fun readJev(): Connection = try {
    if (gateway.call("readJev").optBoolean("ready")) Connection.CONNECTED else Connection.NOT_CONNECTED
  } catch (e: GatewayException) {
    Log.w(TAG, "jev status unavailable: ${e.code}")
    Connection.UNKNOWN
  }

  /** Null when Taku Audio is not installed (component builds): the Fal chip is hidden. */
  private fun readFal(): Connection? {
    if (app.packageManager.resolveContentProvider(AUDIO.authority!!, 0) == null) return null
    return try {
      if (audio(JSONObject().put("action", "read")).optJSONObject("fal")?.optBoolean("configured") == true) Connection.CONNECTED
      else Connection.NOT_CONNECTED
    } catch (e: OnboardingException) {
      Log.w(TAG, "fal status unavailable: ${e.code}")
      Connection.UNKNOWN
    }
  }

  private fun saveFal(key: String) {
    audio(JSONObject().put("action", "saveFalKey").put("key", key))
  }

  private fun call(action: String, params: JSONObject = JSONObject()): JSONObject = try {
    gateway.call(action, params)
  } catch (e: GatewayException) {
    throw OnboardingException(e.code, e.message ?: e.code)
  }

  private fun audio(arg: JSONObject): JSONObject {
    val bundle = try {
      resolver.call(AUDIO, "settings", arg.toString(), null)
    } catch (e: RuntimeException) {
      throw OnboardingException("AUDIO_UNAVAILABLE", e.message ?: "Taku Audio is unavailable")
    } ?: throw OnboardingException("AUDIO_UNAVAILABLE", "Taku Audio is unavailable")
    val envelope = envelope(bundle.getString("result"), "AUDIO_UNAVAILABLE", "Taku Audio")
    if (!envelope.optBoolean("ok")) {
      val code = envelope.optString("code").ifBlank { "KEY_NOT_SAVED" }
      throw OnboardingException(if (code == "INVALID_ARGUMENT") "INVALID_KEY" else code, envelope.optString("message", code))
    }
    return envelope.optJSONObject("result") ?: JSONObject()
  }

  private fun readName() {
    try {
      val status = memory("status", JSONObject())
      userName = status.optString("userName")
      nameKnown = true
    } catch (e: OnboardingException) {
      Log.w(TAG, "memory status unavailable: ${e.message}")
    }
  }

  private fun saveName(name: String) {
    val config = try {
      memory("configure", JSONObject().put("userName", name))
    } catch (e: OnboardingException) {
      throw OnboardingException("NAME_NOT_SAVED", e.message ?: "Memory did not save the name")
    }
    userName = config.optString("userName", name)
    nameKnown = true
  }

  private fun memory(method: String, arg: JSONObject): JSONObject {
    val bundle = try {
      resolver.call(MEMORY, method, arg.toString(), null)
    } catch (e: RuntimeException) {
      throw OnboardingException("MEMORY_UNAVAILABLE", e.message ?: "Memory is unavailable")
    } ?: throw OnboardingException("MEMORY_UNAVAILABLE", "Memory is unavailable")
    val envelope = envelope(bundle.getString("result"), "MEMORY_UNAVAILABLE", "Memory")
    if (!envelope.optBoolean("ok")) throw OnboardingException("MEMORY_ERROR", envelope.optString("message", "Memory rejected the request"))
    return envelope.optJSONObject("result") ?: JSONObject()
  }

  /** A provider's `{ok, result}` envelope; missing or malformed is [code], never a raw JSON error. */
  private fun envelope(raw: String?, code: String, source: String): JSONObject = try {
    JSONObject(raw ?: throw OnboardingException(code, "$source returned nothing"))
  } catch (e: org.json.JSONException) {
    throw OnboardingException(code, "$source returned an invalid result")
  }

  companion object {
    private const val TAG = "TakuOnboarding"
    /** `Settings.Secure.USER_SETUP_COMPLETE` (hidden constant; per user). */
    private const val USER_SETUP_COMPLETE = "user_setup_complete"
    private const val POLL_MS = 3_000L
    private const val MAX_POLL_MS = 60_000L
    /** How long a settled account answer outlives failed or unsettled reads (a few polls). */
    private const val UNSETTLED_GRACE_MS = 15_000L
    private const val SIGN_IN_POLL_MS = 1_500L
    private const val SIGN_IN_MS = 15 * 60_000L
    private const val CONNECTED_PILL_MS = 3_000L
    private const val JEV_POLL_MS = 5_000L
    private const val JEV_WAIT_MS = 3 * 60_000L
    private const val JEV_NO_MAGPIE = "Jev key saved, but the model service isn’t running. Try connecting Jev again."
    private const val JEV_NO_MODEL = "Jev key saved, but no Jev model is available for it yet. Try connecting Jev again."
    private val UNSETTLED_PHASES = setOf("loading", "verifying")
    private val SIGNING_IN_PHASES = setOf("starting", "pending", "verifying")
    private val MEMORY: Uri = Uri.parse("content://org.agentos.memory.open-access")
    private val AUDIO: Uri = Uri.parse("content://org.agentos.audio.open-access")

    @Volatile private var instance: OnboardingRepository? = null
    fun get(context: Context): OnboardingRepository =
      instance ?: synchronized(this) { instance ?: OnboardingRepository(context).also { instance = it } }
  }
}
