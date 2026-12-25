package org.agentos.agent.shared.nsh

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import android.util.Log
import org.json.JSONObject

/** The render host's control provider, which answers also while its main thread does not. Call off the main thread. */
internal class NshRenderHost(private val resolver: ContentResolver) {
  /** Names the process that renders now; another one has another name. Null when it does not say. */
  fun instance(): String? = call("host/instance", JSONObject())?.optString("instanceId")?.ifEmpty { null }

  /**
   * Asks the process [instanceId], which has not answered the mount [mountId], to end so that a new one can
   * take over. True when it will; it refuses when it is well, is another process, or was restarted lately.
   */
  fun restart(instanceId: String, mountId: String): Boolean =
    call("host/restart", JSONObject().put("instanceId", instanceId).put("mountId", mountId))?.optBoolean("restarting", false) == true

  private fun call(method: String, input: JSONObject): JSONObject? = try {
    // Unstable, because the process this talks to is one that may end, on request even.
    val reply: Bundle? = resolver.acquireUnstableContentProviderClient(HOST)?.use { it.call(method, input.toString(), null) }
    val envelope = JSONObject(reply?.getString("result") ?: "{}")
    if (!envelope.optBoolean("ok", false)) Log.w(TAG, "$method: ${envelope.optString("code", "UNAVAILABLE")}")
    envelope.optJSONObject("result")?.takeIf { envelope.optBoolean("ok", false) }
  } catch (failure: Exception) {
    Log.w(TAG, "$method was not answered", failure)
    null
  }

  private companion object {
    const val TAG = "NshRenderHost"
    val HOST: Uri = Uri.parse("content://org.agentos.nshgenui.host")
  }
}
