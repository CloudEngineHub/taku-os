package org.agentos.lab;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** The real Broker's ChatGPT sign-in against a runtime that is signed out, on a phone whose proxy comes and goes. */
public final class CodexSignInTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    /** The app-server: a device code only works through a proxy, a browser sign-in is refused. */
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
                else if (method.equals("account/login/start") && proxy.isEmpty())
                    reply.put("error", new JSONObject().put("code", -32603).put("message", "failed to request device code: "
                            + "error sending request for url (https://auth.openai.com/api/accounts/deviceauth/usercode)"));
                else reply.put("result", result.put("type", "chatgptDeviceCode").put("loginId", "login-1")
                        .put("verificationUrl", "https://auth.openai.com/codex/device").put("userCode", "ABCD-EFGH"));
                System.out.println(reply);
                System.out.flush();
            }
        }
    }

    private static JSONObject account() throws Exception { return new JSONObject(AgentAccount.snapshot()); }

    private static void refused(CodexAppServer server, String type) throws Exception {
        try { server.login(type); }
        catch (java.io.IOException expected) {
            check(!expected.getMessage().contains("auth.openai.com"), "The runtime's URL stays in the broker");
            return;
        }
        throw new AssertionError("The sign-in should not have started");
    }

    /** One idle broker tick once the route check is due. */
    private static void tick() throws Exception {
        CodexAppServer.shared.routeCheckedAt = System.nanoTime() - TimeUnit.MINUTES.toNanos(1);
        CodexAppServer.tick();
    }

    private static CodexAppServer start() throws Exception {
        return CodexAppServer.shared = new CodexAppServer(new File("/dev/null"), event -> {});
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("runtime")) { runtime(); return; }
        ModelConnection.runtime = CodexSignInTest.class.getName();
        Path directory = Files.createTempDirectory("codex-sign-in");
        Path setting = directory.resolve("network-proxy"), marker = directory.resolve("network-proxy.auto");
        ServerSocket flClash = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        int port = flClash.getLocalPort();
        flClash.close();
        Files.writeString(setting, "http://127.0.0.1:" + port + "\n");
        Files.createFile(marker);
        CodexAppServer.network = new PhoneNetwork(setting.toFile(), port);
        try {
            CodexAppServer direct = start();
            check(direct.call("test/proxy", new JSONObject()).getString("proxy").isEmpty(),
                    "An automatic proxy nobody listens on is not handed to the runtime");
            refused(direct, "chatgptDeviceCode");
            check(account().getString("phase").equals("failed") && account().getString("failure").equals("network"),
                    "An unreachable service is a network failure: " + account());
            refused(direct, "chatgpt");
            check(account().getString("failure").equals("unavailable"), "Any other refusal is not blamed on the network");
            tick();
            check(CodexAppServer.shared == direct, "An unchanged route keeps the runtime");

            try (ServerSocket started = new ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))) {
                ModelConnection.busy = true;
                tick();
                check(CodexAppServer.shared == direct, "A route change never interrupts running work");
                ModelConnection.busy = false;
                tick();
                check(CodexAppServer.shared == null, "The idle runtime with the old route is retired");
                CodexAppServer proxied = start();
                check(proxied.call("test/proxy", new JSONObject()).getString("proxy").equals("http://127.0.0.1:" + port),
                        "The next runtime uses the proxy that now listens");
                proxied.login("chatgptDeviceCode");
                check(account().getString("phase").equals("pending") && account().getString("code").equals("ABCD-EFGH")
                        && account().getString("failure").isEmpty(), "A retry leaves nothing of the failure: " + account());
            }
            CodexAppServer pending = CodexAppServer.shared;
            tick();
            check(CodexAppServer.shared == pending, "A sign-in waiting for approval keeps its runtime");
            AgentAccount.cancelled();
            tick();
            check(CodexAppServer.shared == null, "Once it ends, the stale route goes");
        } finally {
            if (CodexAppServer.shared != null) CodexAppServer.shared.close();
            CodexAppServer.shared = null;
            CodexAppServer.network = PhoneNetwork.SYSTEM;
            Files.deleteIfExists(marker);
            Files.deleteIfExists(setting);
            Files.deleteIfExists(directory);
        }
        System.out.println("CodexSignInTest passed " + checks + " checks");
    }
}
