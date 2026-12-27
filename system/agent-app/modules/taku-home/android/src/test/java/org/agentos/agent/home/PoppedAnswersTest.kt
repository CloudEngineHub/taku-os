package org.agentos.agent.home

import org.agentos.agent.home.assistant.*
import org.junit.Assert.*
import org.junit.Test

class PoppedAnswersTest {
  private enum class Event { FinishA, FinishB, ReadA, ReadB, SwitchMain, ListFails, RowMissing, Restart }

  /** The gateway, and a Home that looks after every event, as `AssistantSession.watchAgent` does. */
  private class World(clean: Boolean) {
    var popped = PoppedAnswers()
    var clock = 0L
    val turn = hashMapOf("A" to 0, "B" to 0)
    val answeredAt = HashMap<String, Long>()
    val readAt = HashMap<String, Long>()
    var main = "A"
    var listFails = false
    var rowMissing = false
    /** Answers that need no opening: read ones, and those from before the first record. */
    val settled = HashSet<String>()
    val opened = ArrayList<String>()
    private var begun = false
    private var mainNamed = false
    private var listedFirst = emptySet<String>()

    init {
      finish("A"); finish("B")
      if (!clean) look()
    }

    fun id(thread: String) = thread + turn[thread]
    fun finish(thread: String) { turn[thread] = turn.getValue(thread) + 1; answeredAt[thread] = ++clock }

    fun happen(event: Event) {
      when (event) {
        Event.FinishA -> finish("A")
        Event.FinishB -> finish("B")
        Event.ReadA -> { readAt["A"] = ++clock; settled += id("A") }
        Event.ReadB -> { readAt["B"] = ++clock; settled += id("B") }
        Event.SwitchMain -> main = if (main == "A") "B" else "A"
        Event.ListFails -> listFails = !listFails
        Event.RowMissing -> rowMissing = !rowMissing
        Event.Restart -> popped = if (begun) PoppedAnswers.parse(popped.toString()) else PoppedAnswers()
      }
      look()
    }

    fun look() {
      val answers = if (listFails) null else listOf("A", "B").filterNot { rowMissing && it == main }
        .associateWith { LastAnswer(answeredAt.getValue(it), answeredAt.getValue(it) > (readAt[it] ?: 0)) }
      if (answers != null) {
        if (!begun) { listedFirst = answers.keys; settled += answers.keys.map(::id) }
        if (!mainNamed && !rowMissing) { if (main !in listedFirst) settled += id(main); mainNamed = true }
        begun = true
        popped = popped.read(answers, main.takeUnless { rowMissing })
      }
      // Its stream works without the list.
      val latest = AgentTurn(main, id(main), active = false)
      when (popped.due(latest, answers)) {
        true -> {
          assertTrue("$latest was read, or is history", latest.turnId !in settled)
          opened += latest.turnId
          popped = popped.popped(latest)
        }
        false -> popped = popped.popped(latest)
        null -> assertTrue("a listed answer can always be told", answers?.get(main) == null)
      }
    }
  }

  @Test fun everyUnreadAnswerOpensOnceInEveryOrderOfSixEvents() {
    val events = Event.entries
    var orders = 0
    for (clean in listOf(false, true)) for (n in 0 until Math.pow(events.size.toDouble(), 6.0).toInt()) {
      val order = generateSequence(n) { it / events.size }.take(6).map { events[it % events.size] }.toList()
      val world = World(clean)
      try {
        order.forEach(world::happen)
        world.listFails = false; world.rowMissing = false
        repeat(2) { world.happen(Event.SwitchMain) }
        assertEquals("only once", world.opened.distinct(), world.opened)
        for (thread in listOf("A", "B")) assertTrue("${world.id(thread)} never opened", world.id(thread) in world.opened + world.settled)
      } catch (failure: AssertionError) { throw AssertionError("clean=$clean $order: ${failure.message}", failure) }
      orders++
    }
    println("PoppedAnswers: $orders orders")
  }

  @Test fun aTurnThatWasStoppedNeverOpens() {
    val popped = PoppedAnswers().read(emptyMap(), "")
    assertEquals(false, popped.due(AgentTurn("A", "1", active = false, stopped = true), mapOf("A" to LastAnswer(1, true))))
  }

  @Test fun theOldestConversationsAreForgottenFirst() {
    var popped = PoppedAnswers()
    for (i in 0..PoppedAnswers.MAX) popped = popped.popped(AgentTurn("t$i", "x", active = false))
    popped = PoppedAnswers.parse(popped.toString())
    assertFalse(popped.dealtWith(AgentTurn("t0", "x", active = false)))
    for (i in 1..PoppedAnswers.MAX) assertTrue(popped.dealtWith(AgentTurn("t$i", "x", active = false)))
  }

}
