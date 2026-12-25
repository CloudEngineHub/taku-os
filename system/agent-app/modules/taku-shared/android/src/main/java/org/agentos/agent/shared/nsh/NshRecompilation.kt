package org.agentos.agent.shared.nsh

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import org.json.JSONObject

/**
 * Tells Taku Assistant, which keeps the source of every project, that a surface shows [NshProject]s whose
 * bundle is outdated. Taku Assistant decides whether there is anything to compile. Call off the main thread.
 */
internal class NshRecompilation(private val resolver: ContentResolver) {
  /** False when Taku Assistant did not take the request, as when its gateway is busy: it may be asked again. */
  fun request(project: NshProject): Boolean {
    val input = JSONObject()
      .put("projectId", project.projectId)
      .put("projectRevision", project.projectRevision)
      .put("artifactKey", project.artifactKey)
    return try {
      val answer = resolver.call(AGENT_GATEWAY, "genui/projects/recompile", input.toString(), null)?.getString("result")
      val envelope = JSONObject(answer ?: "{}")
      envelope.optBoolean("ok", false).also { taken ->
        if (!taken) Log.w(TAG, "${project.projectId} was not asked for: ${envelope.optString("code", "GATEWAY_UNAVAILABLE")}")
      }
    } catch (failure: Exception) {
      Log.w(TAG, "${project.projectId} was not asked for", failure)
      false
    }
  }

  private companion object {
    const val TAG = "NshRecompilation"
    val AGENT_GATEWAY: Uri = Uri.parse("content://org.agentos.assistant.agent-gateway")
  }
}
