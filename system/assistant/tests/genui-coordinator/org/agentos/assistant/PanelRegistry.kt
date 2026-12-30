package org.agentos.assistant

import android.content.ContentResolver
import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.util.WeakHashMap

/** Stands in for the Panels screen: it keeps the panels of each phone, and takes a build unless a test has it fail. */
internal class PanelRegistry private constructor(private val panels: MutableMap<String, JSONObject>) {
    fun nshPanel(rawPanelId: String): JSONObject? = panels[rawPanelId]?.let { JSONObject(it.toString()) }

    fun upsertNshPanel(rawPanelId: String, rawTitle: String, originThreadId: String, project: JSONObject, replaces: Long): JSONObject {
        failBefore?.let { throw IOException(it) }
        val existing = panels[rawPanelId]
        if (existing?.getJSONObject("nshGenUi")?.getString("buildId") != project.getString("buildId")) {
            val version = existing?.getLong("sourceVersion") ?: 0L
            if (version != replaces) throw IOException("VERSION_CONFLICT")
            panels[rawPanelId] = JSONObject().put("panelId", rawPanelId).put("title", rawTitle).put("sourceVersion", version + 1).put("nshGenUi", JSONObject(project.toString()))
        }
        failAfter?.let { throw IOException(it) }
        return JSONObject().put("panel", nshPanel(rawPanelId))
    }

    fun restoreNshPanel(panelId: String, project: JSONObject) {
        restored += "$panelId ${project.getString("projectId")}@${project.getLong("projectRevision")} ${project.getString("artifactKey")} ${project.getString("buildId")}"
    }

    fun call(method: String, input: JSONObject): JSONObject = throw UnsupportedOperationException()

    companion object {
        @JvmField val restored = ArrayList<String>()
        /** Codes a panel fails with: before it took the build, or after, so that only the answer is lost. */
        @JvmField var failBefore: String? = null
        @JvmField var failAfter: String? = null
        private val stores = WeakHashMap<ContentResolver, MutableMap<String, JSONObject>>()

        /** Of the test's phone, whose providers outlive the coordinator. */
        fun get(context: Context) = PanelRegistry(stores.getOrPut(context.contentResolver) { HashMap() })
        fun nshPanelUuid(rawPanelId: String): String = rawPanelId
    }
}
