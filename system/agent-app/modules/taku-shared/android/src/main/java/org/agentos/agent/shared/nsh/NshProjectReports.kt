package org.agentos.agent.shared.nsh

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import org.json.JSONObject

/**
 * What a surface tells Taku Assistant, which keeps the source of every project and what each
 * presentation shows, about the [NshProject] it was asked to draw. Call off the main thread.
 */
internal class NshProjectReports(private val resolver: ContentResolver) {
  /**
   * The bundle is outdated; Taku Assistant decides whether there is anything to compile. False when it
   * did not take the request, as when its gateway is busy: it may be asked again.
   */
  fun outdated(project: NshProject): Boolean = ask("genui/projects/recompile", project) != null

  /** The project has drawn, so it is what the next version of its presentation falls back to. */
  fun mounted(project: NshProject) {
    ask("genui/views/settle", project) { put("presentationRef", project.presentationRef).put("outcome", "mounted") }
  }

  /** The project ended before it drew. The version its presentation goes back to, or null when it has none. */
  fun failed(project: NshProject, code: String, message: String?): NshProject? =
    ask("genui/views/settle", project) {
      put("presentationRef", project.presentationRef).put("outcome", "failed").put("code", code).put("message", message.orEmpty().take(MAX_MESSAGE))
    }?.optJSONObject("project")?.let(NshProject::parse)?.takeIf { it.artifactKey != project.artifactKey }

  private fun ask(method: String, project: NshProject, details: JSONObject.() -> Unit = {}): JSONObject? {
    val input = JSONObject()
      .put("projectId", project.projectId)
      .put("projectRevision", project.projectRevision)
      .put("artifactKey", project.artifactKey)
      .apply(details)
    return try {
      val answer = resolver.call(AGENT_GATEWAY, method, input.toString(), null)?.getString("result")
      val envelope = JSONObject(answer ?: "{}")
      if (envelope.optBoolean("ok", false)) return envelope.optJSONObject("result") ?: JSONObject()
      Log.w(TAG, "$method of ${project.projectId} was not taken: ${envelope.optString("code", "GATEWAY_UNAVAILABLE")}")
      null
    } catch (failure: Exception) {
      Log.w(TAG, "$method of ${project.projectId} was not taken", failure)
      null
    }
  }

  private companion object {
    const val TAG = "NshProjectReports"
    const val MAX_MESSAGE = 1_000
    val AGENT_GATEWAY: Uri = Uri.parse("content://org.agentos.assistant.agent-gateway")
  }
}
