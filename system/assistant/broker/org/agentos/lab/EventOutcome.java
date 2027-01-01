package org.agentos.lab;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * How an event task really ended, from the structured tool receipts of its turn. A turn that merely
 * stopped talking is not a finished task: a call that was refused, or one that failed without the turn
 * getting a result some other way, decides the outcome. Model text is never read.
 */
final class EventOutcome {
    /** Why the task could not finish. The message is fixed text; its code localizes it in the GUI. */
    enum Obstacle {
        EVENT_NEEDS_PERMISSION("needs_user", "This scheduled task is not allowed to do what it needs."),
        EVENT_NEEDS_SIGN_IN("needs_user", "This scheduled task needs you to sign in first."),
        EVENT_NEEDS_CONFIRMATION("needs_user", "This scheduled task needs your confirmation to continue."),
        EVENT_TOOL_FAILED("failed", "This scheduled task could not get a result.");

        final String state, message;
        Obstacle(String state, String message) { this.state = state; this.message = message; }

        static Obstacle fromMessage(String message) {
            for (Obstacle value : values()) if (message != null && message.startsWith(value.message)) return value;
            return null;
        }

        /** What the turn added to the fixed message, or "". */
        String detail(String text) { return text.substring(message.length()).trim(); }
    }

    record Verdict(String state, String message) {}

    /** Calls that only manage the task itself: their success is no result, and their failure loses none. */
    private static final Set<String> HOUSEKEEPING = Set.of("events", "screen_status", "release_apps", "device_info", "list_shortcuts", "apps");
    private static final Set<String> SIGN_IN = Set.of("SIGN_IN_REQUIRED", "LOGIN_REQUIRED", "ACCOUNT_SETUP_REQUIRED", "NOT_CONNECTED", "UNAUTHORIZED");
    private static final Set<String> CONFIRMATION = Set.of("CONFIRMATION_REQUIRED", "CONFIRMATION_UNAVAILABLE", "CONFIRMATION_STALE",
            "STALE_CONFIRMATION", "TOO_LARGE_TO_CONFIRM", "USER_DENIED");
    private static final Set<String> PERMISSION = Set.of("PERMISSION_DENIED", "PERMISSION_REQUIRED", "PERMISSION_CHANGED", "READ_ONLY",
            "NOT_ALLOWED", "ACTION_BLOCKED", "USER_GRANT_REQUIRED");

    /** One finished call. {@code obstacle} is null when it returned a result. */
    private record Receipt(String operation, boolean housekeeping, Obstacle obstacle) {}

    private final List<Receipt> receipts = new ArrayList<>();
    private Obstacle reported;
    private String reportedDetail = "";

    /** The bare tool name of a native call, whatever prefix its runtime adds. */
    static String toolName(JSONObject call) {
        String name = call.optString("tool");
        name = name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('/')) + 1);
        return name.startsWith("taku_phone__") ? name.substring("taku_phone__".length()) : name;
    }

    /** What a retry has to repeat to count as one: the same tool doing the same thing, with any other arguments. */
    private static String operation(JSONObject call) {
        JSONObject args = call.optJSONObject("arguments");
        if (args == null) args = new JSONObject();
        return String.join("\n", call.optString("namespace"), toolName(call), args.optString("action"), args.optString("app"), args.optString("tool"));
    }

    /** {@code refused}: the broker's permission gate stopped this call before it ran. */
    synchronized void answered(JSONObject call, JSONObject result, boolean refused) {
        receipts.add(new Receipt(operation(call), HOUSEKEEPING.contains(toolName(call)),
                refused ? Obstacle.EVENT_NEEDS_PERMISSION : obstacle(result)));
    }

    /** A tool of the runtime itself, known only by name and by whether it finished. */
    synchronized void item(String name, Obstacle obstacle) { receipts.add(new Receipt("item\n" + name, false, obstacle)); }

    /** The turn itself reported, through its tool, what only the user can resolve. */
    synchronized void report(Obstacle obstacle, String detail) { reported = obstacle; reportedDetail = detail; }

    synchronized Verdict verdict(String completedMessage) {
        if (reported != null) return new Verdict(reported.state, (reported.message + " " + reportedDetail).trim());
        Obstacle failure = null;
        for (int i = receipts.size() - 1; i >= 0; i--) {
            Receipt receipt = receipts.get(i);
            if (receipt.obstacle == null || resolved(i, receipt)) continue;
            if (receipt.obstacle != Obstacle.EVENT_TOOL_FAILED) return new Verdict(receipt.obstacle.state, receipt.obstacle.message);
            if (!receipt.housekeeping) failure = receipt.obstacle;
        }
        return failure == null ? new Verdict("completed", completedMessage) : new Verdict(failure.state, failure.message);
    }

    /** A refusal is resolved only by the same operation; a plain failure also by any later result of the turn. */
    private boolean resolved(int index, Receipt receipt) {
        for (Receipt later : receipts.subList(index + 1, receipts.size()))
            if (later.obstacle == null && (later.operation.equals(receipt.operation)
                    || receipt.obstacle == Obstacle.EVENT_TOOL_FAILED && !later.housekeeping)) return true;
        return false;
    }

    private static Obstacle obstacle(JSONObject result) {
        JSONArray items = result == null ? null : result.optJSONArray("contentItems");
        String text = items == null || items.optJSONObject(0) == null ? "" : items.optJSONObject(0).optString("text");
        JSONObject body = null;
        try { body = new JSONObject(text); } catch (Exception plain) { /* Not every receipt is an object. */ }
        boolean done = result != null && result.optBoolean("success") && (body == null || body.optBoolean("ok", true));
        if (done) return null;
        String code = body == null ? text.split("[^A-Z0-9_]", 2)[0]
                : body.optString("code", body.opt("error") instanceof JSONObject error ? error.optString("code") : body.optString("error"));
        if (matches(code, SIGN_IN)) return Obstacle.EVENT_NEEDS_SIGN_IN;
        if (matches(code, CONFIRMATION)) return Obstacle.EVENT_NEEDS_CONFIRMATION;
        if (matches(code, PERMISSION)) return Obstacle.EVENT_NEEDS_PERMISSION;
        return Obstacle.EVENT_TOOL_FAILED;
    }

    /** Codes are the plain condition or a tool's own variant of it (`PHOTOS_CONFIRMATION_REQUIRED`). */
    private static boolean matches(String code, Set<String> conditions) {
        for (String condition : conditions) if (code.equals(condition) || code.endsWith("_" + condition)) return true;
        return false;
    }
}
