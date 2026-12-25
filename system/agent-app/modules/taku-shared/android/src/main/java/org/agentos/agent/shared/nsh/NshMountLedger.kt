package org.agentos.agent.shared.nsh

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import org.json.JSONObject
import java.util.UUID

/**
 * How far each build got on its way to the screen, for every view of this app that mounts one. All of
 * them share one render host, so its end says little about any single card: a build is held responsible
 * only for a mount during which nothing else was being mounted. The first failure that others could have
 * caused makes it a suspect, which is from then on mounted alone; the second one that is its own refuses
 * it. A refused build is not mounted again, in this process or the next; another build or publication
 * starts afresh.
 *
 * Used on the main thread. An attempt is written down before the render host is asked, because that may
 * be the last thing this process does.
 */
internal class NshMountLedger(private val store: SharedPreferences, private val clock: () -> Long = SystemClock::elapsedRealtime) {
  enum class Phase { SENT, ATTACHED, DRAWN, REFUSED }

  enum class Verdict {
    /** Not this build's doing, or not proven: it is mounted again, alone. */
    AGAIN,
    REFUSED,
    /** It has drawn before, so the build is good; the view rests before it tries again. */
    REST,
    /** This mount was already accounted for. */
    KNOWN,
  }

  private class Flight(val key: String, val alone: Boolean) {
    /** Another build was being mounted at some moment of this mount. */
    var shared = false
    /** The render host is restarted for another mount's sake. */
    var excused = false
  }

  /** How often a build ended after it had drawn, and when it may be mounted again. */
  private class Rest(var ends: Int, var until: Long)

  private val session = UUID.randomUUID().toString()
  private val flights = LinkedHashMap<String, Flight>()
  private val rests = HashMap<String, Rest>()

  fun refused(project: NshProject) = phase(entry(project)) == Phase.REFUSED

  /** How long the view of [project] still rests after builds ended under it. */
  fun rest(project: NshProject): Long = rests[project.attemptKey]?.let { it.until - clock() }?.coerceAtLeast(0L) ?: 0L

  /** Whether [project] may be mounted now. A suspect waits for the others, and the others wait for it. */
  fun admits(project: NshProject): Boolean = flights.values.none { it.alone } && (!suspect(entry(project)) || flights.isEmpty())

  fun sent(project: NshProject, mountId: String) {
    val entry = entry(project)
    val flight = Flight(project.attemptKey, alone = suspect(entry))
    if (flights.isNotEmpty()) {
      flight.shared = true
      flights.values.forEach { it.shared = true }
    }
    flights[mountId] = flight
    if (phase(entry) != Phase.DRAWN) write(project.attemptKey, entry.put(PHASE, Phase.SENT.name).put(SESSION, session))
  }

  fun attached(project: NshProject, mountId: String) {
    val entry = entry(project)
    if (mountId in flights && phase(entry) == Phase.SENT) write(project.attemptKey, entry.put(PHASE, Phase.ATTACHED.name))
  }

  fun drawn(project: NshProject, mountId: String) {
    if (flights.remove(mountId) != null) write(project.attemptKey, JSONObject().put(PHASE, Phase.DRAWN.name))
  }

  /** The view let go of the mount: it scrolled away, or shows something else. That is nobody's failure. */
  fun released(project: NshProject, mountId: String) {
    if (flights.remove(mountId) == null) return
    val entry = entry(project)
    if (phase(entry) != Phase.DRAWN) write(project.attemptKey, entry.put(SESSION, ""))
  }

  /** The mount ended without the build saying why: the render host died, or nothing was drawn in time. */
  fun failed(project: NshProject, mountId: String): Verdict {
    val flight = flights.remove(mountId) ?: return Verdict.KNOWN
    val entry = entry(project)
    if (phase(entry) == Phase.DRAWN) return rested(project)
    if (flight.excused) return Verdict.AGAIN
    val strikes = entry.optInt(STRIKES) + if (flight.shared) 0 else 1
    if (strikes >= MAX_STRIKES) return refused(project, mountId)
    write(project.attemptKey, entry.put(STRIKES, strikes).put(SUSPECT, true))
    return Verdict.AGAIN
  }

  /** The build's own script or bundle ended the mount, which needs no second opinion. */
  fun refused(project: NshProject, mountId: String): Verdict {
    flights.remove(mountId)
    if (phase(entry(project)) == Phase.DRAWN) return rested(project)
    write(project.attemptKey, JSONObject().put(PHASE, Phase.REFUSED.name))
    return Verdict.REFUSED
  }

  /** A build that had drawn ended. It is not to blame for good, but must not be mounted in a loop either. */
  fun rested(project: NshProject): Verdict {
    val now = clock()
    val rest = rests[project.attemptKey]?.takeIf { now - it.until < CALM_MS } ?: Rest(0, now)
    rest.until = now + RESTS_MS[rest.ends.coerceAtMost(RESTS_MS.lastIndex)]
    rest.ends++
    rests[project.attemptKey] = rest
    return Verdict.REST
  }

  /** The render host is about to be ended on purpose; what is being mounted there now fails for that reason alone. */
  fun hostRestarting() = flights.values.forEach { it.excused = true }

  private fun phase(entry: JSONObject) = entry.optString(PHASE).ifEmpty { null }?.let(Phase::valueOf)

  /** Also one whose mount was under way when an earlier process of this app ended. */
  private fun suspect(entry: JSONObject) = entry.optBoolean(SUSPECT) ||
    phase(entry) in UNDER_WAY && entry.optString(SESSION).let { it.isNotEmpty() && it != session }

  private fun entry(project: NshProject) = JSONObject(store.getString(project.attemptKey, null) ?: "{}")

  private fun write(key: String, entry: JSONObject) {
    val edit = store.edit().putString(key, entry.put(AT, System.currentTimeMillis()).toString())
    val all = store.all
    if (all.size >= MAX_ENTRIES && key !in all) {
      val oldest = all.entries.sortedBy { JSONObject(it.value as String).optLong(AT) }.take(all.size - MAX_ENTRIES + 1)
      for ((old, _) in oldest) edit.remove(old)
    }
    edit.commit()
  }

  companion object {
    private const val PHASE = "phase"
    private const val STRIKES = "strikes"
    private const val SUSPECT = "suspect"
    private const val SESSION = "session"
    private const val AT = "at"
    private const val MAX_STRIKES = 2
    private const val MAX_ENTRIES = 512
    private val UNDER_WAY = setOf(Phase.SENT, Phase.ATTACHED)
    private val RESTS_MS = longArrayOf(1_000L, 10_000L, 60_000L, 300_000L)
    /** A build that stayed up this long after its rest starts over. */
    private const val CALM_MS = 600_000L

    /** The one of the running app, with that app. */
    private var instance: Pair<Context, NshMountLedger>? = null

    fun get(context: Context): NshMountLedger = synchronized(this) {
      val app = context.applicationContext
      instance?.takeIf { it.first === app }?.second
        ?: NshMountLedger(app.getSharedPreferences("nsh-mounts", Context.MODE_PRIVATE)).also { instance = app to it }
    }

    /** Forgets it as the end of the process would, for tests. */
    internal fun reset() = synchronized(this) { instance = null }
  }
}
