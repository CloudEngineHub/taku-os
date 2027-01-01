package org.agentos.lab;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONObject;

/**
 * The event task the broker is running, tied to its exact conversation and turn. Every runtime binds it
 * when the turn starts and settles it when the turn ends; in between the tool gate asks it whether the
 * user's grant covers a call, and it collects the receipts {@link EventOutcome} judges. TaskBroker runs
 * one task at a time, so there is at most one.
 */
final class EventTurn {
    private static volatile EventTurn current;

    private final String taskId, threadId, turnId;
    private final EventOutcome outcome = new EventOutcome();
    private final Map<String, JSONObject> calls = new ConcurrentHashMap<>();
    private final java.util.Set<String> refused = ConcurrentHashMap.newKeySet();

    private EventTurn(String taskId, String threadId, String turnId) {
        this.taskId = taskId;
        this.threadId = threadId;
        this.turnId = turnId;
    }

    static boolean isEvent(JSONObject request) { return request.optJSONObject("eventWake") != null; }

    static void bind(JSONObject request, String threadId, String turnId) {
        current = isEvent(request) ? new EventTurn(request.optString("id"), threadId, turnId) : null;
    }

    static void end() { current = null; }

    private static EventTurn of(String threadId, String turnId) {
        EventTurn turn = current;
        return turn != null && turn.threadId.equals(threadId) && turn.turnId.equals(turnId) ? turn : null;
    }

    /** Whether the user's grant covers this exact call now. Read from the committed bus state on every ask. */
    static boolean permits(JSONObject call) {
        EventTurn turn = of(call.optString("threadId"), call.optString("turnId"));
        if (turn == null) return false;
        try {
            return EventExecutionScope.permits(ProactiveEvents.shared().bus.turnScope(turn.taskId, turn.threadId),
                    EventOutcome.toolName(call), call.optJSONObject("arguments"));
        } catch (Exception unavailable) { return false; }
    }

    static void called(Object id, JSONObject call) {
        EventTurn turn = of(call.optString("threadId"), call.optString("turnId"));
        if (turn != null) turn.calls.put(String.valueOf(id), call);
    }

    /** The permission gate is about to refuse this call. */
    static void refused(Object id) {
        EventTurn turn = current;
        if (turn != null && turn.calls.containsKey(String.valueOf(id))) turn.refused.add(String.valueOf(id));
    }

    static void answered(Object id, JSONObject result) {
        EventTurn turn = current;
        JSONObject call = turn == null ? null : turn.calls.remove(String.valueOf(id));
        if (call != null) turn.outcome.answered(call, result, turn.refused.remove(String.valueOf(id)));
    }

    /** A tool the runtime ran itself. [obstacle] is null when it returned a result. */
    static void item(String threadId, String turnId, String name, EventOutcome.Obstacle obstacle) {
        EventTurn turn = of(threadId, turnId);
        if (turn != null) turn.outcome.item(name, obstacle);
    }

    /** The running turn says what only the user can resolve. Any other conversation or turn has nothing to report. */
    static void report(String threadId, EventOutcome.Obstacle obstacle, String detail) {
        EventTurn turn = current;
        if (turn == null || !turn.threadId.equals(threadId)) throw new IllegalStateException("EVENT_WAKE_NOT_RUNNING");
        turn.outcome.report(obstacle, detail);
    }

    /** The terminal state to record for a turn its runtime reports as {@code state}. */
    static EventOutcome.Verdict settle(JSONObject request, String state, String message) {
        EventTurn turn = current;
        // The automatic reminders conversation is hidden and judges its own turns (FeedTurns).
        if (!state.equals("completed") || turn == null || !turn.taskId.equals(request.optString("id")) || request.optBoolean("feedAgent"))
            return new EventOutcome.Verdict(state, message);
        return turn.outcome.verdict(message);
    }
}
