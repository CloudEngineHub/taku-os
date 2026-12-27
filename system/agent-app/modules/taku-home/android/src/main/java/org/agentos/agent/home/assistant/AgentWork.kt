package org.agentos.agent.home.assistant

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.InputStream
import java.nio.charset.StandardCharsets

/** The newest turn of a conversation. [stopped]: it ended without an answer or a failure to tell. */
internal data class AgentTurn(val threadId: String, val turnId: String, val active: Boolean, val stopped: Boolean = false)

/** A finished Live Talk call that the gateway lists among the turns; the agent did not run it. */
internal fun isCallRecord(turnId: String) = turnId.startsWith("live-call:")

/** A conversation's last answer in the gateway's activity record: when it came, and whether nobody has read it. */
internal data class LastAnswer(val at: Long, val unread: Boolean)

/** The last answer of every conversation in [list] (gateway `listThreads`). Throws when it does not say. */
internal fun lastAnswers(list: JSONObject): Map<String, LastAnswer> {
  val rows = list.optJSONArray("data") ?: throw GatewayException("GATEWAY_UNAVAILABLE", "Missing conversations")
  return (0 until rows.length()).mapNotNull(rows::optJSONObject)
    .associate { it.optString("id") to LastAnswer(it.optLong("lastReplyAt"), it.optBoolean("unread")) }
}

/**
 * The one rule for opening an answer: the gateway has it as unread, and this phone has not opened it yet. [marks] keeps
 * the last answer dealt with per conversation, by its turn, or by its gateway time when it was there before the first
 * record ([read]). Immutable and free of Android; [AssistantSession] keeps it on disk as [toString].
 */
internal data class PoppedAnswers(private val marks: Map<String, String> = emptyMap(), private val begun: Boolean = false,
  private val mainRead: Boolean = false) {
  /** Whether [turn] should open; null while [answers], the last good list if any, cannot tell. */
  fun due(turn: AgentTurn, answers: Map<String, LastAnswer>?): Boolean? {
    if (turn.stopped || dealtWith(turn)) return false
    val last = answers?.get(turn.threadId)
    return if (last == null || !begun) null else last.unread && marks[turn.threadId] != last.at.toString()
  }

  fun dealtWith(turn: AgentTurn) = marks[turn.threadId] == turn.turnId

  /** [turn] was opened, or needs no opening any more. */
  fun popped(turn: AgentTurn) = marked(turn.threadId, turn.turnId)

  /**
   * A good list, which names [main] as TAKU's conversation (null: it cannot say). Without any record the answers in it
   * count as opened. So does TAKU's when a list first names it, for the first one may have lacked its row.
   */
  fun read(answers: Map<String, LastAnswer>, main: String?): PoppedAnswers {
    var next = this
    if (!begun) answers.forEach { (id, last) -> next = next.marked(id, last.at.toString()) }
    if (!mainRead && main != null && main !in next.marks) answers[main]?.let { next = next.marked(main, it.at.toString()) }
    return next.copy(begun = true, mainRead = mainRead || main != null)
  }

  private fun marked(thread: String, mark: String) = copy(marks = (marks - thread + (thread to mark)).entries
    .drop(maxOf(0, marks.size + (if (thread in marks) 0 else 1) - MAX)).associate { it.key to it.value })

  override fun toString() = (listOf("$mainRead") + marks.map { "${it.key} ${it.value}" }).joinToString("\n")

  companion object {
    const val MAX = 200
    fun parse(saved: String?): PoppedAnswers = saved?.lines()?.let { lines ->
      PoppedAnswers(lines.drop(1).associate { it.substringBefore(' ') to it.substringAfter(' ') }, begun = true, lines.first() == "true")
    } ?: PoppedAnswers()
  }
}

/**
 * Closes [input] as soon as this scope is cancelled. A blocked read of an event stream does not notice cancellation, so
 * it would keep one of the gateway's few streams until the next event. Cancel the returned job when done reading.
 */
internal fun CoroutineScope.closeWhenCancelled(input: InputStream): Job =
  launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
    try { awaitCancellation() } finally { runCatching { input.close() } }
  }

/**
 * Reads [threadId]'s events (`subscribeSession`) into [onEvent] while [wanted], reconnecting from [cursor].
 * It subscribes anew when [onEvent] returns true.
 */
internal suspend fun followEvents(gateway: AgentGateway, threadId: String, wanted: () -> Boolean, cursor: () -> Pair<String, Long>?,
  onEvent: suspend (JSONObject) -> Boolean) = withContext(Dispatchers.IO) {
  var backoff = 400L
  while (isActive && wanted()) {
    var subscription = ""
    var input: InputStream? = null
    var closer: Job? = null
    try {
      val params = JSONObject().put("threadId", threadId)
      cursor()?.let { (epoch, seq) -> params.put("brokerEpoch", epoch).put("afterSeq", seq) }
      val lease = gateway.call("subscribeSession", params)
      subscription = lease.optString("subscriptionId")
      input = gateway.openStream(lease.getString("streamUri"))
      closer = closeWhenCancelled(input)
      input.bufferedReader(StandardCharsets.UTF_8).use { reader ->
        while (isActive) {
          val line = runInterruptible { reader.readLine() } ?: break
          if (line.isEmpty()) continue
          backoff = 400L
          if (onEvent(JSONObject(line))) break
        }
      }
    } catch (failure: Exception) {
      if (failure is CancellationException) throw failure
      Log.w("AssistantSession", "session stream: ${(failure as? GatewayException)?.code ?: failure.message}")
    } finally {
      closer?.cancel()
      runCatching { input?.close() }
      if (subscription.isNotEmpty()) runCatching { gateway.call("unsubscribeSession", JSONObject().put("subscriptionId", subscription)) }
    }
    delay(backoff)
    backoff = (backoff * 2).coerceAtMost(5_000L)
  }
}

/** Reports on the main thread each time [threadId]'s newest turn changes or changes state, until cancelled. */
internal suspend fun followTurns(gateway: AgentGateway, threadId: String, onTurn: (AgentTurn?) -> Unit) {
  val state = SessionStreamState(threadId)
  var reported: AgentTurn? = null
  followEvents(gateway, threadId, { true }, state::cursor) { event ->
    val turn = if (state.apply(event)) ThreadProjection.latest(state, emptySet())?.of(threadId) else reported
    if (turn != reported) withContext(Dispatchers.Main.immediate) { onTurn(turn) }
    reported = turn
    state.needsResync
  }
}
