package org.agentos.agent.home.assistant

/** Utterance boundary from measured audio, independent of delayed cloud preview text. */
internal class LiveTalkEndpoint {
  private var lastSpeechAt: Long? = null
  private var handedAt: Long? = null
  fun reset() { lastSpeechAt = null; handedAt = null }
  fun handoff(now: Long) { handedAt = now }
  fun observe(level: Float, now: Long) {
    if (level.isFinite() && level > 0.18f) lastSpeechAt = now
  }
  // A short pause inside a sentence (e.g. "please only reply: ...") is not submission.
  // Keep the microphone open through a three-second pause; cloud preview latency is irrelevant.
  fun shouldFinish(now: Long): Boolean {
    // A silent handoff has no speech endpoint. Release the dictation lease so the
    // live provider can start listening, without submitting an empty message.
    val speech = lastSpeechAt
    if (speech != null) return now - speech >= 3_000
    return handedAt?.let { now - it >= 650 } ?: false
  }
}
