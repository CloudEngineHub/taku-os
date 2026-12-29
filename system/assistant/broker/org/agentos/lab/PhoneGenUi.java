package org.agentos.lab;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Broker-registered model tool (`genui`) for discovering, reusing, compiling, opening,
 * inspecting, and operating on-device NSH TSX GenUI projects on Home Feed, Panels, and, where the user
 * asks for it, in Chat.
 */
final class PhoneGenUi {
    private static final String OPEN_ACCESS_URI = "content://org.agentos.assistant.open-access";
    /** What Home draws on a pill. The coordinator's {@code GenUiPin} takes the same ones; CardPinTest compares them. */
    static final List<String> PIN_GLYPHS = List.of(
        "bag", "bolt", "book", "bowl", "calendar", "car", "chat", "check", "cloud", "cup", "dumbbell", "heart", "home",
        "list", "lock", "moon", "music", "photo", "pin", "plane", "spark", "sun", "timer", "train", "trophy", "wallet");
    private static final Map<String, String> ACTIVE_TURN_BUILDS = new ConcurrentHashMap<>();

    private PhoneGenUi() {}

    static JSONObject definition() throws Exception {
        JSONObject props = new JSONObject()
            .put("action", new JSONObject()
                .put("type", "string")
                .put("enum", new JSONArray()
                    .put("capabilities")
                    .put("find_projects")
                    .put("get_project")
                    .put("submit_project")
                    .put("list_builds")
                    .put("get_build")
                    .put("cancel_build")
                    .put("open_build")
                    .put("get_view")
                    .put("push_data")
                    .put("dispatch_operation")
                    .put("get_receipt")))
            .put("presentationRef", new JSONObject().put("type", "string").put("maxLength", 200))
            .put("layout", new JSONObject().put("type", "object").put("properties", new JSONObject()
                .put("span", new JSONObject().put("type", "string").put("enum", new JSONArray().put("full").put("half")))
                .put("surface", new JSONObject().put("type", "string").put("enum", new JSONArray().put("card").put("control").put("media")))))
            .put("pin", new JSONObject().put("type", "object").put("properties", new JSONObject()
                .put("label", new JSONObject().put("type", "string").put("maxLength", 24))
                .put("value", new JSONObject().put("type", "string").put("maxLength", 12))
                .put("glyph", new JSONObject().put("type", "string").put("enum", new JSONArray(PIN_GLYPHS)))))
            .put("query", new JSONObject().put("type", "string").put("maxLength", 200))
            .put("cursor", new JSONObject().put("type", "string").put("maxLength", 64))
            .put("projectId", new JSONObject().put("type", "string").put("maxLength", 128))
            .put("projectRevision", new JSONObject().put("type", "integer").put("minimum", 1))
            .put("expectedProjectRevision", new JSONObject().put("type", "integer").put("minimum", 0))
            .put("expectedDataRevision", new JSONObject().put("type", "integer").put("minimum", 0))
            .put("requestId", new JSONObject().put("type", "string").put("maxLength", 128))
            .put("buildId", new JSONObject().put("type", "string").put("maxLength", 128))
            .put("operationId", new JSONObject().put("type", "string").put("maxLength", 128))
            .put("receiptId", new JSONObject().put("type", "string").put("maxLength", 128))
            .put("fallbackText", new JSONObject().put("type", "string").put("maxLength", 4000))
            .put("project", new JSONObject().put("type", "object"))
            .put("derivedFrom", new JSONObject().put("type", "object"))
            .put("params", new JSONObject().put("type", "object"))
            .put("data", new JSONObject().put("type", "object"))
            .put("args", new JSONObject().put("type", "object"));

        return PhoneNativeTools.tool(
            "genui",
            "Discover, reuse, compile on-device, inspect, and interact with global NSH TSX GenUI on the user's Home Feed and Panels. "
                + "Every submit_project names its place in presentationRef, and submitting publishes or updates it there: "
                + "'feed:<slug>' for something to see at a glance and act on soon (a flight today, a delivery, a score, the weather, one number); "
                + "'panel:<slug>' for something the user keeps and comes back to (a tracker, a plan, a dashboard, a calculator), with several parts. "
                + "Use 'chat:<threadId>' only when the user explicitly asks to have it inside the conversation. "
                + "A Feed card also takes layout {span, surface}: full/card is the ordinary card; half/card a square tile for one number; "
                + "control a capsule 64 high for one TakuPill; media has no frame or inset, for a flight, a trip or the sky on a scene, an accent card, or a picture to the edge. "
                + "Say in pin {label, value, glyph} what is left of the card once the user pins it as a pill: a name of a few words ('HND → KIX', '东京预算'), the one value worth it ('18:20'), and the glyph of its subject. "
                + "Do NOT call open_build for these; Taku shows them by itself. "
                + "Before authoring a new NSH TSX project, call find_projects to reuse a matching owner project revision. "
                + "Submit complete snapshots (entry, files, optional assets, purpose, inputContract, operationContract, reusable) or reuse {projectId, projectRevision}.\n"
                + GenUiGuide.RULES,
            props,
            "action");
    }

    static JSONObject execute(JSONObject call) throws Exception {
        JSONObject args = call.optJSONObject("arguments");
        if (args == null) return PhoneNativeTools.failure("INVALID_ARGUMENT");
        String action = args.optString("action", "").trim();
        String threadId = call.optString("threadId", "");
        String turnId = call.optString("turnId", "");
        String defaultRef = (!threadId.isEmpty() && !turnId.isEmpty())
            ? "chat:" + threadId + ":" + turnId
            : "chat:default";

        String method;
        JSONObject payload = new JSONObject();
        String preassignedBuildId = null;
        switch (action) {
            case "capabilities":
                method = "genui/capabilities";
                break;
            case "find_projects":
                method = "genui/projects/find";
                payload.put("presentationRef", args.optString("presentationRef", defaultRef));
                if (args.has("query")) payload.put("query", args.optString("query", ""));
                if (args.has("cursor")) payload.put("cursor", args.optString("cursor", ""));
                break;
            case "get_project":
                method = "genui/projects/get";
                payload.put("projectId", args.optString("projectId", ""));
                payload.put("projectRevision", args.optLong("projectRevision", -1L));
                break;
            case "submit_project":
                // A card goes only where it was asked for; Chat is one of the places and not the one for the rest.
                String place = args.opt("presentationRef") instanceof String given ? given.trim() : "";
                if (place.isEmpty()) {
                    return PhoneNativeTools.failure("INVALID_ARGUMENT: submit_project needs presentationRef, the place of the card: "
                        + "feed:<slug> for the Home Feed or panel:<slug> for Panels; "
                        + "chat:<threadId>:<turnId> only when the user explicitly asks to have it in the conversation");
                }
                method = "genui/builds/submit";
                preassignedBuildId = "bld-" + UUID.randomUUID().toString().substring(0, 12);
                payload.put("buildId", preassignedBuildId);
                payload.put("requestId", args.optString("requestId", UUID.randomUUID().toString()));
                payload.put("presentationRef", place);
                if (!threadId.isEmpty()) payload.put("threadId", threadId);
                if (!turnId.isEmpty()) payload.put("turnId", turnId);
                payload.put("expectedProjectRevision", args.optLong("expectedProjectRevision", 0L));
                if (args.has("project")) payload.put("project", args.getJSONObject("project"));
                if (args.has("derivedFrom")) payload.put("derivedFrom", args.getJSONObject("derivedFrom"));
                if (args.has("params")) payload.put("params", args.getJSONObject("params"));
                if (args.has("fallbackText")) payload.put("fallbackText", args.optString("fallbackText", ""));
                if (args.has("layout")) payload.put("layout", args.opt("layout"));
                if (args.has("pin")) payload.put("pin", args.opt("pin"));
                break;
            case "list_builds":
                method = "genui/builds/list";
                if (args.has("presentationRef")) payload.put("presentationRef", args.optString("presentationRef", ""));
                if (args.has("cursor")) payload.put("cursor", args.optString("cursor", ""));
                break;
            case "get_build":
                method = "genui/builds/get";
                payload.put("buildId", args.optString("buildId", ""));
                break;
            case "cancel_build":
                method = "genui/builds/cancel";
                payload.put("buildId", args.optString("buildId", ""));
                payload.put("requestId", args.optString("requestId", UUID.randomUUID().toString()));
                break;
            case "open_build":
                method = "genui/builds/open";
                payload.put("buildId", args.optString("buildId", ""));
                break;
            case "get_view":
                method = "genui/views/get";
                payload.put("presentationRef", args.optString("presentationRef", defaultRef));
                break;
            case "push_data":
                method = "genui/views/pushData";
                payload.put("presentationRef", args.optString("presentationRef", defaultRef));
                if (args.has("data")) payload.put("data", args.getJSONObject("data"));
                break;
            case "dispatch_operation":
                method = "genui/views/dispatch";
                payload.put("presentationRef", args.optString("presentationRef", defaultRef));
                payload.put("projectRevision", args.optLong("projectRevision", -1L));
                payload.put("requestId", args.optString("requestId", UUID.randomUUID().toString()));
                payload.put("operationId", args.optString("operationId", ""));
                payload.put("args", args.optJSONObject("args") != null ? args.optJSONObject("args") : new JSONObject());
                if (args.has("expectedDataRevision")) {
                    payload.put("expectedDataRevision", args.optLong("expectedDataRevision", 0L));
                }
                break;
            case "get_receipt":
                method = "genui/views/receipts/get";
                payload.put("receiptId", args.optString("receiptId", ""));
                break;
            default:
                return PhoneNativeTools.failure("UNKNOWN_ACTION");
        }

        if ("submit_project".equals(action) && preassignedBuildId != null && !turnId.isEmpty()) {
            ACTIVE_TURN_BUILDS.put(turnId, preassignedBuildId);
        }
        JSONObject env;
        try {
            env = callOpenAccess(method, payload);
        } catch (IOException err) {
            if (preassignedBuildId != null && !turnId.isEmpty()) {
                ACTIVE_TURN_BUILDS.remove(turnId, preassignedBuildId);
            }
            throw err;
        }
        if ("submit_project".equals(action) && env.optBoolean("ok", false)) {
            JSONObject res = env.optJSONObject("result");
            if (res != null && !turnId.isEmpty()) {
                String bId = res.optString("buildId", "");
                if (!bId.isEmpty()) ACTIVE_TURN_BUILDS.put(turnId, bId);
            }
        }
        return env.optBoolean("ok", false)
            ? PhoneNativeTools.text(env.toString())
            : PhoneNativeTools.failure(env.toString());
    }

    /**
     * {@link ConnectorFeed.Projects} on the phone: compiles or reuses a project for an automatic
     * reminders card, without publishing it. The Feed agent's read-only conversation cannot call the
     * {@code genui} tool; its card goes to the Home Feed only from {@link ConnectorFeed}, with the
     * card's own checks, times and actions.
     */
    static JSONObject build(String presentationRef, JSONObject project) throws Exception {
        JSONObject build = result(callOpenAccess("genui/builds/submit", cardBuild(presentationRef, project)));
        if (!build.optString("state").equals("compiled")) {
            JSONObject diagnostics = build.optJSONObject("diagnostics");
            throw new ConnectorFeed.Refused(diagnostics == null ? "COMPILE_FAILED" : diagnostics.optString("code", "COMPILE_FAILED"),
                diagnostics == null ? "the build ended as " + build.optString("state") : diagnostics.optString("message"));
        }
        return build;
    }

    /** The coordinator keeps no presentation of these cards, so there is never an earlier revision to replace. */
    static JSONObject cardBuild(String presentationRef, JSONObject project) throws Exception {
        return new JSONObject().put("requestId", UUID.randomUUID().toString()).put("presentationRef", presentationRef)
            .put("skipAutoPublish", true).put("expectedProjectRevision", 0L).put("project", project);
    }

    private static JSONObject result(JSONObject envelope) throws Exception {
        if (!envelope.optBoolean("ok", false))
            throw new ConnectorFeed.Refused(envelope.optString("code", "GENUI_FAILED"), envelope.optString("message", "the project compiler refused the request"));
        return envelope.getJSONObject("result");
    }

    static void clearTurnBuild(String turnId) {
        if (turnId != null && !turnId.isEmpty()) ACTIVE_TURN_BUILDS.remove(turnId);
    }

    static void cancelTurnBuild(String turnId) {
        if (turnId == null || turnId.isEmpty()) return;
        String buildId = ACTIVE_TURN_BUILDS.remove(turnId);
        if (buildId == null) return;
        try {
            callOpenAccess("genui/builds/cancel", new JSONObject()
                .put("buildId", buildId)
                .put("requestId", "cancel-" + turnId));
        } catch (Exception ignored) {}
    }

    private static JSONObject callOpenAccess(String method, JSONObject payload) throws IOException {
        Process proc = new ProcessBuilder(
            "/system/bin/content", "call",
            "--uri", OPEN_ACCESS_URI,
            "--method", method,
            "--arg", payload.toString()
        ).redirectErrorStream(true).start();
        byte[] raw = proc.getInputStream().readAllBytes();
        try {
            proc.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("INTERRUPTED");
        }
        String text = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
        int idx = text.indexOf("result=");
        if (idx < 0) {
            throw new IOException("GENUI_COORDINATOR_UNAVAILABLE");
        }
        String json = text.substring(idx + 7).trim();
        if (json.endsWith("}]")) json = json.substring(0, json.length() - 2);
        try {
            return new JSONObject(json);
        } catch (Exception e) {
            throw new IOException("GENUI_INVALID_RESPONSE");
        }
    }
}
