package org.agentos.agent.home.island

import org.agentos.agent.home.assistant.*
import org.agentos.localapp.LocalAppKind

/** A retained hold page can show a completed reply; it is not itself a listening state. */
fun assistantCardListening(s: AssistantState, v: VoiceState): Boolean =
  s.entry == EntryMode.Voice && s.error == null && !s.working &&
    (v.phase in setOf(VoicePhase.Idle, VoicePhase.Preparing, VoicePhase.Capturing) || v.emptySuccess)

/** Status line for the island and its collapsed pill; never invented beyond what the session reports. */
fun assistantCardHeadline(s: AssistantState, v: VoiceState, zh: Boolean = false): String = when {
  s.error != null -> recognitionError(s.error, zh) ?: errorText(s.error)
  s.needsUser -> "Taku needs your confirmation to continue."
  v.target == VoiceTarget.Hold && v.phase == VoicePhase.Finalizing -> recognizing(zh)
  s.entry == EntryMode.Voice && v.startingHold -> "Starting microphone…"
  assistantCardListening(s, v) -> "Taku is listening..."
  s.turn?.reply?.isNotBlank() == true && !s.working -> s.turn.reply
  s.turn?.localApp != null && !s.working -> localAppReady(s.turn.localApp.kind, zh)
  s.turn?.headline != null -> s.turn.headline
  s.working -> s.pending?.let { "“$it”" } ?: s.turn?.userText?.let { "“$it”" } ?: "Taku is working"
  s.entry == EntryMode.Voice -> "Taku is listening..."
  else -> "Taku is here, how can I help you?"
}

// The chat card's names for the app kinds, with the figurine reminder's "is ready".
private fun localAppReady(kind: LocalAppKind, zh: Boolean) = when (kind) {
  LocalAppKind.Menu -> if (zh) "菜单 App 已就绪" else "Menu App is ready"
  LocalAppKind.Figurine -> if (zh) "3D 手办 已就绪" else "3D Figurine is ready"
}

/** A voice failure the user fixes with one tap: the card's title and its button, which the card's own tap runs too.
 * SystemUI rejects the whole card unless [actionId] is lower case with underscores (IslandPayload.validKey). */
internal enum class VoiceSetupPrompt(val error: String, val title: String, val actionId: String, val actionLabel: String) {
  FalKey(AssistantSession.VOICE_FAL_KEY_MISSING, "fal API key missing", "fal_key", "Add fal key"),
  Microphone(AssistantSession.VOICE_PERMISSION_REQUIRED, "Microphone access is off", "microphone", "Allow microphone");

  companion object {
    fun of(error: String?): VoiceSetupPrompt? = entries.firstOrNull { it.error == error }
  }
}

internal fun recognizing(zh: Boolean) = if (zh) "正在识别…" else "Transcribing…"

/** Shared by the island and the hold overlay. Never surface vendor response bodies. */
internal fun recognitionError(code: String, zh: Boolean): String? = when (code) {
  "VOICE_NETWORK_FAILED" -> if (zh) "语音识别连接失败，请检查网络后重试。" else "Voice recognition lost its connection. Check your network and try again."
  "VOICE_TIMEOUT" -> if (zh) "语音识别超时，请重试。" else "Voice recognition timed out. Please try again."
  "VOICE_AUTH_FAILED" -> if (zh) "语音服务验证失败，请检查 fal API Key。" else "Voice authentication failed. Check your fal API key."
  "VOICE_RATE_LIMITED" -> if (zh) "语音请求过于频繁，请稍后重试。" else "Too many voice requests. Try again shortly."
  "VOICE_PROVIDER_UNAVAILABLE" -> if (zh) "语音服务暂时不可用，请稍后重试。" else "The voice service is temporarily unavailable. Please try again."
  "VOICE_UNAVAILABLE" -> if (zh) "语音识别暂时不可用，请重试。" else "Voice recognition is unavailable. Please try again."
  else -> null
}

private fun errorText(code: String) = when (code) {
  "THREAD_BUSY", "THREAD_QUEUED", "BUSY" -> "Taku is still finishing the last request. Try again in a moment."
  "TASK_FAILED", "TURN_FAILED" -> "Taku couldn’t finish that."
  "GATEWAY_UNAVAILABLE" -> "Taku isn’t available right now."
  "NETWORK_UNAVAILABLE" -> "No network connection, so Taku stopped. Your request is kept."
  "VOICE_DISABLED" -> "Voice input is turned off in Taku AI settings."
  AssistantSession.VOICE_PERMISSION_REQUIRED -> "Voice input needs the microphone. Tap here to allow it."
  "VOICE_BUSY" -> "The microphone is in use. Try again in a moment."
  AssistantSession.VOICE_FAL_KEY_MISSING -> "Voice input needs a fal API key, and none is set up yet. Tap here to add your key."
  else -> "Taku couldn’t send that. Try again."
}
