package org.agentos.agent.home.assistant

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * Where the island's "Allow microphone" leads: the prompt has done its job and leaves the island,
 * and Taku Audio asks for its permission over whatever was on screen. No window of its own.
 */
internal class MicrophoneAccessActivity : Activity() {
  override fun onCreate(state: Bundle?) {
    super.onCreate(state)
    try {
      AssistantSession.get(this).clearVoiceSetupError(AssistantSession.VOICE_PERMISSION_REQUIRED)
      requestMicrophone()
    } finally {
      finish()
    }
  }

  /** A disabled Taku Audio, or one older than its permission page, cannot ask: its App info can still allow it. */
  private fun requestMicrophone() {
    if (!opened(MicrophoneAccess.request())) opened(MicrophoneAccess.appInfo())
  }

  private fun opened(page: Intent): Boolean = try {
    startActivity(page)
    true
  } catch (_: ActivityNotFoundException) {
    false
  } catch (_: SecurityException) {
    false
  }

  companion object {
    fun intent(context: Context): Intent = Intent(context, MicrophoneAccessActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
}
