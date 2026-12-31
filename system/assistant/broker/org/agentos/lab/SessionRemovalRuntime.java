package org.agentos.lab;

import java.io.File;
import java.io.IOException;
import java.util.*;
import org.json.*;

/** GUI, content calls and native callers share this removal store and its result semantics. */
final class SessionRemovalRuntime {
    private static volatile SessionRemovals store;

    static synchronized void initialize() throws Exception {
        if (store != null) return;
        DedicatedScreens screens = DedicatedScreensOnDevice.shared();
        SessionRemovals value = new SessionRemovals(new File(TaskBroker.ROOT.getParentFile(), "session-removals"),
                new SessionRemovals.Backend() {
                    public Set<String> family(String root) throws Exception {
                        Set<String> result = screens.removalFamily(root);
                        // Only Codex spawns sub-agents of its own; the other runtimes' conversations must not wait for it.
                        if (RuntimeManager.isCodexThread(root)) {
                            result.addAll(PhoneSubAgents.gone(NativeBridge::askCleanupCodex, root));
                            result.addAll(screens.removalFamily(root));
                        }
                        return result;
                    }
                    public JSONArray resources(Set<String> sessions) throws Exception { return screens.removalResources(sessions); }
                    public SessionRemovals.State state(String root) throws Exception {
                        if (!RuntimeManager.isCodexThread(root)) return RuntimeManager.acpRemovalState(root);
                        SessionRemovals.State result = PhoneSubAgents.removalState(NativeBridge::askCleanupCodex, root);
                        if (result == SessionRemovals.State.ARCHIVED) NativeBridge.threadAvailability(root, "archived");
                        return result;
                    }
                    public void apply(String root, String target) throws Exception {
                        boolean codex = RuntimeManager.isCodexThread(root);
                        if (target.equals("restore")) {
                            if (codex) unarchive(root); else NativeBridge.threadAvailability(root, "current");
                            return;
                        }
                        if (codex) NativeBridge.askCleanupCodex("thread/" + target, new JSONObject().put("threadId", root));
                        NativeBridge.threadAvailability(root, target.equals("delete") ? "deleted" : "archived");
                        ProactiveEvents.purgeShared(root);
                    }
                    public void cancel(String session) throws Exception {
                        screens.removalCancelled(session);
                        // Codex ends a turn along with its conversation; the other runtimes are not told of the removal.
                        RuntimeManager.stopAcpTurn(session);
                        NativeBridge.cancelRemovedSession(session); AgentViews.remove(session);
                    }
                    public void cleanup(JSONObject resource) throws Exception { screens.cleanupRemoval(resource); }
                    public void settled(String root, String target, Set<String> sessions) throws Exception {
                        switch (target) {
                            case "delete": for (String session : sessions) ThreadActivity.forget(session); break;
                            // The list still says what an archived conversation was about; only its place on top goes.
                            case "archive": ThreadActivity.pinToTop(root, false, System.currentTimeMillis()); break;
                            case "restore":
                                NativeBridge.threadAvailability(root, "current");
                                if (RuntimeManager.isCodexThread(root)) AgentViews.saveMetadata(readThread(root));
                                // Listing skips it while this record is pending, so its own row is put back here.
                                else if (AgentViews.restoreAcp(root) == null) throw new IOException("SESSION_RESTORE_UNCONFIRMED");
                                AgentViews.index();
                        }
                    }
                    public void retireChildNotifications(String root, Set<String> sessions, long acceptedAt) throws Exception {
                        SessionRemovals.retireChildTasks(new File(TaskBroker.ROOT, "tasks"), root, sessions, acceptedAt, TaskBroker::write);
                    }
                    public void deleteCalls(String threadId) throws Exception {
                        String reply = TaskBroker.command("/system/bin/content", "call", "--uri",
                                "content://org.agentos.assistant.open-access", "--method", "live/cleanupDeletedThread",
                                "--arg", new JSONObject().put("threadId", threadId).toString());
                        int start = reply.indexOf("result=");
                        if (start < 0 || !new JSONObject(new JSONTokener(reply.substring(start + 7))).optBoolean("ok"))
                            throw new IOException("LIVE_CALL_CLEANUP_FAILED");
                    }
                    public void forget(Set<String> sessions) {
                        screens.forgetRemoved(sessions);
                        // A removed conversation's filled Vault values can no longer reach the model.
                        for (String session : sessions) VaultSecretScrubber.clearTurn(session, "");
                    }
                }, message -> android.util.Log.w("TakuSessionRemovals", message));
        screens.removalFence(value::pending);
        store = value;
    }
    private static JSONObject readThread(String root) throws Exception {
        return NativeBridge.askCleanupCodex("thread/read", new JSONObject().put("threadId", root).put("includeTurns", false)).getJSONObject("thread");
    }
    /** Codex marks a conversation it brings back as just updated; the list keeps the time it was last used. */
    private static void unarchive(String root) throws Exception {
        long updated = ThreadListOrder.seconds(readThread(root), "updatedAt");
        JSONObject back = PhoneSubAgents.unarchive(NativeBridge::askCleanupCodex, root).getJSONObject("thread");
        ThreadActivity.restored(root, updated, ThreadListOrder.seconds(back, "updatedAt"));
    }
    private static SessionRemovals shared() throws Exception {
        SessionRemovals value = store;
        if (value == null) { initialize(); value = store; }
        return value;
    }
    static boolean pending(String session) { SessionRemovals value = store; return value != null && value.pending(session); }
    static JSONObject submit(String root, String target) throws Exception { return shared().submit(root, target); }
    static JSONObject control(JSONObject input) throws Exception {
        String action = input.optString("action", "list");
        if (action.equals("list")) return shared().list();
        if (action.equals("get")) return shared().query(input.getString("threadId"), input.optString("requestId"));
        if (action.equals("submit")) return submit(input.getString("threadId"), input.getString("target"));
        throw new IOException("UNKNOWN_SESSION_REMOVAL_ACTION");
    }
    static void filter(JSONObject result) throws Exception {
        JSONArray source = result.optJSONArray("data"); if (source == null) return;
        JSONArray visible = new JSONArray();
        for (int i = 0; i < source.length(); i++) {
            JSONObject thread = source.getJSONObject(i);
            if (!pending(thread.getString("id"))) visible.put(thread);
        }
        result.put("data", visible);
    }
}
