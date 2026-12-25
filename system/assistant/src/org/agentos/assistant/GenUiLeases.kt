package org.agentos.assistant

import org.json.JSONObject
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The projects that are being compiled right now, from when their source is read until what became of it
 * is recorded. Their records can say too little in between: a reused project may be old and named by
 * nothing. [take], [release] and [projects] are called under [GenUiCoordinator]'s lock.
 */
internal class GenUiLeases {
    private class Lease(val project: JSONObject, var holders: Int)

    private val held = HashMap<String, Lease>()
    private val gate = ReentrantLock()
    private val pruned = gate.newCondition()
    private var pruning = false

    fun take(project: JSONObject) {
        held.getOrPut(key(project)) {
            Lease(JSONObject().put("projectId", project.optString("projectId")).put("projectRevision", project.optLong("projectRevision")).put("artifactKey", project.optString("artifactKey")), 0)
        }.holders++
    }

    fun release(project: JSONObject) {
        val lease = held[key(project)] ?: return
        if (--lease.holders == 0) held.remove(key(project))
    }

    fun projects(): Collection<JSONObject> = held.values.map { it.project }

    /** Runs [work], which deletes bundles, while no compilation starts. Those under way hold a lease already. */
    fun pruning(work: () -> Unit) {
        gate.withLock { pruning = true }
        try {
            work()
        } finally {
            gate.withLock {
                pruning = false
                pruned.signalAll()
            }
        }
    }

    /** Called with a lease taken, right before the compiler is asked. */
    fun awaitPruned() = gate.withLock { while (pruning) pruned.await() }

    private fun key(project: JSONObject) = "${project.optString("projectId")}@${project.optLong("projectRevision")}"
}
