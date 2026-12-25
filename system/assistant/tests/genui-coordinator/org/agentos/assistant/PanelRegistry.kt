package org.agentos.assistant

import android.content.Context
import org.json.JSONObject

/** Stands in for the Panels screen, which these tests do not publish to. */
internal class PanelRegistry private constructor() {
    fun upsertNshPanel(
        rawPanelId: String, rawTitle: String, originThreadId: String, project: JSONObject,
    ): JSONObject = throw UnsupportedOperationException()

    fun restoreNshPanel(panelId: String, project: JSONObject) {
        restored += "$panelId ${project.getString("projectId")}@${project.getLong("projectRevision")} ${project.getString("artifactKey")} ${project.getString("buildId")}"
    }

    fun call(method: String, input: JSONObject): JSONObject = throw UnsupportedOperationException()

    companion object {
        @JvmField val restored = ArrayList<String>()
        fun get(context: Context) = PanelRegistry()
        fun nshPanelUuid(rawPanelId: String): String = rawPanelId
    }
}
