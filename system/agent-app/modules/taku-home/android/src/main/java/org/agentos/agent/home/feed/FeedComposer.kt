package org.agentos.agent.home.feed

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.agentos.agent.home.assistant.GatewayException
import org.json.JSONObject

/**
 * Gets the bodies of cards that were published with a brief instead of one, one card at a time. The
 * card is on the Feed meanwhile, with its summary and actions, and is itself the record of what is
 * still to do: after a restart, or once the phone is online again, every [waiting] card is asked for.
 */
internal class FeedComposer(
  private val scope: CoroutineScope,
  private val waiting: () -> List<FeedCard>,
  private val compose: (JSONObject) -> JSONObject,
  private val attach: (FeedCard, JSONObject) -> Unit,
  private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
  /** [refusals]: designs that could not be used. [delays]: attempts that failed for another reason. */
  private class Tries(var refusals: Int = 0, var delays: Int = 0, var notBefore: Long = 0L)

  private val signal = Channel<Unit>(Channel.CONFLATED)
  private val tries = object : LinkedHashMap<String, Tries>() {
    override fun removeEldestEntry(eldest: Map.Entry<String, Tries>) = size > MAX_REMEMBERED
  }

  fun start() = scope.launch {
    while (true) {
      val next = synchronized(tries) {
        waiting().map { it to tries.getOrPut(it.id, ::Tries) }.filter { (_, tried) -> tried.refusals < MAX_REFUSALS }.minByOrNull { (_, tried) -> tried.notBefore }
      }
      val pause = next?.let { (_, tried) -> tried.notBefore - clock() }
      when {
        pause == null -> signal.receive()
        pause > 0 -> withTimeoutOrNull(pause) { signal.receive() }
        else -> ask(next.first, next.second)
      }
    }
  }

  /** A card may have come, gone or changed. */
  fun wake() { signal.trySend(Unit) }

  /** The user is looking: what waited for the network or the compiler is asked for now. */
  fun retryNow() {
    synchronized(tries) { for (tried in tries.values) if (tried.refusals == 0) tried.notBefore = 0L }
    wake()
  }

  /** The body [compose] made could not be shown; the next one is asked for unless too many have failed. */
  fun refused(cardId: String) {
    synchronized(tries) { tries.getOrPut(cardId, ::Tries).run { refusals++; notBefore = clock() + WAITS_MS[0] } }
    wake()
  }

  private fun ask(card: FeedCard, tried: Tries) {
    val design = FeedDesign.of(card) ?: return
    try {
      attach(card, compose(design.request(card.id)))
      synchronized(tries) { tried.delays = 0 }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (failure: Exception) {
      val code = (failure as? GatewayException)?.code ?: failure.toString()
      synchronized(tries) {
        if (code == DESIGN_REFUSED) tried.refusals++
        tried.notBefore = clock() + WAITS_MS[tried.delays.coerceAtMost(WAITS_MS.lastIndex)]
        tried.delays++
      }
      Log.w("TakuHome", "${card.id} keeps its summary for now: $code")
    }
  }

  private companion object {
    /** Taku Assistant's word for a design it had corrected and still could not use. */
    const val DESIGN_REFUSED = "DESIGN_REFUSED"
    const val MAX_REFUSALS = 3
    const val MAX_REMEMBERED = 512
    val WAITS_MS = longArrayOf(5_000L, 30_000L, 120_000L, 600_000L, 1_800_000L)
  }
}
