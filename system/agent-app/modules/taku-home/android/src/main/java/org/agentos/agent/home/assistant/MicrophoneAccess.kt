package org.agentos.agent.home.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings

/**
 * Taku Audio's microphone permission. Taku Audio records for a hold, dictation and Live Talk alike,
 * so none of them starts without it. Only the user grants it, in Android's own dialog: the ROM
 * grants no runtime permission in advance (system/audio-engine/ROM.md).
 */
internal object MicrophoneAccess {
  /** The Audio Engine's own code for this refusal, so a check here and one there read the same. */
  const val DENIED = "PERMISSION_DENIED"
  private const val AUDIO_PACKAGE = "org.agentos.audio"

  /** False when Taku Audio itself is absent: that is VOICE_UNAVAILABLE, which no permission fixes. */
  fun missing(context: Context): Boolean = EngineVoiceInput.available(context) &&
    context.packageManager.checkPermission(Manifest.permission.RECORD_AUDIO, AUDIO_PACKAGE) != PackageManager.PERMISSION_GRANTED

  /** Android's dialog for Taku Audio, or its App info once Android will not ask again. */
  fun request(): Intent = Intent().setClassName(AUDIO_PACKAGE, "$AUDIO_PACKAGE.AudioPermissionActivity")
    .putExtra("permissions", arrayOf(Manifest.permission.RECORD_AUDIO))

  /** Taku Audio's App info, where the user can enable it and allow the microphone by hand. */
  fun appInfo(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$AUDIO_PACKAGE"))
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
