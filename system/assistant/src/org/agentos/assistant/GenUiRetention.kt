package org.agentos.assistant

import org.json.JSONArray
import org.json.JSONObject

/** What something still shows, returns to, builds or may adopt: [projects] by `projectId@revision`, and compiled [bundles] by key. */
internal class GenUiReferences {
    val projects = HashSet<String>()
    val bundles = HashSet<String>()

    /** [record] names a project the way bindings, builds, cards and views do. */
    fun add(record: JSONObject) {
        if (record.optString("projectId").isNotEmpty()) projects += "${record.getString("projectId")}@${record.optLong("projectRevision")}"
        record.optString("artifactKey").takeIf { it.isNotEmpty() }?.let(bundles::add)
    }
}

/**
 * Which of the coordinator's records may go. A project keeps its source while something names that
 * project, a bundle stays while anything names its key, and either is kept [RETENTION_MS] after its last use.
 */
internal object GenUiRetention {
    const val RETENTION_MS = 7 * 86_400_000L
    /** A bundle this young may belong to a build that is not recorded yet, and a build this young to a card still to come. */
    const val BUNDLE_GRACE_MS = 86_400_000L
    /** Projects kept only because another conversation may find and reuse them, newest first. */
    const val MAX_REUSABLE = 64
    private const val REQUESTS = "_requests"
    val UNDER_WAY = setOf("queued", "compiling")

    /**
     * What the Home Feed holds, visible or not: the IDs of its cards and the projects they name, as of
     * [eventCursor]. Every later publication moves that on.
     */
    class HomeCards(val ids: Set<String>, val projects: List<JSONObject>, val eventCursor: String) {
        companion object {
            fun parse(json: JSONObject) = HomeCards(
                json.getJSONArray("cardIds").let { ids -> (0 until ids.length()).mapTo(HashSet()) { ids.getString(it) } },
                json.getJSONArray("projects").objects(),
                json.getString("eventCursor"),
            )
        }
    }

    fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)

    /** A Feed card's binding goes with the card; every other presentation can be opened again. */
    fun dropBindings(bindings: JSONObject, home: HomeCards, now: Long): Boolean = drop(bindings) { ref, binding ->
        ref.startsWith("feed:") && ref.removePrefix("feed:") !in home.ids && old(binding.optLong("updatedAt"), now)
    }

    fun dropProjects(projects: JSONObject, live: GenUiReferences, now: Long): Boolean {
        val reusable = projects.keys().asSequence().mapNotNull { key -> projects.optJSONObject(key)?.let { key to it } }
            .filter { (_, project) -> project.optBoolean("reusable") && project.optBoolean("mountVerified") }
            .sortedByDescending { (_, project) -> usedAt(project) }.take(MAX_REUSABLE).mapTo(HashSet()) { it.first }
        return drop(projects) { key, project -> key !in live.projects && key !in reusable && old(usedAt(project), now) }
    }

    /** Builds and receipts are history: they are only read back shortly after they were made. */
    fun dropHistory(builds: JSONObject, receipts: JSONObject, now: Long): Boolean {
        val dropped = drop(builds) { id, build -> id != REQUESTS && build.optString("state") !in UNDER_WAY && old(build.optLong("updatedAt"), now) }
        builds.optJSONObject(REQUESTS)?.let { requests -> drop(requests) { _, request -> !builds.has(request.optString("buildId")) } }
        return drop(receipts) { _, receipt -> old(receipt.optLong("createdAt"), now) } || dropped
    }

    /** What the bindings show and return to, and what was built within [BUNDLE_GRACE_MS]. */
    fun addStored(live: GenUiReferences, bindings: JSONObject, builds: JSONObject, now: Long) {
        for (binding in bindings.keys().asSequence().mapNotNull(bindings::optJSONObject)) {
            live.add(binding)
            GenUiBinding.stable(binding)?.let(live::add)
        }
        builds.keys().asSequence().filter { it != REQUESTS }.mapNotNull(builds::optJSONObject)
            .filter { it.optLong("updatedAt") >= now - BUNDLE_GRACE_MS }.forEach(live::add)
    }

    /** Projects stored before their use was recorded count from when they were made. */
    private fun usedAt(project: JSONObject) = project.optLong("lastUsedAt", project.optLong("createdAt"))

    private fun old(at: Long, now: Long) = at < now - RETENTION_MS

    private fun drop(records: JSONObject, unused: (String, JSONObject) -> Boolean): Boolean {
        val gone = records.keys().asSequence().filter { key -> records.optJSONObject(key)?.let { unused(key, it) } == true }.toList()
        gone.forEach(records::remove)
        return gone.isNotEmpty()
    }
}
