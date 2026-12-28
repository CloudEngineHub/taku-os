package org.agentos.lab;

import org.json.JSONObject;

/** Protocol guards only: synthetic native events, never an OAuth or model acceptance claim. */
public final class AccountStateTest {
    private static JSONObject view() throws Exception {
        return new JSONObject(AgentAccount.snapshot());
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError("Account invariant failed");
    }

    /** The failure shown after a pending device-code sign-in completes with the runtime's [error]. */
    private static String ended(String error) throws Exception {
        AgentAccount.starting();
        AgentAccount.started(new JSONObject().put("type", "chatgptDeviceCode").put("loginId", error)
                .put("verificationUrl", "https://auth.openai.com/codex/device").put("userCode", "TEST-ONLY"));
        AgentAccount.event(new JSONObject().put("method", "account/login/completed").put("params",
                new JSONObject().put("loginId", error).put("success", false).put("error", error)));
        check(view().getString("phase").equals("failed") && view().getString("code").isEmpty());
        return view().getString("failure");
    }

    public static void main(String[] args) throws Exception {
        AgentAccount.read(new JSONObject().put("account", JSONObject.NULL));
        AgentAccount.starting();
        AgentAccount.event(
                new JSONObject()
                        .put("method", "account/login/completed")
                        .put(
                                "params",
                                new JSONObject()
                                        .put("loginId", "protocol-only-1")
                                        .put("success", true)));
        AgentAccount.started(
                new JSONObject()
                        .put("type", "chatgptDeviceCode")
                        .put("loginId", "protocol-only-1")
                        .put("verificationUrl", "https://auth.openai.com/codex/device")
                        .put("userCode", "TEST-ONLY"));
        check(!view().getBoolean("connected"));
        check(view().getString("phase").equals("verifying"));
        check(view().getString("code").isEmpty() && view().getString("url").isEmpty());
        AgentAccount.read(
                new JSONObject()
                        .put(
                                "account",
                                new JSONObject().put("type", "chatgpt").put("planType", "free")));
        check(view().getBoolean("connected"));
        AgentAccount.read(new JSONObject().put("account", JSONObject.NULL));
        AgentAccount.starting();
        AgentAccount.started(
                new JSONObject()
                        .put("type", "chatgptDeviceCode")
                        .put("loginId", "protocol-only-2")
                        .put("verificationUrl", "https://auth.openai.com/codex/device")
                        .put("userCode", "TEST-ONLY"));
        AgentAccount.event(
                new JSONObject()
                        .put("method", "account/login/completed")
                        .put(
                                "params",
                                new JSONObject().put("loginId", "unrelated").put("success", true)));
        check(!view().getBoolean("connected") && view().getString("phase").equals("pending"));
        AgentAccount.cancelled();
        check(view().getString("code").isEmpty() && view().getString("url").isEmpty());
        AgentAccount.failed("failed to request device code: device code request failed with status 403 Forbidden");
        check(!view().getBoolean("connected") && view().getString("phase").equals("failed"));
        check(view().getString("failure").equals("unavailable"));

        // A request that got no answer is a network failure, at the start and after a code was shown.
        String unreachable = "error sending request for url (https://auth.openai.com/oauth/token)";
        for (String detail : new String[] {"failed to request device code: " + unreachable,
                "Assistant connection timed out: account/login/start"}) {
            AgentAccount.starting();
            check(view().getString("failure").isEmpty());
            AgentAccount.failed(detail);
            check(view().getString("failure").equals("network"));
            check(!view().toString().contains("oauth/token"));
        }
        check(ended("Token exchange failed: " + unreachable).equals("network"));
        check(ended("device auth timed out after 15 minutes").equals("expired"));
        check(ended("device auth failed with status 400 Bad Request").equals("expired"));
        AgentAccount.cancelled();
        check(view().getString("failure").isEmpty());
        System.out.println(
                "PASS: protocol-only account event race, native-read authority, cancellation and"
                    + " secret clearing. No real login simulated.");
    }
}
