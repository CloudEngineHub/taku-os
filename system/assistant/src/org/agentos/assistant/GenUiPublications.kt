package org.agentos.assistant

import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CountDownLatch

/** A submitted build has compiled and is not shown where it was to be. [details] is that build, whose `publish` says how it stands. */
internal class GenUiUnpublished(val code: String, val details: JSONObject) : IOException(code)

/**
 * Brings compiled builds to the Home Feed and the Panels. That a build compiled and that it is shown are two
 * things: the second is kept with the build as `publish` until it is settled, so that a destination that is
 * away, or the end of this process, only delays it, and nothing is compiled again for it.
 *
 * `pending` → `publishing` → `published`, or `retry_wait` and `publishing` again, or for good `failed` or
 * `superseded`. The build's binding is a candidate meanwhile; `failed` gives the presentation back what it
 * was bound to before. Whoever wants a build shown, a submit, its repetition, a timer or the next start of
 * this process, asks [publishIfCurrent], the only place that sends anything.
 *
 * [builds] and [bindings] are the coordinator's records and are touched under its [lock] only; a
 * [GenUiDestination] is never called under it. [later] runs a task after a delay in milliseconds.
 */
internal class GenUiPublications(
    private val lock: Any,
    private val builds: JSONObject,
    private val bindings: JSONObject,
    private val saveBuilds: () -> Unit,
    private val saveBindings: () -> Unit,
    private val destinations: Map<String, GenUiDestination>,
    private val later: (Long, Runnable) -> Unit,
    private val clock: () -> Long,
) {
    /** The one build that is being sent to a presentation. */
    private class Flight(val buildId: String) {
        val ended = CountDownLatch(1)
    }

    private class Sending(val build: JSONObject, val flight: Flight, val destination: GenUiDestination, val request: JSONObject, var replaces: String)

    private val flights = HashMap<String, Flight>()
    /** The builds whose next attempt has been given to [later]. */
    private val timed = HashSet<String>()

    /** Under [lock]: goes on with what an earlier process left unsettled. */
    fun resume() {
        for (build in unsettled().toList()) {
            val publish = build.getJSONObject(PUBLISH)
            if (publish.getString(STATUS) == PUBLISHING) publish.put(STATUS, RETRY_WAIT).put(CODE, "INTERRUPTED").put(NEXT_RETRY_AT, clock())
            schedule(build)
        }
    }

    /** What [destination] shows at [place]; null when it cannot say. Not called under [lock]. */
    fun shown(destination: String, place: String): GenUiDestination.Shown? = try {
        destinations.getValue(destination).shown(place)
    } catch (failure: Exception) {
        Log.w(TAG, "$destination does not say what it shows at $place", failure)
        null
    }

    /**
     * Under [lock]: [build] is to be shown at [destination] as [request] says, and to be bound as [candidate].
     * [shown] is what the destination shows by now, or null when it cannot say.
     */
    fun intend(build: JSONObject, destination: String, request: JSONObject, candidate: JSONObject, shown: GenUiDestination.Shown?) {
        val work = JSONObject().put(REQUEST, request).put(CANDIDATE, candidate)
        if (shown != null) work.put(REPLACES, shown.version)
        // One that was not even bound yet has nothing to take back.
        unsettled(build.getString("presentationRef")).filter { it.getJSONObject(PUBLISH).getJSONObject(WORK).has(CANDIDATE) }.toList().forEach(::supersede)
        build.put(PUBLISH, JSONObject().put(STATUS, PENDING).put("destination", destination).put(ATTEMPT, 0).put(WORK, work))
        store()
    }

    /** Under [lock]: whether something is still on its way to [ref], so that nobody can say yet what it shows. */
    fun underWay(ref: String): Boolean = unsettled(ref).any()

    /** Sends the build if it is still to be shown, and returns once an attempt has ended. Not called under [lock]. */
    fun publishIfCurrent(buildId: String) {
        while (true) {
            var begun: Sending? = null
            val other = synchronized(lock) {
                val build = builds.optJSONObject(buildId)?.takeIf(::unsettled) ?: return
                flights[build.getString("presentationRef")] ?: run {
                    begun = begin(build) ?: return
                    null
                }
            }
            if (other == null) return attempt(begun!!)
            other.ended.await()
            if (other.buildId == buildId) return
        }
    }

    private fun attempt(sending: Sending) {
        var settle = { delayOrFail(sending.build, "INTERNAL_ERROR") }
        try {
            val arrived = send(sending)
            settle = { land(sending.build, arrived) }
        } catch (refused: GenUiDestination.Refused) {
            settle = { fail(sending.build, refused.code) }
        } catch (failure: Exception) {
            Log.w(TAG, "${sending.flight.buildId} is not shown yet", failure)
            settle = { delayOrFail(sending.build, failure.message?.takeIf(CODE_FORM::matches) ?: "STORAGE_UNAVAILABLE") }
        } finally {
            synchronized(lock) {
                try {
                    settle()
                } finally {
                    flights.remove(sending.build.getString("presentationRef"))
                    sending.flight.ended.countDown()
                }
            }
        }
    }

    private fun send(sending: Sending): GenUiDestination.Landed = try {
        sending.destination.publish(sending.request, sending.replaces)
    } catch (refused: GenUiDestination.Refused) {
        if (refused.code != GenUiDestination.VERSION_CONFLICT) throw refused
        // An earlier build of this presentation can have arrived without a word. It is what this one replaces.
        val shown = sending.destination.shown(sending.request.getString(GenUiDestination.PLACE))
        synchronized(lock) {
            val ref = sending.build.getString("presentationRef")
            if (builds.optJSONObject(shown.buildId)?.takeIf { it.has(PUBLISH) && it.optString("presentationRef") == ref } == null) throw refused
            sending.build.getJSONObject(PUBLISH).getJSONObject(WORK).put(REPLACES, shown.version)
            saveBuilds()
        }
        sending.destination.publish(sending.request, shown.version)
    }

    /** Under [lock], with nothing on its way to the presentation: null when [build] is not sent now. */
    private fun begin(build: JSONObject): Sending? {
        val ref = build.getString("presentationRef")
        val publish = build.getJSONObject(PUBLISH)
        val work = publish.getJSONObject(WORK)
        // Whoever asks before the next attempt is due gets one that does not count.
        if (remaining(publish) == 0L) publish.put(ATTEMPT, publish.getInt(ATTEMPT) + 1).remove(NEXT_RETRY_AT)
        try {
            if (work.has(CANDIDATE)) install(ref, build, work)
            if (!current(ref, build, work)) {
                supersede(build)
                saveBuilds()
                return null
            }
            publish.put(STATUS, PUBLISHING)
            saveBuilds()
        } catch (failure: IOException) {
            Log.w(TAG, "${build.getString("buildId")} is not sent before that is stored", failure)
            delayOrFail(build, "STORAGE_UNAVAILABLE")
            return null
        }
        val flight = Flight(build.getString("buildId")).also { flights[ref] = it }
        return Sending(build, flight, destinations.getValue(publish.getString("destination")), JSONObject(work.getJSONObject(REQUEST).toString()), work.getString(REPLACES))
    }

    /** Binds the candidate. What it is to replace and to give back is stored first, for a process that ends in between. */
    private fun install(ref: String, build: JSONObject, work: JSONObject) {
        val bound = bindings.optJSONObject(ref)
        if (bound == null || !GenUiBinding.names(bound, build)) {
            val others = unsettled(ref).filter { it !== build }.toList()
            // A candidate that was never shown is not what the presentation goes back to.
            val unshown = others.firstOrNull { bound != null && GenUiBinding.names(bound, it) }
            val previous = if (unshown == null) bound else unshown.getJSONObject(PUBLISH).getJSONObject(WORK).optJSONObject(PREVIOUS)
            val newest = bound?.let(GenUiBinding::newest).orEmpty()
            if (!work.has(REPLACES) || bound != null && GenUiBinding.overtaken(bound, work.getString(REPLACES))) work.put(REPLACES, newest)
            work.put(PREVIOUS, previous?.let { JSONObject(it.toString()) } ?: JSONObject.NULL)
            others.forEach(::supersede)
            saveBuilds()
            bindings.put(
                ref,
                GenUiBinding.next(bound, work.getJSONObject(CANDIDATE)).put("presentationRef", ref).put("ownerKey", build.getString("ownerKey"))
                    .put("dataRevision", bound?.optLong("dataRevision", 0L) ?: 0L).put("updatedAt", clock()),
            )
        }
        saveBindings()
        work.remove(CANDIDATE)
    }

    /** Whether the presentation is still bound to this very build, for its owner, and nothing was published there since. */
    private fun current(ref: String, build: JSONObject, work: JSONObject): Boolean {
        val bound = bindings.optJSONObject(ref) ?: return false
        return bound.optString("ownerKey") == build.getString("ownerKey") && GenUiBinding.names(bound, build) &&
            !GenUiBinding.overtaken(bound, bound.optString("publication").ifEmpty { work.optString(REPLACES) })
    }

    private fun land(build: JSONObject, landed: GenUiDestination.Landed) {
        val ref = build.getString("presentationRef")
        val publish = build.getJSONObject(PUBLISH)
        val work = publish.getJSONObject(WORK)
        val publication = landed.receipt.optString("publication")
        val bound = bindings.optJSONObject(ref)
        if (bound == null || !current(ref, build, work) || GenUiBinding.overtaken(bound, publication)) {
            if (bound != null && publication.isNotEmpty()) GenUiBinding.notePublication(bound, publication)
            supersede(build)
            return store()
        }
        try {
            if (publication.isNotEmpty()) GenUiBinding.publish(bound, publication)
            saveBindings()
            for (field in landed.receipt.keys()) build.put(field, landed.receipt.get(field))
            end(build, PUBLISHED).put("destinationReceipt", landed.receipt)
            saveBuilds()
        } catch (failure: IOException) {
            // The destination answers the same build with the same receipt.
            Log.w(TAG, "${build.getString("buildId")} is shown, which was not stored", failure)
            publish.put(WORK, work).remove("destinationReceipt")
            delayOrFail(build, "STORAGE_UNAVAILABLE")
        }
    }

    private fun delayOrFail(build: JSONObject, code: String) {
        val publish = build.getJSONObject(PUBLISH)
        val attempt = publish.getInt(ATTEMPT)
        val wait = RetriedWork.WAITS_MS.getOrNull(attempt - 1) ?: return fail(build, code)
        publish.put(STATUS, RETRY_WAIT).put(CODE, code)
        if (!publish.has(NEXT_RETRY_AT)) publish.put(NEXT_RETRY_AT, clock() + wait)
        store()
        schedule(build)
    }

    /** For good. The presentation is bound to what it was before, unless something else took the build's place by now. */
    private fun fail(build: JSONObject, code: String) {
        val ref = build.getString("presentationRef")
        val work = build.getJSONObject(PUBLISH).getJSONObject(WORK)
        val bound = bindings.optJSONObject(ref)
        if (bound != null && current(ref, build, work)) {
            val previous = work.optJSONObject(PREVIOUS)
            if (previous == null) bindings.remove(ref) else bindings.put(ref, GenUiBinding.restore(previous, bound))
        } else if (!work.has(CANDIDATE)) {
            supersede(build)
            return store()
        }
        end(build, FAILED).put(CODE, code)
        store()
    }

    private fun supersede(build: JSONObject) {
        end(build, SUPERSEDED).put(CODE, "SUPERSEDED")
    }

    private fun end(build: JSONObject, status: String): JSONObject {
        val publish = build.put("updatedAt", clock()).getJSONObject(PUBLISH).put(STATUS, status)
        for (field in arrayOf(WORK, CODE, NEXT_RETRY_AT)) publish.remove(field)
        return publish
    }

    /** What cannot be stored is still so in this process, and the next one finds the build unsettled and asks again. */
    private fun store() {
        try {
            saveBindings()
            saveBuilds()
        } catch (failure: IOException) {
            Log.w(TAG, "how a publication stands was not stored", failure)
        }
    }

    private fun schedule(build: JSONObject) {
        val buildId = build.getString("buildId")
        if (!timed.add(buildId)) return
        later(remaining(build.getJSONObject(PUBLISH)), Runnable {
            synchronized(lock) {
                timed -= buildId
                val waiting = builds.optJSONObject(buildId)?.takeIf(::unsettled) ?: return@Runnable
                if (remaining(waiting.getJSONObject(PUBLISH)) > 0L) {
                    schedule(waiting)
                    return@Runnable
                }
            }
            publishIfCurrent(buildId)
        })
    }

    /** How long until the next attempt is due. A clock that was set back must not hold it for longer than it was to wait. */
    private fun remaining(publish: JSONObject) = (publish.optLong(NEXT_RETRY_AT) - clock()).coerceIn(0L, RetriedWork.WAITS_MS.last())

    private fun unsettled(ref: String) = unsettled().filter { it.optString("presentationRef") == ref }

    private fun unsettled() = builds.keys().asSequence().toList().asSequence().mapNotNull(builds::optJSONObject).filter(::unsettled)

    companion object {
        private const val TAG = "GenUiPublications"
        /** In a build: how it stands with showing it. */
        const val PUBLISH = "publish"
        const val STATUS = "status"
        const val CODE = "code"
        const val PUBLISHED = "published"
        private const val PENDING = "pending"
        private const val PUBLISHING = "publishing"
        private const val RETRY_WAIT = "retry_wait"
        private const val FAILED = "failed"
        private const val SUPERSEDED = "superseded"
        private const val ATTEMPT = "attempt"
        private const val NEXT_RETRY_AT = "nextRetryAt"

        /** What it takes to go on, there until the publication is settled and never given out. */
        private const val WORK = "work"
        /** As it was first to be sent; every attempt sends the same. */
        private const val REQUEST = "request"
        /** The version to bind, until it is bound. */
        private const val CANDIDATE = "candidate"
        private const val PREVIOUS = "previous"
        /** The version the destination showed before; it takes the build in place of no other. */
        private const val REPLACES = "replaces"
        private val CODE_FORM = Regex("[A-Z][A-Z_]{2,80}")

        fun unsettled(build: JSONObject): Boolean = build.optJSONObject(PUBLISH)?.has(WORK) == true

        /** What an unsettled [build] may give its presentation back. */
        fun previous(build: JSONObject): JSONObject? = build.optJSONObject(PUBLISH)?.optJSONObject(WORK)?.optJSONObject(PREVIOUS)

        /** [build] as callers read it. */
        fun view(build: JSONObject): JSONObject = JSONObject(build.toString()).apply { optJSONObject(PUBLISH)?.remove(WORK) }
    }
}
