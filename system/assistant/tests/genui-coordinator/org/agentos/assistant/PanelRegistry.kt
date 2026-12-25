package org.agentos.assistant

import android.content.Context
import org.json.JSONObject

/** Stands in for the Panels screen, which these tests do not publish to. */
internal class PanelRegistry private constructor() {
    fun upsertNshPanel(
        rawPanelId: String, rawTitle: String, originThreadId: String,
        projectId: String, projectRevision: Long, artifactKey: String,
    ): JSONObject = throw UnsupportedOperationException()

    fun restoreNshPanel(panelId: String, projectId: String, projectRevision: Long, artifactKey: String) {
        restored += "$panelId $projectId@$projectRevision $artifactKey"
    }

    fun call(method: String, input: JSONObject): JSONObject = throw UnsupportedOperationException()

    companion object {
        @JvmField val restored = ArrayList<String>()
        fun get(context: Context) = PanelRegistry()
        fun nshPanelUuid(rawPanelId: String): String = rawPanelId
    }
}
