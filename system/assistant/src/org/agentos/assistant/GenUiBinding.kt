package org.agentos.assistant

import org.json.JSONArray
import org.json.JSONObject

/**
 * What one presentation shows, and what it goes back to. A compiled project is only a candidate until
 * a surface reports its first frame: a script can compile and still end, or never draw. The last
 * version that drew stays in `stable` until then, whole, since its data may not suit another project.
 */
internal object GenUiBinding {
    private const val CONFIRMED = "confirmed"
    private const val STABLE = "stable"

    private const val SETTLED = "settled"
    private const val MAX_SETTLED = 16

    /** What a version is: the project, the build it came from, what it was designed for, and what it is shown with. */
    private val VERSION = arrayOf(
        "projectId", "projectRevision", "artifactKey", "buildId", "reused", "derivedFrom", "params", "fallbackText", "design", "publication",
    )
    private val PROJECT = arrayOf("projectId", "projectRevision", "artifactKey")
    private val REFERENCE = arrayOf(*PROJECT, "buildId")

    /** Whether there is a project at all: a first one that was refused leaves only the text. */
    fun shows(binding: JSONObject) = binding.optString("artifactKey").isNotEmpty()

    /** Bindings stored before candidates were told apart were shown as they are. */
    fun confirmed(binding: JSONObject) = shows(binding) && binding.optBoolean(CONFIRMED, true)

    fun stable(binding: JSONObject): JSONObject? = binding.optJSONObject(STABLE)

    /** Whether [project] is the very build bound here. One that does not say which build it is never is. */
    fun names(binding: JSONObject, project: JSONObject) = shows(binding) && project.optString("buildId").isNotEmpty() && same(REFERENCE, binding, project)

    /** Whether [project] was shown as the publication bound here, where publications are told apart. */
    fun published(binding: JSONObject, project: JSONObject) = binding.optString("publication").ifEmpty { null }?.equals(project.optString("publication")) ?: true

    private fun same(fields: Array<String>, one: JSONObject, other: JSONObject) = fields.all { one.opt(it)?.toString() == other.opt(it)?.toString() }

    /** The project as a surface mounts it. */
    fun reference(binding: JSONObject) = JSONObject().also { out ->
        for (field in REFERENCE) out.put(field, binding.opt(field))
        out.put("design", binding.optString("design"))
        out.put("params", binding.optJSONObject("params") ?: JSONObject())
        out.put("fallbackText", binding.optString("fallbackText"))
    }

    /** [candidate] in place of [previous]. The project that is already shown needs no other first frame. */
    fun next(previous: JSONObject?, candidate: JSONObject): JSONObject {
        val next = version(candidate)
        if (previous == null) return next.put(CONFIRMED, false)
        val same = shows(previous) && same(PROJECT, previous, candidate) && confirmed(previous)
        val stable = if (confirmed(previous) && !same) version(previous) else stable(previous)
        previous.optJSONArray(SETTLED)?.let { next.put(SETTLED, it) }
        return next.put(CONFIRMED, same).apply { if (stable != null && !same) put(STABLE, stable) }
    }

    fun confirm(binding: JSONObject) {
        binding.put(CONFIRMED, true)
        binding.remove(STABLE)
        binding.remove("refused")
    }

    /**
     * [binding] without its candidate, which ended with [failure] before it drew. A Feed card's data comes
     * with the card and not with the version, so there only a version of the same design can take over.
     */
    fun refuse(binding: JSONObject, failure: JSONObject): JSONObject {
        val refused = JSONObject(failure.toString())
        for (field in REFERENCE) refused.put(field, binding.opt(field))
        val restored = JSONObject()
        for (field in arrayOf("presentationRef", "ownerKey", "dataRevision", SETTLED)) if (binding.has(field)) restored.put(field, binding.get(field))
        val stable = stable(binding)?.takeIf { version ->
            !binding.optString("presentationRef").startsWith("feed:") ||
                binding.optString("design").isNotEmpty() && binding.optString("design") == version.optString("design")
        }
        if (stable == null) restored.put("fallbackText", binding.optString("fallbackText"))
        else for (field in VERSION) if (stable.has(field)) restored.put(field, stable.get(field))
        // The version that takes over is shown as the publication that was refused.
        if (stable != null && binding.has("publication")) restored.put("publication", binding.get("publication"))
        return restored.put(CONFIRMED, stable != null).put("refused", refused)
    }

    /** Whether [receiptId] was applied here before: a surface repeats a receipt until it knows it arrived. */
    fun settled(binding: JSONObject, receiptId: String) = binding.optJSONArray(SETTLED)?.let { ids -> (0 until ids.length()).any { ids.getString(it) == receiptId } } == true

    fun remember(binding: JSONObject, receiptId: String) {
        val ids = binding.optJSONArray(SETTLED) ?: JSONArray().also { binding.put(SETTLED, it) }
        ids.put(receiptId)
        while (ids.length() > MAX_SETTLED) ids.remove(0)
    }

    private fun version(from: JSONObject) = JSONObject().also { out ->
        for (field in VERSION) if (from.has(field)) out.put(field, from.get(field))
    }
}
