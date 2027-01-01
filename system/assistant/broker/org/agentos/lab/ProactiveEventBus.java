package org.agentos.lab;

import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Durable proactive event bus: bindings (source x matchKey subscriptions owned by one conversation), an
 * event log with idempotent deduplication, three delivery cadences, one-shot waits and cron bindings.
 *
 * <p>The bus is mechanical by design. It verifies the producer, deduplicates, runs timers and routes by
 * exact binding; it never reads what a payload says. What an event means is decided by the woken agent.
 * Every mutation is committed to {@link Persistence} before it becomes visible, so a broker restart resumes
 * pending timers, buffers, waits and half-created wake jobs. Methods are synchronized: tool calls, native
 * control requests and the TaskBroker loop share one instance.
 */
final class ProactiveEventBus {
    interface Persistence {
        /** The last committed state, or null when none exists yet. */
        JSONObject load() throws Exception;
        void save(JSONObject state) throws Exception;
    }

    /** Who is asking. Agents act only inside their own conversation; the user surface sees every conversation. */
    record Caller(boolean isUser, String threadId) {
        static Caller user() { return new Caller(true, null); }
        static Caller agent(String threadId) { requireThread(threadId); return new Caller(false, threadId); }
    }

    static final int VERSION = 1;
    static final String ANY_KEY = "*";
    static final String SOURCE_CRON = "cron", SOURCE_TIMER = "timer", SOURCE_THREAD = "thread";
    static final Set<String> RESERVED_SOURCES = Set.of(SOURCE_CRON, SOURCE_TIMER, SOURCE_THREAD);
    static final Set<String> CADENCES = Set.of("immediate", "batch", "silent_buffer");
    static final Set<String> PERMISSION_MODES = Set.of("readOnly", "ask");
    static final long MAX_DEBOUNCE_MS = 10_000, IMMEDIATE_CEILING_MS = 30_000;
    static final long MIN_BATCH_MS = 10_000, MAX_BATCH_MS = 6 * 3_600_000L;
    static final long MIN_QUIET_MS = 5_000, MAX_QUIET_MS = 3_600_000L;
    static final long MIN_WAIT_MS = 60_000, MAX_WAIT_MS = 24 * 3_600_000L;
    static final long PROPOSAL_TTL_MS = 24 * 3_600_000L, CRON_CATCH_UP_MS = 30 * 60_000L;
    static final long MIN_SNOOZE_MS = 60_000, MAX_SNOOZE_MS = 24 * 3_600_000L;
    /** Wake states of a proposal that still waits for the user (asking now, or snoozed until later). */
    static final Set<String> OPEN_PROPOSAL = Set.of("proposed", "snoozed");
    /** Wake states whose job has not finished. */
    private static final Set<String> LIVE_WAKE = Set.of("materializing", "queued", "proposed", "snoozed", "confirmed");
    /** How long the chat keeps showing a task that stopped because it needs the user. */
    static final long BLOCKED_TTL_MS = 24 * 3_600_000L;
    static final long RETAIN_MS = 7 * 24 * 3_600_000L, PRUNE_EVERY_MS = 60_000;
    static final int MAX_EVENTS_PER_WAKE = 50, MAX_BUFFERED_PER_THREAD = 200;
    static final int MAX_BINDINGS_PER_THREAD = 32, MAX_BINDINGS = 256, MAX_EVENTS = 1000, MAX_DEDUPE = 4096;
    static final int MAX_PAYLOAD_BYTES = 8192, MAX_PAYLOAD_DEPTH = 8;
    static final int SOURCE_EVENTS_PER_MINUTE = 120, THREAD_EMITS_PER_HOUR = 30, AGENT_WAIT_WAKES_PER_DAY = 24;
    /** Above this size settled history is compacted away and new events are refused (backpressure), so the
     *  store never reaches the hard file limit and removals, clears and timers can always commit. */
    static final int SOFT_STORE_CHARS = 3_000_000;

    private final Persistence persistence;
    private final LongSupplier clock;
    private final ZoneId defaultZone;
    private JSONObject state;
    private long lastPrune;
    /** Producer rate windows are kept in memory only: a restart never needs to replay them. */
    private final Map<String, List<Long>> sourceWindows = new HashMap<>();

    /** The serialized-state size above which settled history is shed and new events are refused. */
    private final int storeChars;

    ProactiveEventBus(Persistence persistence, LongSupplier clock, ZoneId defaultZone) throws Exception {
        this(persistence, clock, defaultZone, SOFT_STORE_CHARS);
    }

    /** [storeChars] other than SOFT_STORE_CHARS is for tests that fill the store. */
    ProactiveEventBus(Persistence persistence, LongSupplier clock, ZoneId defaultZone, int storeChars) throws Exception {
        this.storeChars = storeChars;
        this.persistence = persistence;
        this.clock = clock;
        this.defaultZone = defaultZone;
        JSONObject loaded = persistence.load();
        state = loaded == null ? empty() : validate(loaded);
    }

    private static JSONObject empty() throws Exception {
        return new JSONObject().put("version", VERSION).put("nextSeq", 1).put("bindings", new JSONObject())
                .put("events", new JSONArray()).put("deliveries", new JSONArray()).put("dedupe", new JSONObject())
                .put("wakes", new JSONArray()).put("emits", new JSONObject()).put("agentWakes", new JSONObject());
    }

    private static JSONObject validate(JSONObject loaded) throws Exception {
        if (loaded.optInt("version") != VERSION) throw new IllegalStateException("EVENT_STORE_UNSUPPORTED_VERSION");
        for (String key : new String[]{"bindings", "dedupe", "emits", "agentWakes"}) loaded.getJSONObject(key);
        for (String key : new String[]{"events", "deliveries", "wakes"}) loaded.getJSONArray(key);
        loaded.getLong("nextSeq");
        return loaded;
    }

    // ---------------------------------------------------------------- validation helpers

    static void requireThread(String threadId) {
        if (threadId == null || !threadId.matches("[a-f0-9-]{36}")) throw new IllegalArgumentException("EVENT_THREAD_INVALID");
    }

    static String source(String value) {
        if (value == null || !value.matches("[a-z][a-z0-9_.-]{1,63}")) throw new IllegalArgumentException("EVENT_SOURCE_INVALID");
        return value;
    }

    static String matchKey(String value, boolean allowAny) {
        if (allowAny && ANY_KEY.equals(value)) return value;
        if (value == null || !value.matches("[A-Za-z0-9_.:@/+=-]{1,120}")) throw new IllegalArgumentException("EVENT_MATCH_KEY_INVALID");
        return value;
    }

    static String dedupeKey(String value) {
        if (value == null || value.isEmpty()) return "";
        if (value.length() > 200 || !value.matches("[\\x21-\\x7e]+")) throw new IllegalArgumentException("EVENT_DEDUPE_KEY_INVALID");
        return value;
    }

    /** One display line: control characters removed, bounded. Labels never carry event content. */
    static String line(String value, int max) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder();
        value.codePoints().forEach(c -> { if (!Character.isISOControl(c)) out.appendCodePoint(c); });
        String text = out.toString().trim();
        if (text.length() > max) throw new IllegalArgumentException("EVENT_TEXT_TOO_LONG");
        return text;
    }

    static Object payload(Object value) throws Exception {
        Object copy = value == null ? new JSONObject() : value;
        if (copy instanceof JSONObject object) copy = new JSONObject(object.toString());
        else if (copy instanceof JSONArray array) copy = new JSONArray(array.toString());
        else if (!(copy instanceof String || copy instanceof Number || copy instanceof Boolean || copy == JSONObject.NULL))
            throw new IllegalArgumentException("EVENT_PAYLOAD_INVALID");
        depth(copy, 0);
        if (ProactiveEventContext.canonical(copy).getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES)
            throw new IllegalArgumentException("EVENT_PAYLOAD_TOO_LARGE");
        return copy;
    }

    private static void depth(Object value, int level) throws Exception {
        if (level > MAX_PAYLOAD_DEPTH) throw new IllegalArgumentException("EVENT_PAYLOAD_TOO_DEEP");
        if (value instanceof JSONObject object) for (Iterator<String> it = object.keys(); it.hasNext(); ) depth(object.get(it.next()), level + 1);
        if (value instanceof JSONArray array) for (int i = 0; i < array.length(); i++) depth(array.get(i), level + 1);
    }

    private static long ranged(JSONObject spec, String key, long fallback, long min, long max) throws Exception {
        if (!spec.has(key) || spec.isNull(key)) return fallback;
        Object raw = spec.get(key);
        if (!(raw instanceof Number n) || n.doubleValue() != n.longValue()) throw new IllegalArgumentException("EVENT_FIELD_INVALID");
        long value = n.longValue();
        if (value != 0 && (value < min || value > max)) throw new IllegalArgumentException("EVENT_FIELD_OUT_OF_RANGE");
        return value;
    }

    private JSONObject doNotDisturb(Object raw) throws Exception {
        if (raw == null || raw == JSONObject.NULL) return null;
        if (!(raw instanceof JSONObject spec)) throw new IllegalArgumentException("EVENT_DND_INVALID");
        String start = spec.optString("start"), end = spec.optString("end"), zone = spec.optString("timeZone", defaultZone.getId());
        try { LocalTime.parse(start); LocalTime.parse(end); ZoneId.of(zone); }
        catch (Exception invalid) { throw new IllegalArgumentException("EVENT_DND_INVALID"); }
        if (start.length() != 5 || end.length() != 5 || start.equals(end)) throw new IllegalArgumentException("EVENT_DND_INVALID");
        return new JSONObject().put("start", start).put("end", end).put("timeZone", zone);
    }

    // ---------------------------------------------------------------- commit discipline

    private interface Change<T> { T apply(JSONObject next) throws Exception; }

    /** Mutate a copy, persist it, then publish it; a failed save leaves the previous state in force. */
    private <T> T change(Change<T> operation) throws Exception {
        JSONObject next = new JSONObject(state.toString());
        T result = operation.apply(next);
        if (next.toString().length() > storeChars) compact(next);
        persistence.save(next);
        state = next;
        return result;
    }

    private long seq(JSONObject next) throws Exception {
        long value = next.getLong("nextSeq");
        next.put("nextSeq", value + 1);
        return value;
    }

    /** A LIVE invitation is a user-granted local choice, not an agent job. No image or room text enters this store. */
    static final long LIVE_TTL_MS = 60_000, LIVE_COOLDOWN_MS = 60_000;

    private static JSONObject liveBinding(JSONObject data) throws Exception {
        JSONObject bindings = data.getJSONObject("bindings");
        for (Iterator<String> ids = bindings.keys(); ids.hasNext(); ) {
            JSONObject binding = bindings.getJSONObject(ids.next());
            if (ProactiveEventSources.LIVE_TRYON.equals(binding.optString("source"))) return binding;
        }
        return null;
    }

    private boolean liveAllowed(JSONObject binding, long now) throws Exception {
        return binding != null && binding.optBoolean("enabled") && "user".equals(binding.optString("createdBy"))
                && "proposal".equals(binding.optString("authorization")) && "readOnly".equals(binding.optString("permissionMode"))
                && "immediate".equals(binding.optString("cadence")) && ANY_KEY.equals(binding.optString("matchKey"))
                && outsideDoNotDisturb(binding.optJSONObject("doNotDisturb"), now) == now;
    }

    synchronized JSONObject liveInvitationStatus() throws Exception {
        long now = clock.getAsLong();
        JSONObject binding = liveBinding(state);
        boolean allowed = liveAllowed(binding, now);
        long last = state.optLong("liveInvitationAt", -1);
        boolean cooling = last >= 0 && (now < last || now - last < LIVE_COOLDOWN_MS);
        return new JSONObject().put("allowed", allowed).put("eligible", allowed && !cooling)
                .put("bindingId", binding == null ? "" : binding.getString("id"))
                .put("revision", binding == null ? 0 : binding.getLong("revision"))
                .put("cooldownMs", LIVE_COOLDOWN_MS).put("ttlMs", LIVE_TTL_MS)
                .put("code", allowed ? "ready" : binding != null && binding.optBoolean("enabled") ? "quiet_hours" : "not_authorized");
    }

    synchronized JSONObject publishLiveInvitation(String producer, JSONObject fields) throws Exception {
        if (!ProactiveEventSources.SHOPPING_APP.equals(producer)) throw new SecurityException("EVENT_PRODUCER_NOT_AUTHORIZED");
        String id = fields.optString("eventId");
        Object revision = fields.opt("pageRevision");
        if (!id.matches("shopping-[a-f0-9-]{36}") || !(revision instanceof Number)
                || ((Number) revision).doubleValue() != ((Number) revision).intValue() || ((Number) revision).intValue() < 0)
            throw new IllegalArgumentException("EVENT_FIELD_INVALID");
        if (state.getJSONObject("dedupe").has(ProactiveEventSources.LIVE_TRYON + "\n*\n" + id))
            throw new IllegalStateException("EVENT_LIVE_INVITATION_DUPLICATE");
        if (!liveInvitationStatus().getBoolean("eligible")) throw new IllegalStateException("EVENT_LIVE_INVITATION_BLOCKED");
        return change(next -> {
            long now = clock.getAsLong();
            JSONObject binding = liveBinding(next);
            String eventId = "evt_" + seq(next);
            JSONObject invitation = new JSONObject().put("eventId", id).put("pageRevision", revision)
                    .put("bindingId", binding.getString("id")).put("revision", binding.getLong("revision"))
                    .put("token", UUID.randomUUID().toString()).put("expiresAt", now + LIVE_TTL_MS);
            next.put("liveInvitation", invitation).put("liveInvitationAt", now);
            next.getJSONObject("dedupe").put(ProactiveEventSources.LIVE_TRYON + "\n*\n" + id,
                    new JSONObject().put("eventId", eventId).put("at", now));
            next.getJSONArray("events").put(new JSONObject().put("id", eventId).put("source", ProactiveEventSources.LIVE_TRYON)
                    .put("matchKey", "*").put("dedupeKey", id).put("receivedAt", now)
                    .put("producer", new JSONObject().put("kind", Producer.FIRST_PARTY).put("id", producer).put("threadId", ""))
                    .put("payload", new JSONObject().put("eventId", id).put("pageRevision", revision)));
            // A settled delivery is visible to Agent diagnostics; flushDue never turns it into model work.
            next.getJSONArray("deliveries").put(new JSONObject().put("id", seq(next)).put("eventId", eventId)
                    .put("bindingId", binding.getString("id")).put("threadId", binding.getString("threadId"))
                    .put("state", "surfaced").put("createdAt", now).put("settledAt", now).put("taskId", "").put("token", ""));
            return new JSONObject(invitation.toString());
        });
    }

    synchronized JSONObject answerLiveInvitation(JSONObject fields) throws Exception {
        String action = fields.optString("actionId");
        if (!Set.of("accept", "cancel").contains(action)) throw new IllegalArgumentException("EVENT_FIELD_INVALID");
        JSONObject current = state.optJSONObject("liveInvitation"), binding = liveBinding(state);
        long now = clock.getAsLong();
        if (current == null || !current.getString("token").equals(fields.optString("token"))
                || current.getLong("expiresAt") <= now || !liveAllowed(binding, now)
                || !binding.getString("id").equals(current.getString("bindingId"))
                || binding.getLong("revision") != current.getLong("revision"))
            throw new IllegalStateException("EVENT_LIVE_INVITATION_EXPIRED");
        return change(next -> {
            next.remove("liveInvitation");
            return new JSONObject().put("promptType", "choice").put("actionId", action)
                    .put("records", new JSONArray().put(new JSONObject().put("id", current.getString("eventId"))
                            .put("pageRevision", current.getInt("pageRevision"))));
        });
    }

    // ---------------------------------------------------------------- bindings

    private static JSONObject owned(JSONObject next, Caller caller, String id) throws Exception {
        JSONObject binding = next.getJSONObject("bindings").optJSONObject(id == null ? "" : id);
        // Another conversation's binding is reported exactly like a missing one.
        if (binding == null || !caller.isUser() && !binding.getString("threadId").equals(caller.threadId()))
            throw new IllegalArgumentException("EVENT_BINDING_NOT_FOUND");
        return binding;
    }

    private static int bindingsOf(JSONObject next, String threadId) {
        int count = 0;
        for (Iterator<String> it = next.optJSONObject("bindings").keys(); it.hasNext(); )
            if (next.optJSONObject("bindings").optJSONObject(it.next()).optString("threadId").equals(threadId)) count++;
        return count;
    }

    /**
     * Create or update a binding. Every new binding asks first unless the user surface states
     * `preauthorized`; an agent's persistent bindings always ask, and an agent may modify only bindings it
     * created. A user edit that states `authorization` for an existing binding names the revision it saw.
     *
     * <p>A grant covers the binding as the user saw it. Any change to what it does or when, and switching
     * it off, withdraws the grant and the jobs made under it ({@link #endVersion}); only a user edit that
     * states its `authorization` again grants the changed binding. Quiet hours only delay a wake and
     * change neither.
     */
    synchronized JSONObject setBinding(Caller caller, JSONObject spec) throws Exception {
        return change(next -> {
            long now = clock.getAsLong();
            String id = spec.optString("id");
            JSONObject before = id.isEmpty() ? null : owned(next, caller, id);
            if (before != null && !caller.isUser() && !"agent".equals(before.optString("createdBy")))
                throw new SecurityException("EVENT_BINDING_USER_OWNED");
            if (before != null && spec.has("expectedRevision") && spec.getLong("expectedRevision") != before.getLong("revision"))
                throw new IllegalStateException("EVENT_BINDING_STALE_REVISION");
            if (before != null && before.optBoolean("once")) throw new IllegalArgumentException("EVENT_WAIT_IMMUTABLE");
            String threadId = caller.isUser() ? (before != null ? before.getString("threadId") : spec.optString("threadId")) : caller.threadId();
            requireThread(threadId);
            JSONObject cronSpec = spec.optJSONObject("cron");
            boolean cronBinding = cronSpec != null || before != null && before.has("cron");
            String source = cronBinding ? SOURCE_CRON : source(spec.optString("source", before == null ? null : before.getString("source")));
            if (!cronBinding && (SOURCE_CRON.equals(source) || SOURCE_TIMER.equals(source)))
                throw new IllegalArgumentException("EVENT_SOURCE_RESERVED");
            if (before != null && !before.getString("source").equals(source)) throw new IllegalArgumentException("EVENT_BINDING_SOURCE_IMMUTABLE");
            if (!caller.isUser() && ProactiveEventSources.userGrantOnly(source)) throw new SecurityException("EVENT_SOURCE_USER_GRANT_REQUIRED");
            String cadence = spec.optString("cadence", before == null ? "immediate" : before.getString("cadence"));
            if (!CADENCES.contains(cadence)) throw new IllegalArgumentException("EVENT_CADENCE_INVALID");
            if (before == null) {
                if (next.getJSONObject("bindings").length() >= MAX_BINDINGS || bindingsOf(next, threadId) >= MAX_BINDINGS_PER_THREAD)
                    throw new IllegalStateException("EVENT_BINDING_CAPACITY");
                id = "bnd_" + seq(next);
            }
            String key = cronBinding ? id : matchKey(spec.optString("matchKey", before == null ? null : before.getString("matchKey")), true);
            boolean stated = caller.isUser() && spec.has("authorization");
            if (stated && before != null && !spec.has("expectedRevision")) throw new IllegalArgumentException("EVENT_REVISION_REQUIRED");
            String authorization = stated ? spec.optString("authorization") : before == null ? "proposal" : before.getString("authorization");
            String permission = before == null ? "readOnly" : before.getString("permissionMode");
            if (caller.isUser()) {
                permission = spec.optString("permissionMode", permission);
            } else if (spec.has("authorization") && !"proposal".equals(spec.optString("authorization")) || spec.has("permissionMode") && !"readOnly".equals(spec.optString("permissionMode"))) {
                throw new SecurityException("EVENT_AUTHORIZATION_USER_ONLY");
            }
            if (!Set.of("preauthorized", "proposal").contains(authorization)) throw new IllegalArgumentException("EVENT_AUTHORIZATION_INVALID");
            if (!PERMISSION_MODES.contains(permission)) throw new IllegalArgumentException("EVENT_PERMISSION_MODE_INVALID");
            if (ProactiveEventSources.LIVE_TRYON.equals(source)) {
                if (!"immediate".equals(cadence) || !"proposal".equals(authorization) || !"readOnly".equals(permission)
                        || !ANY_KEY.equals(key)) throw new IllegalArgumentException("EVENT_LIVE_INVITATION_POLICY");
                JSONObject existing = liveBinding(next);
                if (existing != null && !existing.getString("id").equals(id)) throw new IllegalStateException("EVENT_LIVE_INVITATION_EXISTS");
            }
            JSONObject base = before == null ? new JSONObject() : before;
            long debounce = ranged(spec, "debounceMs", base.optLong("debounceMs"), 1, MAX_DEBOUNCE_MS);
            long batch = ranged(spec, "batchWindowMs", base.optLong("batchWindowMs"), MIN_BATCH_MS, MAX_BATCH_MS);
            long quiet = ranged(spec, "quietWindowMs", base.optLong("quietWindowMs"), MIN_QUIET_MS, MAX_QUIET_MS);
            if (ProactiveEventSources.LIVE_TRYON.equals(source) && (debounce != 0 || batch != 0 || quiet != 0))
                throw new IllegalArgumentException("EVENT_LIVE_INVITATION_POLICY");
            if ("batch".equals(cadence) && batch == 0 && quiet == 0) batch = 60_000;
            JSONObject binding = new JSONObject().put("id", id).put("threadId", threadId).put("source", source).put("matchKey", key)
                    .put("cadence", cadence).put("debounceMs", "immediate".equals(cadence) ? debounce : 0)
                    .put("batchWindowMs", "batch".equals(cadence) ? batch : 0).put("quietWindowMs", "batch".equals(cadence) ? quiet : 0)
                    .put("authorization", authorization).put("permissionMode", permission)
                    .put("label", line(spec.has("label") ? spec.optString("label") : base.optString("label"), 80))
                    .put("instructions", spec.has("instructions") ? line(spec.optString("instructions"), 1000) : base.optString("instructions"))
                    .put("enabled", spec.has("enabled") ? spec.getBoolean("enabled") : base.optBoolean("enabled", true))
                    .put("once", false).put("createdBy", before == null ? (caller.isUser() ? "user" : "agent") : before.getString("createdBy"))
                    .put("createdAt", before == null ? now : before.getLong("createdAt")).put("updatedAt", now)
                    .put("revision", before == null ? 1 : before.getLong("revision") + 1);
            // Sender selectors (notification, sms, missed_call): an omitted list keeps its value, null or [] clears it.
            JSONObject selectors = ProactiveEventSources.selectors(source, spec, before);
            for (Iterator<String> it = selectors.keys(); it.hasNext(); ) {
                String field = it.next();
                binding.put(field, selectors.get(field));
            }
            Object dnd = spec.has("doNotDisturb") ? spec.opt("doNotDisturb") : base.opt("doNotDisturb");
            JSONObject window = doNotDisturb(dnd);
            if (window != null) binding.put("doNotDisturb", window);
            if (cronBinding) {
                JSONObject cron = cronSpec != null ? cronSpec : before.getJSONObject("cron");
                ProactiveCron schedule = ProactiveCron.parse(cron.optString("expr"), cron.optString("timeZone", defaultZone.getId()));
                long nextFire = schedule.next(now);
                binding.put("cron", new JSONObject().put("expr", schedule.expression).put("timeZone", schedule.zone.getId())
                        .put("nextFireAt", nextFire).put("lastFiredAt", before == null || !before.has("cron") ? 0 : before.getJSONObject("cron").optLong("lastFiredAt")));
            }
            JSONObject requested = EventExecutionScope.parse(spec.has("requestedScope") ? spec.opt("requestedScope") : base.opt("requestedScope"));
            // Only a schedule's owner knows in advance what a wake will do; other events carry outside content.
            if (!cronBinding && !EventExecutionScope.isEmpty(requested)) throw new IllegalArgumentException("EVENT_EXECUTION_SCOPE_INVALID");
            binding.put("requestedScope", requested);
            next.getJSONObject("bindings").put(id, binding);
            boolean enabled = binding.getBoolean("enabled");
            boolean same = before != null && enabled && before.getBoolean("enabled") && terms(before).equals(terms(binding));
            // What the edit leaves in force: only the user's stated word grants anything wider than before.
            boolean wider = before != null && before.getString("permissionMode").equals("readOnly") && permission.equals("ask");
            if (!enabled || !stated && (!same || wider)) authorization = "proposal";
            boolean lost = before != null && before.getString("authorization").equals("preauthorized") && authorization.equals("proposal");
            if (before != null && (caller.isUser() ? lost && !spec.has("permissionMode") : !same)) permission = "readOnly";
            binding.put("authorization", authorization).put("permissionMode", permission);
            if (authorization.equals("preauthorized")) {
                binding.put("executionScope", requested);
                binding.put("grantRevision", stated ? binding.getLong("revision") : base.optLong("grantRevision"));
            }
            // An agent's schedule asks the user as soon as it exists, and again whenever it is no longer the one they answered.
            if (enabled && (caller.isUser() ? same && !stated && base.optBoolean("grantPending") : cronBinding && (!same || base.optBoolean("grantPending"))))
                binding.put("grantPending", true);
            binding.put("authRevision", before == null ? binding.getLong("revision") : authRevision(before));
            if (!enabled) {
                String disabled = id;
                settle(next, d -> d.getString("bindingId").equals(disabled) && d.getString("state").equals("pending"), "dropped", "binding_disabled");
            }
            if (before != null && (!same || narrower(before, permission) || (stated || lost) && authorization.equals("proposal") && inForce(next, before)))
                // An edit that states the grant again keeps the schedule going, so a run in progress only loses its old scope.
                endVersion(next, binding, caller.isUser() && (authorization.equals("proposal") || narrower(before, permission)), now);
            return new JSONObject(binding.toString());
        });
    }

    // ---------------------------------------------------------------- grants

    /** What the user agreed to: everything that decides what a binding does and when, without bookkeeping or how far the agreement goes. */
    private static String terms(JSONObject binding) throws Exception {
        JSONObject terms = new JSONObject(binding.toString());
        for (String key : new String[]{"enabled", "updatedAt", "revision", "authRevision", "doNotDisturb", "authorization", "permissionMode", "executionScope", "grantRevision", "grantPending"})
            terms.remove(key);
        terms.put("requestedScope", EventExecutionScope.parse(terms.opt("requestedScope")));
        if (terms.has("cron")) {
            JSONObject cron = terms.getJSONObject("cron");
            terms.put("cron", new JSONObject().put("expr", cron.getString("expr")).put("timeZone", cron.getString("timeZone")));
        }
        return ProactiveEventContext.canonical(terms);
    }

    /**
     * The authorization version of a binding, or of the copy a wake keeps of it: the revision at which the
     * binding last changed what it does or lost a grant. A wake belongs to the version it was made under
     * for good. Bindings stored before versions existed count from their revision.
     */
    private static long authRevision(JSONObject binding) throws Exception { return binding.optLong("authRevision", binding.getLong("revision")); }

    private static boolean narrower(JSONObject before, String permission) throws Exception {
        return before.getString("permissionMode").equals("ask") && permission.equals("readOnly");
    }

    /** Whether the user's word holds for this binding now: for every run, or for a single one that has not ended. */
    private static boolean inForce(JSONObject next, JSONObject binding) throws Exception {
        if (binding.getString("authorization").equals("preauthorized")) return true;
        JSONArray wakes = next.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++) {
            JSONObject wake = wakes.getJSONObject(i);
            if (wake.getString("bindingId").equals(binding.getString("id")) && wake.getString("state").equals("confirmed") && !wake.has("revokedAt")
                    && authRevision(wake.getJSONObject("binding")) == authRevision(binding)) return true;
        }
        return false;
    }

    /** Jobs already made under this version keep standing on it: a grant widens nothing they were given. */
    private static void grant(JSONObject binding, String permission, long now) throws Exception {
        long version = authRevision(binding), revision = binding.getLong("revision") + 1;
        binding.put("authorization", "preauthorized").put("permissionMode", permission)
                .put("executionScope", EventExecutionScope.parse(binding.opt("requestedScope")))
                .put("authRevision", version).put("grantRevision", revision).put("revision", revision).put("updatedAt", now).remove("grantPending");
    }

    private static void ungrant(JSONObject binding, String permission, boolean edited, long now) throws Exception {
        long version = authRevision(binding);
        if (edited) binding.put("revision", binding.getLong("revision") + 1).put("updatedAt", now);
        binding.put("authorization", "proposal").put("permissionMode", permission).put("authRevision", version);
        for (String key : new String[]{"executionScope", "grantRevision", "grantPending"}) binding.remove(key);
    }

    /**
     * The one way anything the user allowed ends: the binding's current revision starts a new version, and
     * every job and schedule time of the old one is withdrawn for good. [stopRunning], for a user who
     * allows less than before, also stops a run in progress; otherwise it finishes read-only, as when an
     * agent changes its own schedule from inside the run.
     */
    private void endVersion(JSONObject next, JSONObject binding, boolean stopRunning, long now) throws Exception {
        String id = binding.getString("id");
        binding.put("authRevision", binding.getLong("revision"));
        if (binding.has("cron"))
            settle(next, d -> d.getString("bindingId").equals(id) && d.getString("state").equals("pending"), "dropped", "binding_changed");
        revokeWakes(next, id, binding, stopRunning, now);
    }

    /**
     * The binding a wake still stands on, or null once it was switched off, deleted or started a new
     * version since. A one-shot wait closes with its wake, so its own snapshot is all there is.
     */
    private static JSONObject standing(JSONObject from, JSONObject wake) throws Exception {
        JSONObject snapshot = wake.getJSONObject("binding");
        if (snapshot.optBoolean("once")) return snapshot;
        JSONObject binding = from.getJSONObject("bindings").optJSONObject(wake.getString("bindingId"));
        return binding != null && binding.optBoolean("enabled") && authRevision(binding) == authRevision(snapshot) ? binding : null;
    }

    /** A wake for the user, with its binding as it is now: an answer names the revision shown here. */
    private static JSONObject shown(JSONObject from, JSONObject wake) throws Exception {
        JSONObject binding = standing(from, wake);
        return binding == null ? new JSONObject(wake.toString()) : new JSONObject(wake.toString()).put("binding", new JSONObject(binding.toString()));
    }

    /** Whether a queued job may run: nothing withdrew it, and its binding still is the one it was made under. */
    private static boolean admissible(JSONObject from, JSONObject wake) throws Exception {
        return Set.of("queued", "confirmed").contains(wake.getString("state")) && !wake.has("revokedAt") && standing(from, wake) != null;
    }

    /**
     * Withdraw every unfinished job of a binding. One that has not started never will; a running one is
     * stopped only when [stopRunning], and has lost the grant either way. One whose end is already decided
     * ({@link #conclude}) has nothing left to withdraw. {@code revocationPending} hands the job files to
     * {@link ProactiveEvents} and survives a restart. [binding] is null once deleted.
     */
    private void revokeWakes(JSONObject next, String bindingId, JSONObject binding, boolean stopRunning, long now) throws Exception {
        boolean live = binding != null && binding.getBoolean("enabled") && !binding.has("cron");
        JSONArray wakes = next.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++) {
            JSONObject wake = wakes.getJSONObject(i);
            if (!wake.getString("bindingId").equals(bindingId) || !LIVE_WAKE.contains(wake.getString("state")) || wake.has("revokedAt")) continue;
            if (wake.has("startedAt")) {
                if (stopRunning && !wake.has("concluded")) wake.put("revokedAt", now).put("revocationPending", true);
                continue;
            }
            wake.remove("snoozeUntil");
            wake.remove("noticePending");
            wake.put("state", "revoked").put("settledAt", now).put("revokedAt", now).put("revocationPending", true);
            // An event is not lost with the job that carried it; a missed schedule time is not replayed.
            JSONArray deliveries = next.getJSONArray("deliveries");
            for (int j = 0; j < deliveries.length(); j++) {
                JSONObject d = deliveries.getJSONObject(j);
                if (!d.getString("taskId").equals(wake.getString("taskId"))) continue;
                if (live) d.put("state", "silent_buffer".equals(binding.getString("cadence")) ? "buffered" : "pending").put("taskId", "").put("settledAt", 0);
                else d.put("state", "dropped").put("reason", "binding_changed").put("settledAt", now);
            }
        }
    }

    /** Wakes whose job files still have to be closed after a withdrawn grant. */
    synchronized List<JSONObject> revocations() throws Exception {
        List<JSONObject> result = new ArrayList<>();
        JSONArray wakes = state.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++)
            if (wakes.getJSONObject(i).optBoolean("revocationPending")) result.add(new JSONObject(wakes.getJSONObject(i).toString()));
        return result;
    }

    synchronized void revocationApplied(String taskId) throws Exception {
        change(next -> wakeIn(next, taskId).remove("revocationPending"));
    }

    /**
     * The task queue is about to run this job: checked against the committed bindings, also after a
     * restart. Returns the wake, or null when its grant is gone and nothing may run.
     */
    synchronized JSONObject admit(String taskId) throws Exception {
        return change(next -> {
            JSONObject wake;
            try { wake = wakeIn(next, taskId); } catch (IllegalArgumentException unknown) { return null; }
            if (!admissible(next, wake)) return null;
            return new JSONObject(wake.put("startedAt", clock.getAsLong()).toString());
        });
    }

    /** What the running job may do beyond reading, or null once its grant no longer stands. */
    synchronized JSONObject turnScope(String taskId, String threadId) throws Exception {
        JSONObject wake = wakeIn(state, taskId);
        return wake.has("startedAt") && wake.getString("threadId").equals(threadId) && admissible(state, wake) ? wake.optJSONObject("executionScope") : null;
    }

    /**
     * The running job reached {@code outcome}. This decides how it ends, in the same lock as every
     * withdrawal: one withdrawn before is cancelled whatever it reached, one withdrawn after has already
     * ended. Returns the outcome its task record must state.
     */
    synchronized String conclude(String taskId, String outcome) throws Exception {
        return change(next -> {
            JSONObject wake;
            try { wake = wakeIn(next, taskId); } catch (IllegalArgumentException unknown) { return outcome; }
            if (wake.has("revokedAt")) return "cancelled";
            wake.put("concluded", true);
            return outcome;
        });
    }

    /**
     * Schedules an agent made or changed that the user has not answered yet, oldest first. One with a run
     * that is due asks through that run's proposal instead: the answer there covers both.
     */
    synchronized JSONArray pendingGrants() throws Exception {
        List<JSONObject> rows = new ArrayList<>();
        Set<String> due = new java.util.HashSet<>();
        JSONArray wakes = state.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++)
            if (wakes.getJSONObject(i).getString("state").equals("proposed") && standing(state, wakes.getJSONObject(i)) != null) due.add(wakes.getJSONObject(i).getString("bindingId"));
        JSONObject bindings = state.getJSONObject("bindings");
        for (Iterator<String> it = bindings.keys(); it.hasNext(); ) {
            JSONObject binding = bindings.getJSONObject(it.next());
            if (binding.optBoolean("grantPending") && !due.contains(binding.getString("id"))) rows.add(new JSONObject(binding.toString()));
        }
        rows.sort(Comparator.comparingLong(r -> r.optLong("updatedAt")));
        return new JSONArray(rows);
    }

    /** The newest run of each standing binding, where it stopped because it needs the user and was not acknowledged. */
    synchronized JSONArray blockedRuns() throws Exception {
        long now = clock.getAsLong();
        Map<String, JSONObject> newest = new LinkedHashMap<>();
        JSONArray wakes = state.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++)
            if (wakes.getJSONObject(i).getString("state").equals("finished")) newest.put(wakes.getJSONObject(i).getString("bindingId"), wakes.getJSONObject(i));
        JSONArray result = new JSONArray();
        for (JSONObject wake : newest.values()) {
            if (!"needs_user".equals(wake.optString("outcome")) || wake.has("acknowledgedAt") || now - wake.getLong("settledAt") >= BLOCKED_TTL_MS) continue;
            JSONObject binding = state.getJSONObject("bindings").optJSONObject(wake.getString("bindingId"));
            // A binding changed or granted since then has answered the question this run stopped on.
            if (binding != null && standing(state, wake) == binding && binding.optLong("grantRevision") <= wake.optLong("endRevision", binding.getLong("revision"))) result.put(shown(state, wake));
        }
        return result;
    }

    /** User-only: the user has seen why a run stopped. */
    synchronized JSONObject acknowledge(String taskId) throws Exception {
        return change(next -> {
            JSONObject wake = wakeIn(next, taskId);
            if (!wake.getString("state").equals("finished")) throw new IllegalStateException("EVENT_WAKE_NOT_FINISHED");
            return new JSONObject(wake.put("acknowledgedAt", clock.getAsLong()).toString());
        });
    }

    synchronized JSONObject deleteBinding(Caller caller, String id) throws Exception {
        return change(next -> {
            JSONObject binding = owned(next, caller, id);
            if (!caller.isUser() && !"agent".equals(binding.optString("createdBy"))) throw new SecurityException("EVENT_BINDING_USER_OWNED");
            int dropped = settle(next, d -> d.getString("bindingId").equals(id) && Set.of("pending", "buffered").contains(d.getString("state")), "dropped", "binding_deleted");
            next.getJSONObject("bindings").remove(id);
            revokeWakes(next, id, null, caller.isUser(), clock.getAsLong());
            return new JSONObject().put("deleted", id).put("droppedDeliveries", dropped);
        });
    }

    /**
     * User-only: let a binding wake its conversation by itself within its requested scope, or say no. A no
     * takes back whatever is in force, the whole schedule's grant or a single confirmed run, with its jobs;
     * with nothing in force it only answers the question a new schedule asks.
     */
    synchronized JSONObject authorize(String id, String authorization, String permissionMode, long expectedRevision) throws Exception {
        return change(next -> {
            JSONObject binding = owned(next, Caller.user(), id);
            if (expectedRevision > 0 && binding.getLong("revision") != expectedRevision) throw new IllegalStateException("EVENT_BINDING_STALE_REVISION");
            if (!Set.of("preauthorized", "proposal").contains(authorization)) throw new IllegalArgumentException("EVENT_AUTHORIZATION_INVALID");
            if (binding.optBoolean("once")) throw new IllegalArgumentException("EVENT_WAIT_IMMUTABLE");
            String permission = permissionMode == null || permissionMode.isEmpty() ? "readOnly" : permissionMode;
            if (!PERMISSION_MODES.contains(permission)) throw new IllegalArgumentException("EVENT_PERMISSION_MODE_INVALID");
            boolean automatic = "preauthorized".equals(authorization);
            if (ProactiveEventSources.LIVE_TRYON.equals(binding.optString("source")) && (automatic || !"readOnly".equals(permission)))
                throw new IllegalArgumentException("EVENT_LIVE_INVITATION_POLICY");
            long now = clock.getAsLong();
            boolean ends = narrower(binding, permission) || !automatic && inForce(next, binding);
            if (automatic) grant(binding, permission, now);
            else ungrant(binding, permission, ends || !binding.getString("permissionMode").equals(permission), now);
            if (ends) endVersion(next, binding, true, now);
            return new JSONObject(binding.toString());
        });
    }

    synchronized boolean hasActiveBinding(String source) throws Exception {
        JSONObject bindings = state.getJSONObject("bindings");
        for (Iterator<String> it = bindings.keys(); it.hasNext(); ) {
            JSONObject binding = bindings.getJSONObject(it.next());
            if (source.equals(binding.optString("source")) && binding.optBoolean("enabled") && !binding.optBoolean("consumed"))
                return true;
        }
        return false;
    }

    // Setup needs only a count, never subscriber instructions, conversation IDs or the original events.
    // Sender filters still apply on actual delivery, so this is a possible overlap.
    synchronized int invitationSubscriptions(String source) throws Exception {
        JSONObject bindings=state.getJSONObject("bindings");
        int count=0;
        for(Iterator<String> keys=bindings.keys();keys.hasNext();){
            JSONObject row=bindings.getJSONObject(keys.next());
            if(!row.optBoolean("enabled") || !"notification".equals(row.optString("source")))continue;
            String key=row.optString("matchKey");
            if(ANY_KEY.equals(key) || source.equals(key))count++;
        }
        return count;
    }

    /** Only a posted task notification can take over a personal alert. A binding
     * is an overlap warning, never proof of delivery. No task content leaves the bus. */
    synchronized JSONObject calendarDelivery(JSONArray instances)throws Exception{
        if(instances.length()>40)throw new IllegalArgumentException("TOO_MANY_INSTANCES");
        JSONObject result=new JSONObject(), bindings=state.getJSONObject("bindings");
        Map<String,String> calendars=new HashMap<>();
        Map<String,Long> ends=new HashMap<>();
        for(int i=0;i<instances.length();i++){
            var row=instances.getJSONObject(i);
            String occurrence="cal:"+row.getLong("eventId")+":"+row.getLong("begin");
            String calendar="cal-"+row.getLong("calendarId");
            calendars.put(occurrence,calendar);
            ends.put(occurrence,row.getLong("end"));
            var info=new JSONObject().put("tasks",new JSONArray());
            for(var keys=bindings.keys();keys.hasNext();){
                var b=bindings.getJSONObject(keys.next());
                if(b.optBoolean("enabled") && !b.optBoolean("consumed") && "calendar".equals(b.optString("source"))
                        && "proposal".equals(b.optString("authorization")) && "immediate".equals(b.optString("cadence"))
                        && (ANY_KEY.equals(b.optString("matchKey")) || calendar.equals(b.optString("matchKey")))){
                    info.put("possible",true);
                    break;
                }
            }
            result.put(occurrence,info);
        }
        var events=state.getJSONArray("events");
        Map<String,String> selected=new HashMap<>();
        for(int i=0;i<events.length();i++){
            var event=events.getJSONObject(i);
            String key=event.optString("dedupeKey");
            if("calendar".equals(event.optString("source")) && event.getString("matchKey").equals(calendars.get(key))
                    && event.getJSONObject("payload").getLong("end")==ends.get(key))selected.put(event.getString("id"),key);
        }
        var wakes=state.getJSONArray("wakes");
        for(int i=0;i<wakes.length();i++){
            var wake=wakes.getJSONObject(i);
            if(!"proposed".equals(wake.optString("state")))continue;
            var ids=wake.getJSONArray("eventIds");
            for(int j=0;j<ids.length();j++){
                String key=selected.get(ids.getString(j));
                if(key!=null)result.getJSONObject(key).put("possible",true).getJSONArray("tasks").put(wake.getString("taskId"));
            }
        }
        return result;
    }

    synchronized JSONArray listBindings(Caller caller, String threadFilter) throws Exception {
        List<JSONObject> rows = new ArrayList<>();
        JSONObject bindings = state.getJSONObject("bindings");
        for (Iterator<String> it = bindings.keys(); it.hasNext(); ) {
            JSONObject binding = bindings.getJSONObject(it.next());
            String thread = binding.getString("threadId");
            if (!caller.isUser() && !thread.equals(caller.threadId())) continue;
            if (threadFilter != null && !threadFilter.isEmpty() && !thread.equals(threadFilter)) continue;
            JSONObject row = new JSONObject(binding.toString());
            int pending = 0, buffered = 0;
            JSONArray deliveries = state.getJSONArray("deliveries");
            for (int i = 0; i < deliveries.length(); i++) {
                JSONObject d = deliveries.getJSONObject(i);
                if (!d.getString("bindingId").equals(binding.getString("id"))) continue;
                if (d.getString("state").equals("pending")) pending++;
                if (d.getString("state").equals("buffered")) buffered++;
            }
            rows.add(row.put("pending", pending).put("buffered", buffered));
        }
        rows.sort(Comparator.comparingLong(r -> r.optLong("createdAt")));
        return new JSONArray(rows);
    }

    // ---------------------------------------------------------------- publishing

    /**
     * Producer identity is assigned by the integration layer, never taken from a request body. A
     * first-party producer carries the verified identity ({@code id}) that {@link ProactiveEventSources}
     * authorizes per source; its {@code threadId} is the conversation the event originates from, which
     * the event never wakes (as an agent's own emission never wakes its own conversation).
     */
    record Producer(String kind, String threadId, String id) {
        static final String FIRST_PARTY = "firstParty";
        static Producer system() { return new Producer("system", null, ""); }
        static Producer thread(String threadId) { requireThread(threadId); return new Producer(SOURCE_THREAD, threadId, ""); }
        static Producer firstParty(String id, String originThread) {
            if (id == null || id.isEmpty()) throw new SecurityException("EVENT_PRODUCER_NOT_AUTHORIZED");
            return new Producer(FIRST_PARTY, originThread, id);
        }
    }

    /**
     * Route one event. With no matching binding nothing is stored. A repeated (source, matchKey,
     * dedupeKey) within the retention window returns the original event ID and creates no delivery.
     */
    synchronized JSONObject publish(Producer producer, String rawSource, String rawKey, String rawDedupe, Object rawPayload) throws Exception {
        String source = source(rawSource);
        if (producer.kind().equals("system") && RESERVED_SOURCES.contains(source)) throw new IllegalArgumentException("EVENT_SOURCE_RESERVED");
        if (producer.kind().equals(SOURCE_THREAD) && !SOURCE_THREAD.equals(source)) throw new IllegalArgumentException("EVENT_SOURCE_RESERVED");
        // First-party sources (notification, calendar, ...) come only from their verified producer: neither
        // the generic system surface nor an agent can forge a "notification" event.
        boolean firstParty = producer.kind().equals(Producer.FIRST_PARTY);
        if (ProactiveEventSources.firstParty(source) && !firstParty) throw new IllegalArgumentException("EVENT_SOURCE_RESERVED");
        if (firstParty && !ProactiveEventSources.allowed(producer.id(), source)) throw new SecurityException("EVENT_PRODUCER_NOT_AUTHORIZED");
        // LIVE invitations must use the bounded, expiring local-choice path, never a conversation wake.
        if (ProactiveEventSources.LIVE_TRYON.equals(source)) throw new IllegalArgumentException("EVENT_LIVE_INVITATION_POLICY");
        String key = matchKey(rawKey, false), dedupe = dedupeKey(rawDedupe);
        Object payload = payload(rawPayload);
        long now = clock.getAsLong();
        String dedupeId = dedupe.isEmpty() ? null : source + "\n" + key + "\n" + dedupe;
        if (dedupeId != null && state.getJSONObject("dedupe").has(dedupeId))
            return new JSONObject().put("duplicate", true).put("eventId", state.getJSONObject("dedupe").getJSONObject(dedupeId).getString("eventId")).put("deliveries", 0);
        if (producer.kind().equals("system") || firstParty) {
            List<Long> window = sourceWindows.computeIfAbsent(source, s -> new ArrayList<>());
            window.removeIf(at -> now - at >= 60_000);
            if (window.size() >= SOURCE_EVENTS_PER_MINUTE) throw new IllegalStateException("EVENT_RATE_LIMITED");
            window.add(now);
        }
        return change(next -> {
            if (producer.kind().equals(SOURCE_THREAD)) {
                JSONArray emits = next.getJSONObject("emits").optJSONArray(producer.threadId());
                JSONArray kept = new JSONArray();
                if (emits != null) for (int i = 0; i < emits.length(); i++) if (now - emits.getLong(i) < 3_600_000L) kept.put(emits.getLong(i));
                if (kept.length() >= THREAD_EMITS_PER_HOUR) throw new IllegalStateException("EVENT_RATE_LIMITED");
                next.getJSONObject("emits").put(producer.threadId(), kept.put(now));
            }
            JSONObject routed = route(next, producer, source, key, dedupe, payload, null, now);
            if (next.toString().length() > storeChars) {
                compact(next);
                if (next.toString().length() > storeChars) throw new IllegalStateException("EVENT_STORE_FULL");
            }
            return routed;
        });
    }

    /** Drop all settled history (diagnostics only); open deliveries, live wakes and their events stay. */
    private static void compact(JSONObject next) throws Exception {
        Set<String> open = Set.of("pending", "buffered", "waking", "proposing", "proposed");
        JSONArray deliveries = next.getJSONArray("deliveries"), keptDeliveries = new JSONArray();
        java.util.HashSet<String> needed = new java.util.HashSet<>();
        for (int i = 0; i < deliveries.length(); i++) {
            JSONObject d = deliveries.getJSONObject(i);
            if (open.contains(d.getString("state"))) { keptDeliveries.put(d); needed.add(d.getString("eventId")); }
        }
        JSONArray wakes = next.getJSONArray("wakes"), keptWakes = new JSONArray();
        for (int i = 0; i < wakes.length(); i++) {
            JSONObject wake = wakes.getJSONObject(i);
            if (!LIVE_WAKE.contains(wake.getString("state")) && !wake.optBoolean("revocationPending")) continue;
            keptWakes.put(wake);
            JSONArray ids = wake.getJSONArray("eventIds");
            for (int j = 0; j < ids.length(); j++) needed.add(ids.getString(j));
        }
        JSONArray events = next.getJSONArray("events"), keptEvents = new JSONArray();
        for (int i = 0; i < events.length(); i++) if (needed.contains(events.getJSONObject(i).getString("id"))) keptEvents.put(events.getJSONObject(i));
        next.put("deliveries", keptDeliveries).put("wakes", keptWakes).put("events", keptEvents);
    }

    /** Store and deliver inside an open change. {@code onlyBinding} restricts cron and timer events to their own binding. */
    private JSONObject route(JSONObject next, Producer producer, String source, String key, String dedupe, Object payload,
            String onlyBinding, long now) throws Exception {
        // One delivery per conversation: its most exact enabled binding wins (exact key before `*`).
        Map<String, JSONObject> chosen = new LinkedHashMap<>();
        JSONObject bindings = next.getJSONObject("bindings");
        List<String> ids = new ArrayList<>();
        for (Iterator<String> it = bindings.keys(); it.hasNext(); ) ids.add(it.next());
        Collections.sort(ids, Comparator.comparingLong(ProactiveEventBus::idNumber));
        for (String id : ids) {
            JSONObject binding = bindings.getJSONObject(id);
            String bindingKey = binding.getString("matchKey");
            if (onlyBinding != null) {
                // Cron and timer events belong to exactly one binding, whatever it listens to otherwise.
                if (!onlyBinding.equals(id) || binding.optBoolean("consumed")) continue;
            } else {
                if (!binding.optBoolean("enabled") || binding.optBoolean("consumed")) continue;
                if (!binding.getString("source").equals(source)) continue;
                if (!bindingKey.equals(key) && !ANY_KEY.equals(bindingKey)) continue;
                // User-written sender selectors: exact or glob comparisons on named sender fields, never interpretation.
                if (!ProactiveEventSources.selects(binding, source, key, payload)) continue;
            }
            String thread = binding.getString("threadId");
            // An agent's own emission (or a first-party event about its own task) never wakes its own conversation.
            if (producer.threadId() != null && thread.equals(producer.threadId())) continue;
            JSONObject current = chosen.get(thread);
            if (current == null || ANY_KEY.equals(current.getString("matchKey")) && !ANY_KEY.equals(bindingKey)) chosen.put(thread, binding);
        }
        if (chosen.isEmpty()) return new JSONObject().put("duplicate", false).put("eventId", JSONObject.NULL).put("deliveries", 0);
        String eventId = "evt_" + seq(next);
        JSONObject event = new JSONObject().put("id", eventId).put("source", source).put("matchKey", key).put("dedupeKey", dedupe)
                .put("payload", payload).put("receivedAt", now).put("producer", new JSONObject().put("kind", producer.kind())
                        .put("threadId", producer.threadId() == null ? "" : producer.threadId()).put("id", producer.id() == null ? "" : producer.id()));
        next.getJSONArray("events").put(event);
        if (!dedupe.isEmpty()) next.getJSONObject("dedupe").put(source + "\n" + key + "\n" + dedupe, new JSONObject().put("eventId", eventId).put("at", now));
        for (JSONObject binding : chosen.values()) {
            boolean buffered = "silent_buffer".equals(binding.getString("cadence"));
            next.getJSONArray("deliveries").put(new JSONObject().put("id", seq(next)).put("eventId", eventId)
                    .put("bindingId", binding.getString("id")).put("threadId", binding.getString("threadId"))
                    .put("state", buffered ? "buffered" : "pending").put("createdAt", now).put("settledAt", 0).put("taskId", "").put("token", ""));
            if (binding.optBoolean("once")) binding.put("consumed", true).put("consumedAt", now);
            if (buffered) trimBuffer(next, binding.getString("threadId"), now);
        }
        return new JSONObject().put("duplicate", false).put("eventId", eventId).put("deliveries", chosen.size());
    }

    /** Read-only attribution for shadow diagnostics. Never export thread IDs or
     * treat a silent buffer as a second attempt to wake a conversation. */
    synchronized boolean sharedWakeTarget(String notification, String reminder) throws Exception {
        JSONArray rows = state.getJSONArray("deliveries");
        Set<String> first = new java.util.HashSet<>(), second = new java.util.HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String event = row.getString("eventId");
            if (!event.equals(notification) && !event.equals(reminder)) continue;
            switch (row.getString("state")) {
                case "pending", "waking", "proposing", "woken", "proposed", "declined", "expired" -> {
                    String thread = row.getString("threadId");
                    (event.equals(notification) ? first : second).add(thread);
                    if (first.contains(thread) && second.contains(thread)) return true;
                }
            }
        }
        return false;
    }

    private static long idNumber(String id) {
        int cut = id.lastIndexOf('_');
        try { return Long.parseLong(id.substring(cut + 1)); } catch (Exception other) { return Long.MAX_VALUE; }
    }

    private static void trimBuffer(JSONObject next, String thread, long now) throws Exception {
        JSONArray deliveries = next.getJSONArray("deliveries");
        int count = 0;
        for (int i = deliveries.length() - 1; i >= 0; i--) {
            JSONObject d = deliveries.getJSONObject(i);
            if (!d.getString("threadId").equals(thread) || !d.getString("state").equals("buffered")) continue;
            if (++count > MAX_BUFFERED_PER_THREAD) d.put("state", "dropped").put("reason", "buffer_full").put("settledAt", now);
        }
    }

    private interface DeliveryFilter { boolean test(JSONObject delivery) throws Exception; }

    private int settle(JSONObject next, DeliveryFilter filter, String newState, String reason) throws Exception {
        JSONArray deliveries = next.getJSONArray("deliveries");
        int count = 0;
        long now = clock.getAsLong();
        for (int i = 0; i < deliveries.length(); i++) {
            JSONObject d = deliveries.getJSONObject(i);
            if (!filter.test(d)) continue;
            d.put("state", newState).put("settledAt", now);
            if (reason != null) d.put("reason", reason);
            count++;
        }
        return count;
    }

    // ---------------------------------------------------------------- one-shot waits

    /**
     * Wake this conversation once, on the next matching event or at the timeout (a synthetic `timer`
     * event). One wait per conversation; it may not shadow a standing binding on the same source and key.
     */
    synchronized JSONObject waitFor(Caller caller, String rawSource, String rawKey, long timeoutMs, String note) throws Exception {
        String thread = caller.isUser() ? null : caller.threadId();
        requireThread(thread);
        String source = source(rawSource);
        if (SOURCE_CRON.equals(source) || SOURCE_TIMER.equals(source)) throw new IllegalArgumentException("EVENT_SOURCE_RESERVED");
        if (!caller.isUser() && ProactiveEventSources.userGrantOnly(source)) throw new SecurityException("EVENT_SOURCE_USER_GRANT_REQUIRED");
        String key = matchKey(rawKey, true);
        if (timeoutMs < MIN_WAIT_MS || timeoutMs > MAX_WAIT_MS) throw new IllegalArgumentException("EVENT_WAIT_TIMEOUT_OUT_OF_RANGE");
        String text = line(note, 300);
        return change(next -> {
            long now = clock.getAsLong();
            JSONObject bindings = next.getJSONObject("bindings");
            for (Iterator<String> it = bindings.keys(); it.hasNext(); ) {
                JSONObject b = bindings.getJSONObject(it.next());
                if (!b.getString("threadId").equals(thread)) continue;
                if (b.optBoolean("once")) throw new IllegalStateException("EVENT_WAIT_ALREADY_ACTIVE");
                if (b.optBoolean("enabled") && b.getString("source").equals(source) && b.getString("matchKey").equals(key) && !"silent_buffer".equals(b.getString("cadence")))
                    throw new IllegalStateException("EVENT_WAIT_SHADOWS_BINDING");
            }
            if (bindings.length() >= MAX_BINDINGS || bindingsOf(next, thread) >= MAX_BINDINGS_PER_THREAD) throw new IllegalStateException("EVENT_BINDING_CAPACITY");
            String id = "wait_" + seq(next);
            JSONObject binding = new JSONObject().put("id", id).put("threadId", thread).put("source", source).put("matchKey", key)
                    .put("cadence", "immediate").put("debounceMs", 0).put("batchWindowMs", 0).put("quietWindowMs", 0)
                    .put("authorization", "wait").put("permissionMode", "readOnly").put("label", text).put("instructions", "")
                    .put("enabled", true).put("once", true).put("consumed", false).put("expiresAt", now + timeoutMs)
                    .put("createdBy", caller.isUser() ? "user" : "agent").put("createdAt", now).put("updatedAt", now).put("revision", 1);
            bindings.put(id, binding);
            return new JSONObject(binding.toString());
        });
    }

    // ---------------------------------------------------------------- timers and wakes

    /** When the pending deliveries of a binding are due (mechanical timers only), or Long.MAX_VALUE. */
    long dueAt(JSONObject binding, long firstAt, long lastAt) throws Exception {
        String cadence = binding.getString("cadence");
        long due;
        if ("immediate".equals(cadence)) {
            long debounce = binding.optLong("debounceMs");
            due = debounce <= 0 ? firstAt : Math.min(lastAt + debounce, firstAt + IMMEDIATE_CEILING_MS);
        } else if ("batch".equals(cadence)) {
            long batch = binding.optLong("batchWindowMs"), quiet = binding.optLong("quietWindowMs");
            due = Long.MAX_VALUE;
            if (batch > 0) due = Math.min(due, firstAt + batch);
            if (quiet > 0) due = Math.min(due, lastAt + quiet);
            if (due == Long.MAX_VALUE) due = firstAt;
        } else return Long.MAX_VALUE;
        return binding.optBoolean("once") ? due : outsideDoNotDisturb(binding.optJSONObject("doNotDisturb"), due);
    }

    /** Push {@code at} to the end of the binding's do-not-disturb window when it falls inside it. */
    static long outsideDoNotDisturb(JSONObject window, long at) {
        if (window == null) return at;
        ZoneId zone = ZoneId.of(window.optString("timeZone"));
        LocalTime start = LocalTime.parse(window.optString("start")), end = LocalTime.parse(window.optString("end"));
        ZonedDateTime local = java.time.Instant.ofEpochMilli(at).atZone(zone);
        LocalTime time = local.toLocalTime();
        boolean overnight = start.isAfter(end);
        boolean inside = overnight ? !time.isBefore(start) || time.isBefore(end) : !time.isBefore(start) && time.isBefore(end);
        if (!inside) return at;
        ZonedDateTime until = local.with(end).withSecond(0).withNano(0);
        if (!until.isAfter(local)) until = until.plusDays(1);
        return until.toInstant().toEpochMilli();
    }

    /**
     * Advance every timer and turn due deliveries into wake records. Each returned wake is already
     * committed in state `materializing`, so the caller can create its TaskBroker job and then call
     * {@link #materialized}; after a crash {@link #unmaterialized()} returns it again. {@code allocate}
     * reserves a TaskBroker task ID for a given clock value.
     */
    synchronized List<JSONObject> flushDue(LongFunction<String> allocate) throws Exception {
        return change(next -> {
            long now = clock.getAsLong();
            if (now - lastPrune >= PRUNE_EVERY_MS) { prune(next, now); lastPrune = now; }
            expireProposals(next, now);
            fireCrons(next, now);
            expireWaits(next, now);
            List<JSONObject> created = new ArrayList<>();
            Map<String, long[]> windows = new LinkedHashMap<>();
            JSONArray deliveries = next.getJSONArray("deliveries");
            for (int i = 0; i < deliveries.length(); i++) {
                JSONObject d = deliveries.getJSONObject(i);
                if (!d.getString("state").equals("pending")) continue;
                long[] window = windows.computeIfAbsent(d.getString("bindingId"), k -> new long[]{Long.MAX_VALUE, 0});
                window[0] = Math.min(window[0], d.getLong("createdAt"));
                window[1] = Math.max(window[1], d.getLong("createdAt"));
            }
            List<Map.Entry<String, long[]>> ordered = new ArrayList<>(windows.entrySet());
            ordered.sort(Comparator.comparingLong(e -> e.getValue()[0]));
            for (Map.Entry<String, long[]> entry : ordered) {
                JSONObject binding = next.getJSONObject("bindings").optJSONObject(entry.getKey());
                if (binding == null) {
                    String gone = entry.getKey();
                    settle(next, d -> d.getString("bindingId").equals(gone) && d.getString("state").equals("pending"), "dropped", "binding_missing");
                    continue;
                }
                if (dueAt(binding, entry.getValue()[0], entry.getValue()[1]) > now) continue;
                String kind = kindFor(next, binding, now);
                if (blocked(next, binding, kind)) continue;
                created.add(createWake(next, binding, kind, allocate.apply(now), now));
            }
            return created;
        });
    }

    /** Whether a due binding wakes its conversation by itself or asks the user first. */
    private static String kindFor(JSONObject next, JSONObject binding, long now) throws Exception {
        return switch (binding.getString("authorization")) {
            case "preauthorized" -> "wake";
            case "wait" -> agentWaitBudget(next, binding.getString("threadId"), now) ? "wake" : "proposal";
            default -> "proposal";
        };
    }

    /** A conversation runs one event job at a time, and a binding has at most one open proposal. */
    private static boolean blocked(JSONObject next, JSONObject binding, String kind) throws Exception {
        JSONArray wakes = next.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++) {
            JSONObject wake = wakes.getJSONObject(i);
            String state = wake.getString("state");
            boolean running = wake.getString("kind").equals("wake") && Set.of("materializing", "queued").contains(state) || state.equals("confirmed");
            if (kind.equals("wake") && running && wake.getString("threadId").equals(binding.getString("threadId"))) return true;
            boolean open = wake.getString("kind").equals("proposal") && Set.of("materializing", "proposed", "snoozed").contains(state);
            if (kind.equals("proposal") && open && wake.getString("bindingId").equals(binding.getString("id"))) return true;
        }
        return false;
    }

    private JSONObject createWake(JSONObject next, JSONObject binding, String kind, String taskId, long now) throws Exception {
        String bindingId = binding.getString("id"), thread = binding.getString("threadId");
        JSONArray eventIds = new JSONArray();
        JSONArray deliveries = next.getJSONArray("deliveries");
        for (int i = 0; i < deliveries.length() && eventIds.length() < MAX_EVENTS_PER_WAKE; i++) {
            JSONObject d = deliveries.getJSONObject(i);
            if (!d.getString("bindingId").equals(bindingId) || !d.getString("state").equals("pending")) continue;
            d.put("state", kind.equals("wake") ? "waking" : "proposing").put("taskId", taskId);
            eventIds.put(d.getString("eventId"));
        }
        if (binding.optBoolean("once") && kind.equals("wake")) {
            JSONObject wakes = next.getJSONObject("agentWakes");
            JSONArray kept = new JSONArray(), past = wakes.optJSONArray(thread);
            if (past != null) for (int i = 0; i < past.length(); i++) if (now - past.getLong(i) < 86_400_000L) kept.put(past.getLong(i));
            wakes.put(thread, kept.put(now));
        }
        JSONObject wake = new JSONObject().put("taskId", taskId).put("kind", kind).put("state", "materializing")
                .put("bindingId", bindingId).put("threadId", thread).put("eventIds", eventIds).put("createdAt", now)
                .put("binding", new JSONObject(binding.toString()));
        if (kind.equals("wake") && binding.has("executionScope")) wake.put("executionScope", binding.getJSONObject("executionScope"));
        next.getJSONArray("wakes").put(wake);
        if (binding.optBoolean("once")) next.getJSONObject("bindings").remove(bindingId);
        return new JSONObject(wake.toString());
    }

    private static boolean agentWaitBudget(JSONObject next, String thread, long now) throws Exception {
        JSONArray past = next.getJSONObject("agentWakes").optJSONArray(thread);
        int recent = 0;
        if (past != null) for (int i = 0; i < past.length(); i++) if (now - past.getLong(i) < 86_400_000L) recent++;
        return recent < AGENT_WAIT_WAKES_PER_DAY;
    }

    private void fireCrons(JSONObject next, long now) throws Exception {
        JSONObject bindings = next.getJSONObject("bindings");
        List<String> ids = new ArrayList<>();
        for (Iterator<String> it = bindings.keys(); it.hasNext(); ) ids.add(it.next());
        for (String id : ids) {
            JSONObject binding = bindings.getJSONObject(id);
            JSONObject cron = binding.optJSONObject("cron");
            if (cron == null) continue;
            long due = cron.optLong("nextFireAt", -1);
            if (due < 0 || due > now) continue;
            ProactiveCron schedule = ProactiveCron.parse(cron.getString("expr"), cron.getString("timeZone"));
            // Exactly once: the next fire time advances in the same commit that stores the event, and the
            // scheduled minute is the dedupe key, so a rewound clock cannot store the same minute twice.
            cron.put("nextFireAt", schedule.next(Math.max(now, due)));
            if (now - due > CRON_CATCH_UP_MS || !binding.optBoolean("enabled")) { cron.put("skippedAt", due); continue; }
            cron.put("lastFiredAt", due);
            String dedupe = "minute:" + due;
            String dedupeId = SOURCE_CRON + "\n" + id + "\n" + dedupe;
            if (next.getJSONObject("dedupe").has(dedupeId)) continue;
            JSONObject payload = new JSONObject().put("scheduledFor", java.time.Instant.ofEpochMilli(due).atZone(schedule.zone).toOffsetDateTime().toString())
                    .put("expr", schedule.expression).put("timeZone", schedule.zone.getId());
            route(next, new Producer(SOURCE_CRON, null, ""), SOURCE_CRON, id, dedupe, payload, id, now);
        }
    }

    private void expireWaits(JSONObject next, long now) throws Exception {
        JSONObject bindings = next.getJSONObject("bindings");
        List<String> ids = new ArrayList<>();
        for (Iterator<String> it = bindings.keys(); it.hasNext(); ) ids.add(it.next());
        for (String id : ids) {
            JSONObject binding = bindings.getJSONObject(id);
            if (!binding.optBoolean("once") || binding.optBoolean("consumed") || binding.optLong("expiresAt") > now) continue;
            // The timeout is an ordinary event on the binding's own path: the same delivery, wake and job.
            JSONObject payload = new JSONObject().put("waitId", id).put("timedOut", true).put("waitedFor",
                    new JSONObject().put("source", binding.getString("source")).put("matchKey", binding.getString("matchKey")))
                    .put("expiresAt", java.time.Instant.ofEpochMilli(binding.getLong("expiresAt")).toString());
            binding.put("timedOut", true);
            route(next, new Producer(SOURCE_TIMER, null, ""), SOURCE_TIMER, id, "timeout", payload, id, now);
        }
    }

    private void expireProposals(JSONObject next, long now) throws Exception {
        JSONArray wakes = next.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++) {
            JSONObject wake = wakes.getJSONObject(i);
            // The 24-hour answer window restarts when a snoozed proposal asks again; a snoozed one never expires.
            if (!wake.getString("state").equals("proposed") || now - wake.optLong("proposedAt", wake.getLong("createdAt")) < PROPOSAL_TTL_MS) continue;
            wake.remove("noticePending");
            wake.put("state", "expired").put("settledAt", now);
            String task = wake.getString("taskId");
            settle(next, d -> d.getString("taskId").equals(task) && d.getString("state").equals("proposed"), "expired", "proposal_expired");
        }
    }

    synchronized List<JSONObject> unmaterialized() throws Exception {
        List<JSONObject> result = new ArrayList<>();
        JSONArray wakes = state.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++)
            if (wakes.getJSONObject(i).getString("state").equals("materializing")) result.add(new JSONObject(wakes.getJSONObject(i).toString()));
        return result;
    }

    private static JSONObject wakeIn(JSONObject next, String taskId) throws Exception {
        JSONArray wakes = next.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++) if (wakes.getJSONObject(i).getString("taskId").equals(taskId)) return wakes.getJSONObject(i);
        throw new IllegalArgumentException("EVENT_WAKE_NOT_FOUND");
    }

    /**
     * The task files of a wake now exist: a wake is queued, a proposal awaits the user. True when its job
     * may be handed to the task queue, which runs only what is queued here.
     */
    synchronized boolean materialized(String taskId) throws Exception {
        return change(next -> {
            JSONObject wake = wakeIn(next, taskId);
            if (!wake.getString("state").equals("materializing")) return false;
            boolean auto = wake.getString("kind").equals("wake");
            wake.put("state", auto ? "queued" : "proposed");
            if (!auto) wake.put("proposedAt", clock.getAsLong()).put("noticePending", true);
            settle(next, d -> d.getString("taskId").equals(taskId) && Set.of("waking", "proposing").contains(d.getString("state")), auto ? "woken" : "proposed", null);
            return auto;
        });
    }

    // The marker is written with the proposal, so a process exit cannot lose the handoff.
    // Old, already visible proposals have no marker. Snoozing starts a new delivery generation.
    record Notice(String taskId, int snoozeCount) {
        boolean matches(JSONObject wake) {
            return wake.optBoolean("noticePending") && "proposed".equals(wake.optString("state"))
                    && snoozeCount == wake.optInt("snoozeCount") && taskId.equals(wake.optString("taskId"));
        }
    }

    synchronized List<Notice> pendingNotices() throws Exception {
        List<Notice> result = new ArrayList<>();
        JSONArray wakes = state.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++) {
            JSONObject wake = wakes.getJSONObject(i);
            if (wake.optBoolean("noticePending") && "proposed".equals(wake.optString("state")))
                result.add(new Notice(wake.getString("taskId"), wake.optInt("snoozeCount")));
        }
        return result;
    }

    synchronized JSONObject pendingProposal(Notice notice) throws Exception {
        JSONObject wake = wakeIn(state, notice.taskId());
        return notice.matches(wake) ? new JSONObject(wake.toString()) : null;
    }

    synchronized void noticeDispatched(Notice notice) throws Exception {
        if (!notice.matches(wakeIn(state, notice.taskId()))) return;
        change(next -> {
            wakeIn(next, notice.taskId()).remove("noticePending");
            return null;
        });
    }

    /** Open TaskBroker jobs whose `done` marker the integration layer should watch. */
    synchronized List<String> runningTasks() throws Exception {
        List<String> result = new ArrayList<>();
        JSONArray wakes = state.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++)
            if (Set.of("queued", "confirmed").contains(wakes.getJSONObject(i).getString("state"))) result.add(wakes.getJSONObject(i).getString("taskId"));
        return result;
    }

    /** {@code reason} is the job's own stable message code, shown when the outcome needs the user. */
    synchronized void taskFinished(String taskId, String outcome, JSONObject reason) throws Exception {
        change(next -> {
            JSONObject wake = wakeIn(next, taskId), binding = standing(next, wake);
            if (binding != null) wake.put("endRevision", binding.getLong("revision"));
            if (Set.of("queued", "confirmed").contains(wake.getString("state")))
                wake.put("state", "finished").put("outcome", wake.has("revokedAt") ? "cancelled" : line(outcome, 40)).put("reason", reason).put("settledAt", clock.getAsLong());
            return null;
        });
    }

    /**
     * User-only: run a proposal. The grant covers this wake alone, or with {@code always} the binding too;
     * both are committed together, so the job that asked is the one that runs and no second one is made.
     * Returns the wake so the caller can publish its job.
     */
    synchronized JSONObject confirm(String taskId, String permissionMode, long expectedRevision, boolean always) throws Exception {
        return change(next -> {
            JSONObject wake = wakeIn(next, taskId);
            if (!OPEN_PROPOSAL.contains(wake.getString("state"))) throw new IllegalStateException("EVENT_PROPOSAL_NOT_OPEN");
            JSONObject binding = standing(next, wake);
            if (binding == null || expectedRevision > 0 && binding.getLong("revision") != expectedRevision)
                throw new IllegalStateException("EVENT_BINDING_STALE_REVISION");
            String permission = permissionMode == null || permissionMode.isEmpty() ? binding.getString("permissionMode") : permissionMode;
            if (!PERMISSION_MODES.contains(permission)) throw new IllegalArgumentException("EVENT_PERMISSION_MODE_INVALID");
            if (always) {
                if (binding.optBoolean("once")) throw new IllegalArgumentException("EVENT_WAIT_IMMUTABLE");
                grant(binding, permission, clock.getAsLong());
            } else binding.remove("grantPending");
            wake.remove("snoozeUntil");
            wake.remove("noticePending");
            wake.put("state", "confirmed").put("permissionMode", permission).put("settledAt", clock.getAsLong())
                    .put("executionScope", EventExecutionScope.parse(binding.opt("requestedScope")));
            settle(next, d -> d.getString("taskId").equals(taskId) && d.getString("state").equals("proposed"), "woken", null);
            return new JSONObject(wake.toString());
        });
    }

    /** User-only: this run does not happen. It also answers the question of a new schedule, which asked through this run. */
    synchronized JSONObject decline(String taskId) throws Exception {
        return change(next -> {
            JSONObject wake = wakeIn(next, taskId);
            if (!OPEN_PROPOSAL.contains(wake.getString("state"))) throw new IllegalStateException("EVENT_PROPOSAL_NOT_OPEN");
            JSONObject binding = standing(next, wake);
            if (binding != null) binding.remove("grantPending");
            wake.remove("snoozeUntil");
            wake.remove("noticePending");
            wake.put("state", "declined").put("settledAt", clock.getAsLong());
            settle(next, d -> d.getString("taskId").equals(taskId) && d.getString("state").equals("proposed"), "declined", null);
            return new JSONObject(wake.toString());
        });
    }

    /**
     * User-only: ask again later. The proposal leaves the user's attention until {@code until} (epoch ms,
     * 1 minute to 24 hours ahead), then {@link #resurfaceDue} makes it `proposed` again with a fresh
     * 24-hour answer window. Its events stay reserved for it, so nothing is lost or duplicated meanwhile.
     */
    synchronized JSONObject snooze(String taskId, long until) throws Exception {
        return change(next -> {
            long now = clock.getAsLong();
            JSONObject wake = wakeIn(next, taskId);
            if (!wake.getString("kind").equals("proposal") || !OPEN_PROPOSAL.contains(wake.getString("state")))
                throw new IllegalStateException("EVENT_PROPOSAL_NOT_OPEN");
            if (until < now + MIN_SNOOZE_MS || until > now + MAX_SNOOZE_MS) throw new IllegalArgumentException("EVENT_SNOOZE_OUT_OF_RANGE");
            wake.remove("noticePending");
            wake.put("state", "snoozed").put("snoozeUntil", until).put("snoozedAt", now).put("snoozeCount", wake.optInt("snoozeCount") + 1);
            return new JSONObject(wake.toString());
        });
    }

    /** Snoozed proposals whose time came: they ask the user again. The caller refreshes their jobs and notifies. */
    synchronized List<JSONObject> resurfaceDue() throws Exception {
        long now = clock.getAsLong();
        boolean any = false;
        JSONArray current = state.getJSONArray("wakes");
        for (int i = 0; i < current.length() && !any; i++)
            any = current.getJSONObject(i).getString("state").equals("snoozed") && current.getJSONObject(i).optLong("snoozeUntil") <= now;
        if (!any) return List.of();
        return change(next -> {
            List<JSONObject> due = new ArrayList<>();
            JSONArray wakes = next.getJSONArray("wakes");
            for (int i = 0; i < wakes.length(); i++) {
                JSONObject wake = wakes.getJSONObject(i);
                if (!wake.getString("state").equals("snoozed") || wake.optLong("snoozeUntil") > now) continue;
                wake.put("state", "proposed").put("proposedAt", now).put("resurfacedAt", now).put("lastSnoozeUntil", wake.getLong("snoozeUntil"));
                wake.remove("snoozeUntil");
                due.add(new JSONObject(wake.toString()));
                wake.put("noticePending", true);
            }
            return due;
        });
    }

    synchronized JSONArray proposals(Caller caller) throws Exception {
        JSONArray result = new JSONArray();
        JSONArray wakes = state.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++) {
            JSONObject wake = wakes.getJSONObject(i);
            if (!OPEN_PROPOSAL.contains(wake.getString("state"))) continue;
            if (!caller.isUser() && !wake.getString("threadId").equals(caller.threadId())) continue;
            JSONObject proposal = shown(state, wake);
            proposal.remove("noticePending");
            result.put(proposal);
        }
        return result;
    }

    /** A wake with its events, for the turn the wake started. */
    synchronized JSONObject wake(String taskId) throws Exception {
        JSONObject wake = new JSONObject(wakeIn(state, taskId).toString());
        JSONArray ids = wake.getJSONArray("eventIds"), events = new JSONArray();
        for (int i = 0; i < ids.length(); i++) {
            JSONObject event = event(state, ids.getString(i));
            if (event != null) events.put(event);
        }
        return wake.put("events", events).put("missingEvents", ids.length() - events.length());
    }

    private static JSONObject event(JSONObject from, String id) throws Exception {
        JSONArray events = from.getJSONArray("events");
        for (int i = events.length() - 1; i >= 0; i--) if (events.getJSONObject(i).getString("id").equals(id)) return new JSONObject(events.getJSONObject(i).toString());
        return null;
    }

    // ---------------------------------------------------------------- silent buffer

    /**
     * Buffered events for the next turn of a conversation, oldest first. Events already surfaced for the
     * same task token come again, so a retried task carries the same events. This does not change state.
     */
    synchronized JSONArray bufferForTurn(String thread, String token, int limit) throws Exception {
        requireThread(thread);
        JSONArray result = new JSONArray();
        JSONArray deliveries = state.getJSONArray("deliveries");
        for (int i = 0; i < deliveries.length() && result.length() < limit; i++) {
            JSONObject d = deliveries.getJSONObject(i);
            if (!d.getString("threadId").equals(thread)) continue;
            boolean again = token != null && !token.isEmpty() && d.getString("state").equals("surfaced") && d.getString("token").equals(token);
            if (!d.getString("state").equals("buffered") && !again) continue;
            JSONObject event = event(state, d.getString("eventId"));
            if (event != null) result.put(event.put("deliveryId", d.getLong("id")).put("bindingId", d.getString("bindingId")));
        }
        return result;
    }

    /** Whether this conversation has a binding or retained delivery history (so its context module stays present). */
    synchronized boolean knows(String thread) throws Exception {
        JSONObject bindings = state.getJSONObject("bindings");
        for (Iterator<String> it = bindings.keys(); it.hasNext(); ) if (bindings.getJSONObject(it.next()).getString("threadId").equals(thread)) return true;
        JSONArray deliveries = state.getJSONArray("deliveries");
        for (int i = 0; i < deliveries.length(); i++) if (deliveries.getJSONObject(i).getString("threadId").equals(thread)) return true;
        return false;
    }

    synchronized int bufferedCount(String thread) throws Exception {
        int count = 0;
        JSONArray deliveries = state.getJSONArray("deliveries");
        for (int i = 0; i < deliveries.length(); i++) {
            JSONObject d = deliveries.getJSONObject(i);
            if (d.getString("threadId").equals(thread) && d.getString("state").equals("buffered")) count++;
        }
        return count;
    }

    synchronized void markSurfaced(String thread, JSONArray deliveryIds, String token) throws Exception {
        if (deliveryIds == null || deliveryIds.length() == 0 || token == null || token.isEmpty()) return;
        java.util.HashSet<Long> ids = new java.util.HashSet<>();
        for (int i = 0; i < deliveryIds.length(); i++) ids.add(deliveryIds.getLong(i));
        change(next -> {
            JSONArray deliveries = next.getJSONArray("deliveries");
            long now = clock.getAsLong();
            for (int i = 0; i < deliveries.length(); i++) {
                JSONObject d = deliveries.getJSONObject(i);
                if (d.getString("threadId").equals(thread) && ids.contains(d.getLong("id")) && d.getString("state").equals("buffered"))
                    d.put("state", "surfaced").put("token", token).put("settledAt", now);
            }
            return null;
        });
    }

    /** Read (and optionally clear) a conversation's buffer through a tool or the user surface. */
    synchronized JSONObject readBuffer(Caller caller, String thread, int limit, boolean clear) throws Exception {
        String target = caller.isUser() ? thread : caller.threadId();
        requireThread(target);
        JSONArray events = bufferForTurn(target, null, Math.max(1, Math.min(limit, 100)));
        int remaining = bufferedCount(target) - events.length();
        if (clear && events.length() > 0) {
            java.util.HashSet<Long> ids = new java.util.HashSet<>();
            for (int i = 0; i < events.length(); i++) ids.add(events.getJSONObject(i).getLong("deliveryId"));
            change(next -> settle(next, d -> ids.contains(d.getLong("id")) && d.getString("state").equals("buffered"), "cleared", "read_and_cleared"));
        }
        return new JSONObject().put("threadId", target).put("events", events).put("remaining", remaining).put("cleared", clear ? events.length() : 0);
    }

    synchronized JSONObject clearBuffer(Caller caller, String thread, JSONArray eventIds) throws Exception {
        String target = caller.isUser() ? thread : caller.threadId();
        requireThread(target);
        java.util.HashSet<String> only = null;
        if (eventIds != null && eventIds.length() > 0) {
            only = new java.util.HashSet<>();
            for (int i = 0; i < eventIds.length(); i++) only.add(eventIds.getString(i));
        }
        java.util.HashSet<String> filter = only;
        int cleared = change(next -> settle(next, d -> d.getString("threadId").equals(target) && d.getString("state").equals("buffered")
                && (filter == null || filter.contains(d.getString("eventId"))), "cleared", "cleared"));
        return new JSONObject().put("threadId", target).put("cleared", cleared);
    }

    // ---------------------------------------------------------------- lifecycle

    /** A deleted or archived conversation loses its bindings, buffer and open proposals. */
    synchronized JSONObject purgeThread(String thread) throws Exception {
        requireThread(thread);
        return change(next -> {
            JSONObject bindings = next.getJSONObject("bindings");
            List<String> ids = new ArrayList<>();
            for (Iterator<String> it = bindings.keys(); it.hasNext(); ) {
                String id = it.next();
                if (bindings.getJSONObject(id).getString("threadId").equals(thread)) ids.add(id);
            }
            for (String id : ids) {
                bindings.remove(id);
                revokeWakes(next, id, null, false, clock.getAsLong());
            }
            int dropped = settle(next, d -> d.getString("threadId").equals(thread) && Set.of("pending", "buffered", "proposed").contains(d.getString("state")), "dropped", "thread_removed");
            JSONArray wakes = next.getJSONArray("wakes");
            for (int i = 0; i < wakes.length(); i++) {
                JSONObject wake = wakes.getJSONObject(i);
                if (wake.getString("threadId").equals(thread) && OPEN_PROPOSAL.contains(wake.getString("state"))) {
                    wake.remove("snoozeUntil");
                    wake.remove("noticePending");
                    wake.put("state", "declined").put("reason", "thread_removed");
                }
            }
            return new JSONObject().put("threadId", thread).put("bindingsRemoved", ids.size()).put("droppedDeliveries", dropped);
        });
    }

    /** Drop settled history past retention or capacity. Open deliveries and their events are always kept. */
    private void prune(JSONObject next, long now) throws Exception {
        Set<String> open = Set.of("pending", "buffered", "waking", "proposing", "proposed");
        JSONArray deliveries = next.getJSONArray("deliveries"), keptDeliveries = new JSONArray();
        java.util.HashSet<String> needed = new java.util.HashSet<>();
        for (int i = 0; i < deliveries.length(); i++) {
            JSONObject d = deliveries.getJSONObject(i);
            boolean keep = open.contains(d.getString("state")) || now - d.optLong("settledAt", now) < RETAIN_MS;
            if (keep) { keptDeliveries.put(d); needed.add(d.getString("eventId")); }
        }
        JSONArray wakes = next.getJSONArray("wakes"), keptWakes = new JSONArray();
        for (int i = 0; i < wakes.length(); i++) {
            JSONObject wake = wakes.getJSONObject(i);
            boolean live = LIVE_WAKE.contains(wake.getString("state")) || wake.optBoolean("revocationPending");
            if (live || now - wake.optLong("settledAt", wake.getLong("createdAt")) < RETAIN_MS) {
                keptWakes.put(wake);
                JSONArray ids = wake.getJSONArray("eventIds");
                for (int j = 0; j < ids.length(); j++) needed.add(ids.getString(j));
            }
        }
        JSONArray events = next.getJSONArray("events"), keptEvents = new JSONArray();
        int overflow = Math.max(0, events.length() - MAX_EVENTS);
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.getJSONObject(i);
            boolean required = needed.contains(event.getString("id"));
            if (required || i >= overflow && now - event.getLong("receivedAt") < RETAIN_MS) keptEvents.put(event);
        }
        JSONObject dedupe = next.getJSONObject("dedupe"), keptDedupe = new JSONObject();
        List<String> keys = new ArrayList<>();
        for (Iterator<String> it = dedupe.keys(); it.hasNext(); ) keys.add(it.next());
        keys.sort(Comparator.comparingLong(k -> -dedupe.optJSONObject(k).optLong("at")));
        for (String key : keys.subList(0, Math.min(keys.size(), MAX_DEDUPE)))
            if (now - dedupe.getJSONObject(key).getLong("at") < RETAIN_MS) keptDedupe.put(key, dedupe.get(key));
        next.put("deliveries", keptDeliveries).put("wakes", keptWakes).put("events", keptEvents).put("dedupe", keptDedupe);
    }

    synchronized JSONObject status() throws Exception {
        int pending = 0, buffered = 0, snoozed = 0;
        JSONArray deliveries = state.getJSONArray("deliveries");
        for (int i = 0; i < deliveries.length(); i++) {
            String s = deliveries.getJSONObject(i).getString("state");
            if (s.equals("pending")) pending++;
            if (s.equals("buffered")) buffered++;
        }
        JSONArray wakes = state.getJSONArray("wakes");
        for (int i = 0; i < wakes.length(); i++) if (wakes.getJSONObject(i).getString("state").equals("snoozed")) snoozed++;
        return new JSONObject().put("schema", "taku.events.status/1").put("liveTryOn", liveInvitationStatus()).put("bindings", state.getJSONObject("bindings").length())
                .put("events", state.getJSONArray("events").length()).put("pendingDeliveries", pending).put("bufferedDeliveries", buffered)
                .put("pendingGrants", pendingGrants().length()).put("blockedRuns", blockedRuns().length())
                .put("openProposals", proposals(Caller.user()).length()).put("snoozedProposals", snoozed)
                .put("limits", new JSONObject().put("bindingsPerConversation", MAX_BINDINGS_PER_THREAD).put("bindings", MAX_BINDINGS)
                        .put("payloadBytes", MAX_PAYLOAD_BYTES).put("eventsPerWake", MAX_EVENTS_PER_WAKE).put("bufferedPerConversation", MAX_BUFFERED_PER_THREAD)
                        .put("sourceEventsPerMinute", SOURCE_EVENTS_PER_MINUTE).put("conversationEmitsPerHour", THREAD_EMITS_PER_HOUR)
                        .put("agentWaitWakesPerDay", AGENT_WAIT_WAKES_PER_DAY).put("waitMs", new JSONArray().put(MIN_WAIT_MS).put(MAX_WAIT_MS))
                        .put("debounceMs", MAX_DEBOUNCE_MS).put("immediateCeilingMs", IMMEDIATE_CEILING_MS)
                        .put("batchWindowMs", new JSONArray().put(MIN_BATCH_MS).put(MAX_BATCH_MS)).put("quietWindowMs", new JSONArray().put(MIN_QUIET_MS).put(MAX_QUIET_MS))
                        .put("retentionMs", RETAIN_MS).put("proposalTtlMs", PROPOSAL_TTL_MS).put("cronCatchUpMs", CRON_CATCH_UP_MS)
                        .put("snoozeMs", new JSONArray().put(MIN_SNOOZE_MS).put(MAX_SNOOZE_MS)));
    }

    /** Recent event metadata (newest first) for diagnostics; payloads only when asked. */
    synchronized JSONArray log(int limit, boolean payloads) throws Exception {
        JSONArray events = state.getJSONArray("events"), result = new JSONArray();
        for (int i = events.length() - 1; i >= 0 && result.length() < Math.max(1, Math.min(limit, 200)); i--) {
            JSONObject event = new JSONObject(events.getJSONObject(i).toString());
            if (!payloads) event.remove("payload");
            result.put(event);
        }
        return result;
    }

    /** Test and recovery hook: a deep copy of the committed state. */
    synchronized JSONObject snapshot() throws Exception { return new JSONObject(state.toString()); }
}
