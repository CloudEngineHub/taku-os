package org.agentos.agent.home.ui.onboarding

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import org.agentos.agent.home.design.TakuTheme
import org.agentos.agent.home.onboarding.AgentOption
import org.agentos.agent.home.onboarding.Connection
import org.agentos.agent.home.onboarding.OnboardingRepository
import org.agentos.agent.home.onboarding.OnboardingRules
import org.agentos.agent.home.onboarding.OnboardingService
import org.agentos.agent.home.onboarding.SignInFailure

private fun mb(bytes: Long) = "${(bytes.coerceAtLeast(0) + 999999) / 1000000} MB"

@Composable
private fun Primary(label: String, enabled: Boolean = true, click: () -> Unit) {
  Row(Modifier.fillMaxWidth()) { IslandButton(label, IslandButtonStyle.Primary, enabled, click) }
}

@Composable
private fun Note(text: String) {
  BasicText(text, style = TakuTheme.type.bodyMd.copy(color = TakuTheme.colors.islandText))
}

@Composable
private fun Link(label: String, click: () -> Unit) {
  Box(Modifier.fillMaxWidth().heightIn(min = 40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = click),
    contentAlignment = Alignment.Center) {
    BasicText(label, style = TakuTheme.type.bodyLgMedium.copy(color = TakuTheme.colors.islandText))
  }
}

/** In place of the agents until the list arrives, or why it did not. */
@Composable
internal fun AgentsNotLoaded(state: OnboardingRepository.State, actions: OnboardingActions) {
  if (!state.catalogFailed) { Note("Loading AI agents…"); return }
  Note("Couldn’t load AI agents.")
  Primary("Try again", !actions.busy) { actions.retryList() }
}

@Composable
private fun Mark(agent: AgentOption) {
  if (agent.id == "codex") ServiceMark(OnboardingService.CHATGPT)
  else SvgAsset("onboarding/${agent.id}.svg", 20.dp, 20.dp)
}

private val AgentOption.method get() = when (id) {
  "claude" -> "Claude Pro/Max or API key"
  "opencode" -> "Sign in with OpenCode Go"
  "dsh" -> "DeepSeek API key"
  else -> "Sign in with ChatGPT"
}

@Composable
internal fun AgentChoices(state: OnboardingRepository.State, actions: OnboardingActions, choose: (String) -> Unit) {
  Note("It answers questions and gets things done. You can change it later in Settings.")
  if (state.catalogFailed || state.agents.isEmpty()) { AgentsNotLoaded(state, actions); return }
  for (agent in state.agents) {
    val unavailable = agent.state == "unavailable"
    val detail = when {
      unavailable -> "Not available right now"
      agent.connected -> "✓"
      agent.state == "downloading" -> "${agent.percent}%"
      agent.state == "paused" -> "Paused"
      agent.id == state.chosenAgent -> "Continue setup"
      agent.installed -> "Ready"
      agent.quoted -> mb(agent.left)
      else -> "Checking…"
    }
    val hit = Modifier.alpha(if (unavailable) .55f else 1f)
      .clickable(enabled = !actions.busy, role = Role.Button) {
        if (unavailable) actions.retryList() else choose(agent.id)
      }.semantics { contentDescription = "${agent.name}, ${agent.method}, $detail" }
    Well(hit) {
      Mark(agent)
      Column(Modifier.weight(1f)) {
        BasicText(agent.name, style = TakuTheme.type.bodyLgMedium.copy(color = TakuTheme.colors.islandChipText))
        Note(agent.method)
      }
      Note(detail)
    }
  }
}

/** What the agent is for, once it is connected. */
private val AgentOption.purpose get() = when (id) {
  "opencode" -> "Get things done with the model you choose"
  "claude" -> "Reason through and finish longer tasks"
  "dsh" -> "Think and plan with DeepSeek models"
  else -> "Answer questions, write and plan"
}

@Composable
internal fun AgentTitle(agent: AgentOption, connected: Boolean) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      if (connected) ConnectedDisc() else Mark(agent)
      BasicText(if (connected) "${agent.name} connected" else "Connect ${agent.name}",
        style = TakuTheme.type.headingLg.copy(color = TakuTheme.colors.islandTextStrong))
    }
    Note(if (connected) agent.purpose else agent.method)
  }
}

private fun failure(code: String, agent: AgentOption) = when (code) {
  "INVALID_CREDENTIAL", "INVALID_KEY" -> if (agent.id == "claude" && agent.pending) "That code wasn’t accepted. Paste it again or get a new link."
    else if (agent.auth == "api_key") "That key isn’t valid. Check it and try again." else "Sign-in wasn’t accepted. Try again."
  "EXPIRED" -> "This code has expired."
  "NETWORK_FAILED", "RUNTIME_ADDRESS_REFUSED" -> "Check your connection and DNS settings, then try again."
  "QUOTA_EXCEEDED" -> "The account has reached its usage limit. Check your plan."
  "NO_MODEL" -> if (agent.id == "opencode" && agent.failure == "NO_MODEL") "This OpenCode account has no Go plan." else "No models are available."
  "TASKS_RUNNING", "BUSY" -> "Taku is still finishing a task. Try again in a moment."
  "RUNTIME_INVALID_MANIFEST" -> "Update your system to install this agent."
  "RUNTIME_DOWNLOAD_FAILED" -> "Download stopped. Check your connection."
  "RUNTIME_DOWNLOAD_BUSY" -> "Another download is in progress."
  "RUNTIME_STORAGE_ERROR" -> "Free up space and try again."
  "RUNTIME_INTEGRITY_FAILED" -> "The download was damaged."
  "RUNTIME_COST_CHANGED" -> "The download changed. Confirm the new size."
  "RUNTIME_UNAVAILABLE" -> "${agent.name} couldn’t start."
  "ACCOUNT_LOGIN_FAILED" -> if (agent.id == "claude") "Claude sign-in didn’t start. Try again." else "Sign-in failed. Try again."
  else -> "Couldn’t connect. Try again."
}

/** Tapping outside only closes the dialog; the page behind it offers the same way forward. */
@Composable
private fun ChoiceDialog(title: String, body: String, confirm: String, cancel: String, accept: () -> Unit, decline: () -> Unit, close: () -> Unit) {
  Dialog(onDismissRequest = close) {
    Column(Modifier.clip(RoundedCornerShape(28.dp)).background(TakuTheme.colors.islandSolid).padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp)) {
      BasicText(title, style = TakuTheme.type.headingLg.copy(color = TakuTheme.colors.islandTextStrong))
      if (body.isNotEmpty()) Note(body)
      Primary(confirm, click = accept)
      Link(cancel, decline)
    }
  }
}

@Composable
private fun Download(agent: AgentOption, state: OnboardingRepository.State, actions: OnboardingActions) {
  val size = mb(agent.left)
  val error = agent.failure.ifEmpty { state.agentFailure.orEmpty() }
  val transferring = agent.state == "downloading"
  val pause = transferring && agent.left > 0
  val other = state.agents.find { it.id != agent.id && it.state == "downloading" }
  var ask by remember(other?.id, agent.left, agent.metered) { mutableStateOf(false) }
  when {
    agent.missing > 0 -> Note("Free up ${mb(agent.missing)} more to continue.")
    error.isNotEmpty() -> Note(failure(error, agent))
  }
  if (error == "RUNTIME_INVALID_MANIFEST") return
  if (agent.transferring) {
    Note(when {
      agent.state == "pausing" -> "Pausing…"
      agent.state == "removing" -> "Removing…"
      !pause -> "Verifying…"
      else -> "Downloading… ${mb(agent.done)} of ${mb(agent.total)}"
    })
    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(TakuTheme.colors.islandChip)) {
      Spacer(Modifier.fillMaxWidth(agent.percent / 100f).height(4.dp).background(TakuTheme.colors.accentPositive))
    }
    if (agent.metered) Note("You’re on mobile data.")
    if (pause) Row(Modifier.fillMaxWidth()) {
      IslandButton("Pause", IslandButtonStyle.Secondary, !state.agentBusy) { actions.agent(agent, "pause") }
    }
  } else if (!agent.quoted) {
    Note("Not available right now")
    Primary("Try again") { actions.retryList() }
  } else {
    val mobile = agent.metered && agent.left > 0
    if (agent.state == "paused") Note("Paused · $size left")
    Note(when {
      agent.left == 0L -> "The files are already on this phone."
      mobile -> "You’re on mobile data. This download uses $size."
      else -> "${agent.name} needs a one-time download of $size. Wi-Fi recommended."
    })
    val label = when {
      mobile -> "Download anyway"
      agent.state == "paused" -> "Resume"
      agent.state == "failed" -> "Try again"
      agent.left == 0L -> "Install"
      else -> "Download"
    }
    Primary(label, !state.agentBusy && agent.missing == 0L) {
      if (other != null) ask = true else actions.agent(agent, "download")
    }
    if (ask && other != null) ChoiceDialog("Pause ${other.name} and download ${agent.name}?", size, label, "Cancel",
      { ask = false; actions.agent(agent, "download", other.id) }, { ask = false }, { ask = false })
  }
}

@Composable
internal fun AgentPage(agent: AgentOption, state: OnboardingRepository.State, actions: OnboardingActions, back: () -> Unit) {
  if (!agent.installed) {
    AgentTitle(agent, false)
    Download(agent, state, actions)
    return
  }
  val error = state.agentFailure
  val codex = agent.id == "codex"
  val claude = agent.id == "claude"
  val go = agent.id == "opencode"
  val busy = state.agentBusy
  var keyMode by remember { mutableStateOf(agent.id == "dsh" || claude && agent.auth == "api_key") }
  // The key or code stays in its field while it is saved and checked. Never put in saved instance state.
  var draft by remember(keyMode) { mutableStateOf("") }
  var replaceKey by remember { mutableStateOf(false) }
  var started by remember { mutableStateOf(false) }
  var activated by remember(agent.pending) { mutableStateOf(false) }
  val ready = if (codex) state.services.chatgpt == Connection.CONNECTED else agent.saved && !agent.pending
  // Run once per arrival, and once more on the transition from a pending challenge to an account.
  LaunchedEffect(ready, agent.pending, busy, state.asksForCode, error, state.validating, keyMode) {
    if (busy || agent.pending || error != null || actions.repository.state.value.openAgent != agent.id) return@LaunchedEffect
    when {
      ready && !activated && !replaceKey && (!agent.connected || state.validating) -> {
        activated = true
        actions.agent(agent, "activate")
      }
      ready -> Unit
      started -> Unit
      codex && state.asksForCode -> { started = true; actions.connectChatGpt() }
      !keyMode && !codex -> { started = true; actions.agent(agent, "login") }
    }
  }
  val expired = error == "EXPIRED" || codex && state.signInFailure == SignInFailure.EXPIRED
  val recheck = OnboardingRules.canRecheck(ready, error)
  fun check() = actions.agent(agent, "activate")
  /** Ends the sign-in or failure on screen and asks for a key, whatever is saved. */
  fun askForKey() {
    actions.repository.retireAgent()
    keyMode = true
    replaceKey = true
  }
  var closed by remember(error, expired, busy) { mutableStateOf(false) }
  if (!closed && !busy) when {
    expired -> ChoiceDialog("This code has expired", "", "New code", "Skip for now",
      { if (codex) actions.connectChatGpt() else actions.agent(agent, "login", "restart") }, actions::dismiss, { closed = true })
    error == "RUNTIME_UNAVAILABLE" && ready -> ChoiceDialog("${agent.name} couldn’t start.", "", "Try again", "Choose another",
      ::check, back, { closed = true })
    keyMode && error in listOf("INVALID_CREDENTIAL", "NETWORK_FAILED", "QUOTA_EXCEEDED", "NO_MODEL") ->
      ChoiceDialog("Couldn’t connect to ${agent.name}", failure(error!!, agent), "Try again", "Skip for now",
        { closed = true; if (recheck) check() }, actions::dismiss, { closed = true })
  }
  if (codex && !ready) {
    ChatGptPage(state, actions)
    if (error != null) Note(failure(error, agent))
    return
  }
  AgentTitle(agent, false)
  if (ready && error == null && !replaceKey && !(keyMode && draft.isNotEmpty())) {
    if (activated && !busy && !state.validating) Primary("Check connection") { actions.retryList() }
    else Note("Connecting…")
    return
  }
  // A refused code is explained under its field.
  if (error != null && !(claude && !keyMode && agent.url.isNotEmpty())) Note(failure(error, agent))
  when {
    codex || recheck && draft.isEmpty() && !replaceKey -> {
      Primary("Try again", !busy, ::check)
      if (keyMode) Link("Use a different key", ::askForKey)
      else if (claude) Link("Use an API key instead", ::askForKey)
    }
    keyMode -> {
      SecretSteps(agent, actions, busy, true, error, draft) { draft = it }
      if (claude && !busy) Link("Sign in with Claude instead") { keyMode = false; replaceKey = false; started = true; actions.agent(agent, "login") }
    }
    claude -> {
      SecretSteps(agent, actions, busy, false, error, draft) { draft = it }
      // Also while the link is still being fetched, which can take ten seconds.
      Link("Use an API key instead", ::askForKey)
    }
    go -> when {
      error == "NO_MODEL" -> Link("Try another agent", back)
      agent.pending && agent.url.isNotBlank() -> {
        CopyStep(1, "Open this link below", "link", agent.url, actions)
        Step(2, "Sign in to OpenCode")
        CopyStep(3, "Enter the code and approve", "code", agent.code, actions)
      }
      busy || agent.pending || error == null -> Note("Connecting…")
      else -> Primary(if (expired) "New code" else "Try again") { actions.agent(agent, "login", "restart") }
    }
  }
  if ((go || agent.id == "dsh") && state.magpie && !busy) {
    Link("Use Magpie models instead") { actions.agent(agent, "magpie") }
  }
}

@Composable
private fun CopyStep(index: Int, title: String, kind: String, value: String, actions: OnboardingActions, open: Boolean = false) {
  var copied by remember(value) { mutableStateOf(false) }
  LaunchedEffect(copied) { if (copied) { delay(2000); copied = false } }
  val uri = Uri.parse(value)
  val allowed = open && uri.scheme == "https" && uri.host in listOf("claude.ai", "console.anthropic.com", "platform.claude.com")
  Step(index, title) {
    CopyWell(kind, value.removePrefix("https://"), TakuTheme.type.bodyLg.copy(color = TakuTheme.colors.islandTextStrong), copied,
      onOpen = if (!allowed) null else ({
        runCatching { actions.context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
          .onFailure { actions.toast("Couldn’t open the browser. Copy the link instead.") }
      })) {
      copied = actions.copy(kind, value)
    }
  }
}

/** A key, or the code Claude's page shows: where to get it, then its field, locked while it is checked. */
@Composable
private fun SecretSteps(agent: AgentOption, actions: OnboardingActions, busy: Boolean, key: Boolean, error: String?,
  draft: String, change: (String) -> Unit) {
  var shown by remember(key) { mutableStateOf(true) }
  val keyboard = LocalSoftwareKeyboardController.current
  val valid = if (key) runCatching { OnboardingRules.agentKey(agent.id, draft) }.isSuccess else draft.isNotBlank() && agent.url.isNotEmpty()
  val connecting = busy || agent.phase == "verifying"
  fun submit() {
    if (connecting || !valid) return
    keyboard?.hide()
    actions.agent(agent, if (key) "key" else "code", draft)
  }
  @Composable
  fun NewLink() { if (!connecting) Link("Get a new link") { change(""); actions.agent(agent, "login", "restart") } }
  if (key) {
    val anthropic = agent.id == "claude"
    CopyStep(1, if (anthropic) "Sign in to Anthropic Console" else "Sign in to DeepSeek", "link",
      if (anthropic) "https://console.anthropic.com/settings/keys" else "https://platform.deepseek.com/api_keys", actions)
    Step(2, "Create and copy an API key")
  } else {
    if (agent.url.isEmpty()) {
      if (error == null) Note(if (agent.phase == "verifying") "Connecting…" else "Preparing sign-in…") else NewLink()
      return
    }
    CopyStep(1, "Open this link", "link", agent.url, actions, true)
    Step(2, "Sign in and approve")
  }
  val hint = if (key) "API key" else "Sign-in code"
  Step(3, if (key) "Paste the key below" else "Paste the code shown on the page") {
    SecretInput(draft, hint, hint, connecting, shown, { shown = !shown }, change, ::submit)
    if (key && draft.isNotEmpty() && !valid) Note(if (agent.id == "dsh") "Enter a sk-… key." else "Enter a sk-ant-… key.")
    if (!key && error != null) Note(failure(error, agent))
  }
  Primary(if (connecting) "Connecting…" else "Connect", valid && !connecting, ::submit)
  if (!key) NewLink()
}
