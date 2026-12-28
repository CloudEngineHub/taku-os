package org.agentos.lab;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONObject;

/** The real Broker's ChatGPT sign-in against a runtime that is signed out, on a phone whose proxy comes and goes. */
public final class CodexSignInTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    /** The app-server: a device code only works through a listening proxy, a browser sign-in is refused. */
    private static void runtime() throws Exception {
        String proxy = System.getenv("TAKU_NETWORK_PROXY");
        try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = input.readLine()) != null) {
                JSONObject request = new JSONObject(line);
                if (!request.has("id")) continue;
                JSONObject reply = new JSONObject().put("id", request.getInt("id")), result = new JSONObject();
                String method = request.optString("method");
                if (method.equals("account/read")) result.put("account", JSONObject.NULL);
                if (method.equals("test/proxy")) result.put("proxy", proxy);
                if (method.equals("account/login/start") && request.getJSONObject("params").getString("type").equals("chatgpt"))
                    reply.put("error", new JSONObject().put("code", -32603).put("message", "failed to start login server"));
                else if (method.equals("account/login/start") && !listening(proxy))
                    reply.put("error", new JSONObject().put("code", -32603).put("message", "failed to request device code: "
                            + "error sending request for url (https://auth.openai.com/api/accounts/deviceauth/usercode)"));
                else reply.put("result", result.put("type", "chatgptDeviceCode").put("loginId", "login-1")
                        .put("verificationUrl", "https://auth.openai.com/codex/device").put("userCode", "ABCD-EFGH"));
                System.out.println(reply);
                System.out.flush();
            }
        }
    }

    private static boolean listening(String proxy) {
        if (proxy.isEmpty()) return false;
        try (Socket probe = new Socket("127.0.0.1", URI.create(proxy).getPort())) { return true; }
        catch (java.io.IOException refused) { return false; }
    }

    private static JSONObject account() throws Exception { return new JSONObject(AgentAccount.snapshot()); }

    private static void refused(String type, String reason) throws Exception {
        try { CodexAppServer.login(type); }
        catch (java.io.IOException expected) {
            check(!expected.getMessage().contains("auth.openai.com"), "The runtime's URL stays in the broker");
            check(account().getString("phase").equals("failed") && account().getString("failure").equals(reason),
                    "Expected " + reason + ": " + account());
            return;
        }
        throw new AssertionError("The sign-in should not have started");
    }

    private static void signsIn() throws Exception {
        CodexAppServer.login("chatgptDeviceCode");
        check(account().getString("phase").equals("pending") && account().getString("code").equals("ABCD-EFGH")
                && account().getString("failure").isEmpty(), "A retry leaves nothing of the failure: " + account());
    }

    private static String proxy() throws Exception {
        return CodexAppServer.shared.call("test/proxy", new JSONObject()).getString("proxy");
    }

    private static ServerSocket listen(int port) throws Exception {
        return new ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"));
    }

    /** One idle broker tick once the periodic route check is due. */
    private static void dueTick() throws Exception {
        CodexAppServer.shared.routeCheckDue = System.nanoTime();
        CodexAppServer.tick();
    }

    /** A tick while the periodic check is still far off, so only the end of work can bring it forward. */
    private static void tickBetweenChecks() throws Exception {
        CodexAppServer.shared.routeCheckDue = System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(1);
        CodexAppServer.tick();
    }

    /** The user switches FlClash on or off and retries at once, before any background check. */
    private static void anImmediateRetryUsesTheNewRoute(int port) throws Exception {
        CodexAppServer direct = CodexAppServer.shared;
        try (ServerSocket started = listen(port)) {
            signsIn();
            check(CodexAppServer.shared != direct, "The runtime with the old route is replaced");
            check(proxy().equals("http://127.0.0.1:" + port), "The retry goes through the proxy that now listens");
            AgentAccount.cancelled();
        }
        CodexAppServer proxied = CodexAppServer.shared;
        refused("chatgptDeviceCode", "network");
        check(CodexAppServer.shared != proxied && proxy().isEmpty(), "Without FlClash the retry is direct again");
    }

    /** Work in progress keeps its runtime; the next tick after it ends replaces it, not one five seconds later. */
    private static void workInProgressKeepsItsRuntime(int port) throws Exception {
        CodexAppServer direct = CodexAppServer.shared;
        try (ServerSocket started = listen(port)) {
            ModelConnection.running = true;
            dueTick();
            refused("chatgptDeviceCode", "network");
            check(CodexAppServer.shared == direct, "Neither a tick nor a sign-in interrupts running work");
            tickBetweenChecks();
            ModelConnection.running = false;
            CodexAppServer.tick();
            check(CodexAppServer.shared == null, "The old route goes as soon as the work ends");

            signsIn();
        }
        CodexAppServer pending = CodexAppServer.shared;
        dueTick();
        tickBetweenChecks();
        check(CodexAppServer.shared == pending, "A sign-in waiting for approval keeps its runtime");
        AgentAccount.cancelled();
        CodexAppServer.tick();
        check(CodexAppServer.shared == null, "The old route goes as soon as the sign-in ends");
    }

    /** A turn the broker accepted is work in progress before the runtime says turn/started. */
    private static void anAcceptedTurnKeepsItsRuntime(int port) throws Exception {
        CodexAppServer direct = CodexAppServer.shared;
        String thread = "00000000-0000-4000-8000-000000000001";
        try (ServerSocket started = listen(port)) {
            WorkspaceAdmissions.Ticket turn = NativeBridge.admissions.queue("turn/start", thread);
            dueTick();
            check(CodexAppServer.shared == direct, "A queued turn keeps its runtime");
            NativeBridge.admissions.beforeSend(9001, turn);
            dueTick();
            check(CodexAppServer.shared == direct, "A sent turn keeps its runtime");
            NativeBridge.admissions.response(9001, true);
            dueTick();
            tickBetweenChecks();
            check(CodexAppServer.shared == direct, "An answered turn keeps its runtime until it starts");
            NativeBridge.admissions.turnStarted(thread);
            CodexAppServer.tick();
            check(CodexAppServer.shared == null, "Nothing else holds the old route");

            NativeBridge.Call abandoned = new NativeBridge.Call("turn/start", new JSONObject().put("threadId", thread));
            check(NativeBridge.enqueue(abandoned), "The turn is queued");
            timesOut(abandoned);
            CodexAppServer.tick();
            check(!NativeBridge.admissions.active(), "A turn whose caller gave up does not hold the runtime");
            check(!abandoned.nativeSent && CodexAppServer.shared == null, "Nor does it run late");
            try {
                abandoned.dispatchParams();
                throw new AssertionError("A turn given up while it was prepared must not be sent");
            } catch (java.util.concurrent.CancellationException expected) { checks++; }

            NativeBridge.Call sent = new NativeBridge.Call("turn/steer", new JSONObject().put("threadId", thread));
            sent.claimDispatch();
            timesOut(sent);
            check(!sent.result.isDone(), "A request already on its way to the runtime can still be accepted");
        }
    }

    private static void timesOut(NativeBridge.Call call) throws Exception {
        try { NativeBridge.await(call, 1, java.util.concurrent.TimeUnit.MILLISECONDS); }
        catch (java.util.concurrent.TimeoutException expected) { checks++; return; }
        throw new AssertionError("Nothing answered this call");
    }

    /** Runs one queued task, as the broker's loop does: no tick before the next one. */
    private static void runTask(Path tasks, String id) throws Exception {
        File directory = Files.createDirectory(tasks.resolve(id)).toFile();
        CodexAppServer.run(directory, new JSONObject().put("id", id).put("prompt", "queued"));
        check(TaskBroker.read(new File(directory, "done")).equals("needs_user"), "The signed-out task ends");
    }

    /** FlClash starts while a batch of queued tasks runs: the next task of the batch uses it. */
    private static void aQueuedBatchFollowsTheRoute(Path tasks, int port) throws Exception {
        runTask(tasks, "1");
        check(proxy().isEmpty(), "The batch starts direct");
        try (ServerSocket started = listen(port)) {
            runTask(tasks, "2");
            check(proxy().equals("http://127.0.0.1:" + port), "The next task goes through the proxy that now listens");
        }
        CodexAppServer proxied = CodexAppServer.shared;
        String fresh = "00000000-0000-4000-8000-000000000002";
        proxied.rememberNativeThread(new JSONObject().put("thread", new JSONObject().put("id", fresh)));
        runTask(tasks, "3");
        check(CodexAppServer.shared == proxied, "A conversation without a message yet is not lost to a route change");
        proxied.nativeTurnStarted(fresh);
        runTask(tasks, "4");
        check(CodexAppServer.shared != proxied && proxy().isEmpty(), "Once it has started, the route is followed again");
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("runtime")) { runtime(); return; }
        ModelConnection.runtime = CodexSignInTest.class.getName();
        Path directory = Files.createTempDirectory("codex-sign-in");
        Path setting = directory.resolve("network-proxy"), marker = directory.resolve("network-proxy.auto");
        Path tasks = Files.createDirectory(directory.resolve("tasks"));
        int port;
        try (ServerSocket flClash = listen(0)) { port = flClash.getLocalPort(); }
        Files.writeString(setting, "http://127.0.0.1:" + port + "\n");
        Files.createFile(marker);
        CodexAppServer.network = new PhoneNetwork(setting.toFile(), port);
        try {
            refused("chatgptDeviceCode", "network");
            CodexAppServer direct = CodexAppServer.shared;
            check(proxy().isEmpty(), "An automatic proxy nobody listens on is not handed to the runtime");
            refused("chatgpt", "unavailable");
            dueTick();
            check(CodexAppServer.shared == direct, "An unchanged route keeps the runtime");

            anImmediateRetryUsesTheNewRoute(port);
            workInProgressKeepsItsRuntime(port);
            refused("chatgptDeviceCode", "network");
            anAcceptedTurnKeepsItsRuntime(port);
            aQueuedBatchFollowsTheRoute(tasks, port);

            Files.delete(marker);
            refused("chatgptDeviceCode", "network");
            check(proxy().equals("http://127.0.0.1:" + port), "A proxy the user set is used, and reported, even when unreachable");
        } finally {
            if (CodexAppServer.shared != null) CodexAppServer.shared.close();
            CodexAppServer.shared = null;
            CodexAppServer.network = PhoneNetwork.SYSTEM;
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
        System.out.println("CodexSignInTest passed " + checks + " checks");
    }
}
