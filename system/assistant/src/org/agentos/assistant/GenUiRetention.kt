package org.agentos.assistant

import org.json.JSONArray
import org.json.JSONObject

/**
 * Which of the coordinator's records something still shows, returns to or may reuse. The rest goes
 * once it is [RETENTION_MS] old, and its compiled bundle with it.
 */
internal object GenUiRetention {
    const val RETENTION_MS = 7 * 86_400_000L
    /** A bundle this young may belong to a build that is not recorded yet. */
    const val BUNDLE_GRACE_MS = 86_400_000L
    /** Projects kept only because another conversation may find and reuse them, newest first. */
    const val MAX_REUSABLE = 64
    private const val REQUESTS = "_requests"

    /** What the Home Feed holds, visible or not: the IDs of its cards and the bundles they name. */
    class HomeCards(val ids: Set<String>, val artifactKeys: Set<String>) {
        companion object {
            fun parse(json: JSONObject) = HomeCards(json.getJSONArray("cardIds").strings(), json.getJSONArray("artifactKeys").strings())

            private fun JSONArray.strings() = (0 until length()).mapTo(HashSet()) { getString(it) }
        }
    }

    /** A Feed card's binding goes with the card; every other presentation can be opened again. */
    fun dropBindings(bindings: JSONObject, home: HomeCards, now: Long): Boolean = drop(bindings) { ref, binding ->
        ref.startsWith("feed:") && ref.removePrefix("feed:") !in home.ids && old(binding, "updatedAt", now)
    }

    fun dropProjects(projects: JSONObject, bindings: JSONObject, home: HomeCards, now: Long): Boolean {
        val named = artifactKeys(bindings) + home.artifactKeys
        val reusable = projects.keys().asSequence().mapNotNull { key -> projects.optJSONObject(key)?.let { key to it } }
            .filter { (_, project) -> project.optBoolean("reusable") && project.optBoolean("mountVerified") }
            .sortedByDescending { (_, project) -> project.optLong("createdAt") }.take(MAX_REUSABLE).mapTo(HashSet()) { it.first }
        return drop(projects) { key, project ->
            project.optString("artifactKey") !in named && key !in reusable && old(project, "createdAt", now)
        }
    }

    /** Builds and receipts are history: they are only read back shortly after they were made. */
    fun dropHistory(builds: JSONObject, receipts: JSONObject, now: Long): Boolean {
        val dropped = drop(builds) { id, build -> id != REQUESTS && old(build, "updatedAt", now) }
        builds.optJSONObject(REQUESTS)?.let { requests -> drop(requests) { _, request -> !builds.has(request.optString("buildId")) } }
        return drop(receipts) { _, receipt -> old(receipt, "createdAt", now) } || dropped
    }

    /** The bundles of what is shown and of what it returns to. */
    fun artifactKeys(bindings: JSONObject): Set<String> = bindings.keys().asSequence().mapNotNull(bindings::optJSONObject)
        .flatMap { sequenceOf(it, GenUiBinding.stable(it)) }.mapNotNull { it?.optString("artifactKey") }.filterTo(HashSet()) { it.isNotEmpty() }

    private fun old(record: JSONObject, field: String, now: Long) = record.optLong(field) < now - RETENTION_MS

    private fun drop(records: JSONObject, unused: (String, JSONObject) -> Boolean): Boolean {
        val gone = records.keys().asSequence().filter { key -> records.optJSONObject(key)?.let { unused(key, it) } == true }.toList()
        gone.forEach(records::remove)
        return gone.isNotEmpty()
    }
}
