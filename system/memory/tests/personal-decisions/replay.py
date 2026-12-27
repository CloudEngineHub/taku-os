"""Offline Android integration test. Run with DecisionDriver on a disposable AVD."""
import datetime
import json
import shlex
import subprocess
import sys
import time
import uuid

serial = sys.argv[1]
source = "com.example.takudecisions"
memory = "memory.open-access"
assistant = "assistant.open-access"


def shell(*args):
    return subprocess.check_output(["adb", "-s", serial, "shell", shlex.join(args)], text=True).strip()


def call(authority, method, params=None, *, denied=None):
    response = shell("content", "call", "--uri", "content://org.agentos." + authority,
                     "--method", method, "--arg", json.dumps(params or {}, separators=(",", ":")))
    data = json.JSONDecoder().raw_decode(response.split("result=", 1)[1])[0]
    if denied:
        assert not data["ok"] and data["message"] == denied, data
        return
    assert data["ok"], data
    return data["result"]


def post(message):
    return shell("am", "broadcast", "-n", source + "/.Post", "--es", "text", message)


def status():
    return call(assistant, "decisions/status")


def select(preset, limit):
    before = status()
    request = dict(revision=before["revision"], preset=preset, dailyLimit=limit,
                   source=source, runtime="codex", allowModel=True)
    if preset != "off":
        live = call(assistant, "decisions/route")
        assert live["state"] == "ready" and live["runtime"] == "codex", live
        request["routeVersion"] = live["routeVersion"]
    updated = call(assistant, "decisions/policy", request)
    assert updated == call(memory, "decisions/status")
    return updated


def wait_for(state):
    deadline = time.monotonic() + 22
    while time.monotonic() < deadline:
        entries = call(assistant, "decisions/list")["items"]
        if len(entries) == 1 and entries[0]["state"] == state:
            return entries[0]
        time.sleep(.25)
    raise AssertionError((state, entries))


def save(body, start, end):
    day = datetime.date.fromisoformat(shell("date", "-u", "+%F")) + datetime.timedelta(days=2)
    plan = dict(start=f"{day}T{start}", end=f"{day}T{end}", zone="UTC")
    return call("memory", "remember", dict(thread="p2-fixture", turn=str(uuid.uuid4()),
                                          speaker="user", text=body, quote=body, allowUse=True, schedule=plan))


def revoke(plan):
    call(memory, "explicitManage", dict(id=plan["id"], revision=plan["revision"],
                                       action="use", allowUse=False))


def replay():
    assert serial.startswith("emulator-") and shell("getprop", "ro.hardware") == "ranchu"
    assert shell("id", "-u") == "0" and shell("settings", "get", "global", "airplane_mode_on") == "1"
    assert "DENIED_16" in post("boundary")
    initial = status()
    assert initial["preset"] in ("legacy", "off") and not initial["source"]
    assert initial["notificationAccess"] and initial["homeSupported"]
    assert call(assistant,"decisions/preview") == {"example": True,"overlapMinutes":30}
    assert call(assistant,"decisions/subscriptions",dict(source=source))["possibleSubscriptions"] == 0
    used = initial["used"]
    assert used < 95
    limit = used + 6
    plans = []
    try:
        live = call(assistant, "decisions/route")
        assert live["state"] == "ready" and live["runtime"] == "codex", live
        assert live == call(memory, "decisions/route", dict(probe=False))

        def denied_policy(runtime, version, reason):
            request = dict(revision=status()["revision"], preset="review", source=source, dailyLimit=limit,
                           runtime=runtime, routeVersion=version, allowModel=True)
            for authority in (memory, assistant):
                call(authority, "decisions/policy", request, denied=reason)

        denied_policy("acp:unregistered", live["routeVersion"], "runtime_changed")
        denied_policy("codex", "stale-version", "RUNTIME_CHANGED")
        assert live["provider"] != "magpie", live
        try:
            call(memory, "configure", dict(organizeModel="system"))
            denied_policy("codex", live["routeVersion"], "model_route")
        finally:
            call(memory, "configure", dict(organizeModel=initial["organizeModel"]))
        print("PASS exact runtime_changed, RUNTIME_CHANGED and model_route errors on both providers")
        select("review", limit)
        call(assistant, "decisions/policy", dict(revision=initial["revision"], preset="off"),
             denied="POLICY_CHANGED")
        call(assistant, "decisions/policy", dict(revision=status()["revision"], preset="home", source=source,
             dailyLimit=limit, runtime="codex", allowModel=False), denied="MODEL_CONSENT_REQUIRED")
        post("Synthetic no confirmed plans")
        assert not wait_for("no_plan")["modelClaimed"] and status()["used"] == used
        print("PASS both providers, ordinary app denied, stale revision, missing consent and no plan")
        plans.append(save("Synthetic review", "19:00", "20:00"))
        plans.append(save("Synthetic second appointment", "19:45", "20:15"))
        plans.append(save("Synthetic adjacent", "20:30", "21:00"))
        post("Synthetic receipt delivered at 14:20")
        skipped = wait_for("not_candidate")
        assert not skipped["modelClaimed"] and status()["used"] == used
        print("PASS ordinary timestamped notification stays local without a debit")
        event = "Synthetic invitation 19:30 to 20:30"
        post(event)
        first = wait_for("conflict")
        assert first["matchCount"] == 2 and first["channel"] == "review"
        assert not call(memory, "invitationHome")["cards"]
        ref = dict(invitationId=first["invitationId"], revision=first["revision"])
        detail = call(assistant, "decisions/explain", ref)
        assert "Synthetic" not in json.dumps(detail)
        handle = detail["evidence"][0]
        action = dict(action="detail", decisionId=handle["decisionId"],
                      decisionRevision=handle["decisionRevision"])
        assert call(assistant, "decisions/action", action)["overlapMinutes"] == 45
        post(event)
        time.sleep(1)
        assert wait_for("conflict")["revision"] == first["revision"] and status()["used"] == used+1
        print("PASS review only, event retrieval, adjacency, 45-minute union and single claim")
        select("review", limit+1)
        assert wait_for("conflict")["invitationId"] == first["invitationId"]
        select("off", limit)
        post(event)
        time.sleep(.5)
        select("home", limit)
        post(event)
        time.sleep(1)
        assert not call(assistant, "decisions/list")["items"] and status()["used"] == used+1
        call(assistant, "decisions/explain", ref, denied="DECISION_UNAVAILABLE")
        post("Synthetic new invitation 19:30 to 20:30")
        assert wait_for("conflict")["channel"] == "home_eligible"
        assert len(call(memory, "invitationHome")["cards"]) == 1
        # Revocation makes the plan private, so this caller can no longer manage it.
        revoke(plans.pop(1))
        assert wait_for("conflict")["matchCount"] == 1
        assert len(call(memory, "invitationHome")["cards"]) == 1
        post("Synthetic later 21:00 to 22:00")
        assert wait_for("no_overlap")["matchCount"] == 0
        assert not call(memory, "invitationHome")["cards"]
        print("PASS cutover, one Home card, partial withdrawal and changed time")
        post("Synthetic start only invitation at 19:30?")
        point = wait_for("conflict")
        assert point["startOnly"] and point["matchCount"] == 1 and point["channel"] == "home_eligible"
        evidence = call(assistant, "decisions/explain", dict(invitationId=point["invitationId"],
                        revision=point["revision"]))["evidence"][0]
        assert evidence["startOnly"] and "overlapMinutes" not in evidence
        action = dict(action="detail", decisionId=evidence["decisionId"], decisionRevision=evidence["decisionRevision"])
        hit = call(assistant, "decisions/action", action)
        assert hit["startOnly"] and "overlapMinutes" not in hit and "end" not in hit["invitation"]
        assert "overlapEnd" not in hit["conflict"] and "19:30" in hit["draft"] and "20:30" not in hit["draft"]
        card = call(memory, "invitationHome")["cards"][0]
        assert card["expiresAt"] == hit["conflict"]["invitationStart"] and "19:30" in card["summary"]
        post("Synthetic receipt delivered at 14:30")
        assert not wait_for("not_candidate")["modelClaimed"] and not call(memory, "invitationHome")["cards"]
        assert call(assistant, "decisions/action", action)["state"] == "unavailable"
        post("Synthetic earlier start only invitation at 18:30?")
        unknown = wait_for("ambiguous")
        assert unknown["startOnly"] and not unknown["matchCount"] and not call(memory, "invitationHome")["cards"]
        print("PASS start-only evidence, draft, expiry, local replacement and unknown later overlap")
        assert select("review", used+5)["state"] == "quota"
        post("Synthetic budget check invitation at 19:30?")
        assert not wait_for("quota")["modelClaimed"] and status()["used"] == used+5
        select("review", limit)
        if len(sys.argv) > 2:
            directory = sys.argv[2]
            assert directory.startswith("/data/local/tmp/personal-decision-")
            shell("touch", directory+"/hold")
            try:
                post("Synthetic waiting for dispatch invitation at 19:30?")
                deadline = time.monotonic()+12
                while "waiting" not in shell("ls", directory).split():
                    assert time.monotonic() < deadline
                    time.sleep(.1)
                assert status()["used"] == used+5
                select("off", limit)
            finally:
                shell("rm", "-f", directory+"/hold")
            time.sleep(.6)
            assert status()["used"] == used+5 and not call(assistant, "decisions/list")["items"]
            print("PASS revoked before native write, no plaintext or debit")
            select("review", limit)
        post("Synthetic delayed check invitation at 19:30?")
        deadline = time.monotonic()+12
        while status()["used"] != limit:
            assert time.monotonic() < deadline
        select("off", limit)
        time.sleep(4)
        assert not call(assistant, "decisions/list")["items"] and not call(memory, "invitationHome")["cards"]
        assert status()["used"] == limit
        print("PASS quota before claim and revocation during an in-flight response")
    finally:
        post("remove")
        if status()["preset"] != "off":
            select("off", initial["dailyLimit"])
        for plan in plans:
            call(memory, "explicitManage", dict(id=plan["id"], revision=plan["revision"], action="forget"))


if __name__ == "__main__":
    replay()
