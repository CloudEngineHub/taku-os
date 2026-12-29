package org.agentos.lab

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException

/** Chat and personal decisions share one transport startup per profile. Registry edits,
 * reservation and publication are serialized. No transport I/O runs under either lock. */
internal class AcpConnections(
    private val registry: RuntimeRegistry,
    private val create: (RuntimeProfile) -> AcpAgentRuntime,
    private val verify: (AcpAgentRuntime) -> Unit,
) {
    private class Start(val profile: RuntimeProfile, var revision: Long?) {
        val result = CompletableFuture<AcpAgentRuntime>()
        fun await(): AcpAgentRuntime = try {
            result.get()
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        }
    }

    private val starting = mutableMapOf<String, Start>()
    private val ready = ConcurrentHashMap<String, AcpAgentRuntime>()
    operator fun get(id: String) = ready[id]
    fun anyReady() = ready.values.any { it.isReady }

    fun remove(id: String) {
        val old = synchronized(registry) {
            starting.remove(id)?.result?.completeExceptionally(InvitationDecision.RuntimeChanged())
            ready.remove(id)
        }
        old?.close()
    }

    fun acquire(profile: RuntimeProfile): AcpAgentRuntime {
        val start = synchronized(registry) {
            ready[profile.id]?.takeIf { it.isReady }?.let { return it }
            reserve(profile, null)
        }
        return start.await()
    }

    // Only the background invitation worker may wait. Provider and UI probes return immediately.
    fun decisionState(profile: RuntimeProfile, revision: Long, probe: Boolean, wait: Boolean = false): String {
        val id = profile.id
        val start = synchronized(registry) {
            if (!current(profile, revision)) return "runtime_changed"
            val runtime = ready[id]?.takeIf { it.isReady }
            if (runtime != null && (!runtime.isolatedDecisions || runtime.decisionSessionVerified))
                return state(runtime)
            if (!probe) return when {
                id in starting -> "pending"
                runtime == null -> "model_unavailable"
                else -> "isolation_unavailable"
            }
            reserve(profile, revision)
        }
        return if (wait) state(start.await()) else "pending"
    }

    private fun state(runtime: AcpAgentRuntime) = when {
        !runtime.isReady -> "model_unavailable"
        !runtime.isolatedDecisions || !runtime.decisionSessionVerified -> "isolation_unavailable"
        else -> "ready"
    }

    private fun current(profile: RuntimeProfile, revision: Long?) =
        registry.profile(profile.id) == profile && (revision == null ||
            (registry.activeRuntimeId() == profile.id && registry.decisionRevision() == revision))

    // Called with the registry lock. A probe can join a chat's handshake before publication.
    private fun reserve(profile: RuntimeProfile, revision: Long?): Start {
        val id = profile.id
        starting[id]?.let {
            if (it.profile != profile || revision != null && it.revision != null && it.revision != revision)
                throw InvitationDecision.RuntimeChanged()
            if (revision != null) it.revision = revision
            return it
        }
        val start = Start(profile, revision)
        starting[id] = start
        val existing = ready[id]?.takeIf { it.isReady }
        kotlin.concurrent.thread(isDaemon = true, name = "acp-start-$id") { initialize(start, existing) }
        return start
    }

    private fun initialize(start: Start, existing: AcpAgentRuntime?) {
        val id = start.profile.id
        fun requireCurrent() {
            if (starting[id] !== start || !current(start.profile, start.revision))
                throw InvitationDecision.RuntimeChanged()
        }
        var created: AcpAgentRuntime? = null
        try {
            // Snapshot credentials with the profile. A queued worker must never
            // send a replacement profile's token to the old endpoint.
            val runtime = existing ?: synchronized(registry) {
                requireCurrent()
                create(start.profile)
            }.also {
                created = it
                it.initialize()
            }
            // A decision probe can join a chat startup right up to publication.
            // Check for that request atomically, then run the empty session outside.
            fun publish(checked: Boolean): Boolean {
                val old = synchronized(registry) {
                    requireCurrent()
                    if (!checked && start.revision != null && runtime.isolatedDecisions &&
                        !runtime.decisionSessionVerified) return false
                    starting.remove(id)
                    ready.put(id, runtime)
                }
                created = null
                start.result.complete(runtime)
                if (old !== runtime) old?.close()
                return true
            }
            if (!publish(checked = false)) {
                try {
                    verify(runtime)
                } catch (_: InvitationDecision.IsolationUnavailable) {
                    // The adapter rejected the empty session. It remains usable for chat.
                }
                publish(checked = true)
            }
        } catch (failure: Exception) {
            synchronized(registry) { starting.remove(id, start) }
            start.result.completeExceptionally(failure)
            created?.close()
        }
    }
}
