package org.agentos.assistant

import org.json.JSONObject

/**
 * What one presentation shows, and what it goes back to. A compiled project is only a candidate until
 * a surface reports its first frame: a script can compile and still end, or never draw. The last
 * version that drew stays in `stable` until then, whole, since its data may not suit another project.
 */
internal object GenUiBinding {
    private const val CONFIRMED = "confirmed"
    private const val STABLE = "stable"

    /** What a version is: the project, the build it came from, and what it is shown with. */
    private val VERSION = arrayOf("projectId", "projectRevision", "artifactKey", "buildId", "reused", "derivedFrom", "params", "fallbackText")
    private val PROJECT = arrayOf("projectId", "projectRevision", "artifactKey")

    /** Whether there is a project at all: a first one that was refused leaves only the text. */
    fun shows(binding: JSONObject) = binding.optString("artifactKey").isNotEmpty()

    /** Bindings stored before candidates were told apart were shown as they are. */
    fun confirmed(binding: JSONObject) = shows(binding) && binding.optBoolean(CONFIRMED, true)

    fun stable(binding: JSONObject): JSONObject? = binding.optJSONObject(STABLE)

    fun names(binding: JSONObject, project: JSONObject) =
        shows(binding) && PROJECT.all { binding.opt(it)?.toString() == project.opt(it)?.toString() }

    /** The project as a surface mounts it. */
    fun reference(binding: JSONObject) = JSONObject().also { out ->
        for (field in PROJECT) out.put(field, binding.get(field))
        out.put("params", binding.optJSONObject("params") ?: JSONObject())
        out.put("fallbackText", binding.optString("fallbackText"))
    }

    /** [candidate] in place of [previous]. The project that is already shown needs no other first frame. */
    fun next(previous: JSONObject?, candidate: JSONObject): JSONObject {
        val next = version(candidate)
        if (previous == null) return next.put(CONFIRMED, false)
        val same = names(previous, candidate) && confirmed(previous)
        val stable = if (confirmed(previous) && !same) version(previous) else stable(previous)
        return next.put(CONFIRMED, same).apply { if (stable != null && !same) put(STABLE, stable) }
    }

    fun confirm(binding: JSONObject) {
        binding.put(CONFIRMED, true)
        binding.remove(STABLE)
        binding.remove("refused")
    }

    /** [binding] without its candidate, which ended with [failure] before it drew. */
    fun refuse(binding: JSONObject, failure: JSONObject): JSONObject {
        val refused = JSONObject(failure.toString())
        for (field in PROJECT) refused.put(field, binding.opt(field))
        val restored = JSONObject()
        for (field in arrayOf("presentationRef", "ownerKey", "dataRevision")) if (binding.has(field)) restored.put(field, binding.get(field))
        val stable = stable(binding)
        if (stable == null) restored.put("fallbackText", binding.optString("fallbackText"))
        else for (field in VERSION) if (stable.has(field)) restored.put(field, stable.get(field))
        return restored.put(CONFIRMED, stable != null).put("refused", refused)
    }

    private fun version(from: JSONObject) = JSONObject().also { out ->
        for (field in VERSION) if (from.has(field)) out.put(field, from.get(field))
    }
}
