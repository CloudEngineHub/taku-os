package org.agentos.lab;

import android.content.ContentResolver;
import android.content.Context;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.agentos.assistant.GenUiCardComposer;
import org.agentos.assistant.GenUiCoordinator;
import org.agentos.assistant.NativeClient;
import org.agentos.genui.GenUiToolchain;
import org.json.JSONArray;
import org.json.JSONObject;

/** The Agent designs the body of a system service's card, within what the ledger allows it to cost. */
public final class ComposedCardsTest {
    private static final String OWNER = "u0", CARD = "memory.nudge.8", REF = "feed:" + CARD, GOOD = "mount(App);";
    private static final long START = 1_800_000_000_000L, DAY = 86_400_000L, SECOND = 1_000L;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** The compiler refuses a source that says so. */
    private static final class Compiler extends ContentResolver {
        String busy = "";
        String home = "{}", views = "{\"ok\":true,\"result\":{\"views\":[]}}";
        JSONObject pruned;
        int asked;
        /** When set, a compilation says it has begun and waits to go on. */
        CountDownLatch begun, goOn;

        @Override public String answer(String authority, String method, String argument) {
            if (method.equals("feed/projects")) return home;
            if (method.equals("view/list")) return views;
            if (method.equals("pruneArtifacts")) pruned = new JSONObject(argument);
            if (!method.equals("bundle")) return new JSONObject().put("ok", true).put("result", new JSONObject()).toString();
            asked++;
            if (begun != null) {
                begun.countDown();
                try {
                    goOn.await();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
            String code = busy.isEmpty() ? argument.contains("BROKEN") ? "COMPILE_FAILED" : "" : busy;
            if (!code.isEmpty()) return GenUiToolchain.INSTANCE.stamp(new JSONObject().put("ok", false).put("code", code).put("message", "line 3: BROKEN")).toString();
            return new JSONObject().put("ok", true).put("result", GenUiToolchain.INSTANCE.stamp(
                    new JSONObject().put("artifactKey", new JSONObject(argument).getString("artifactKey")))).toString();
        }
    }

    private static final class Phone implements AutoCloseable {
        final Path root = Files.createTempDirectory("taku-composed-cards");
        final Compiler compiler = new Compiler();
        final ArrayDeque<String> answers = new ArrayDeque<>();
        final List<JSONObject> prompts = new ArrayList<>();
        String account = "one";
        long now = START;
        Function1<JSONObject, JSONObject> model = request -> new JSONObject().put("text", answers.isEmpty() ? answer(GOOD + "// " + prompts.size()) : answers.remove()).put("model", "test");
        GenUiCoordinator coordinator = start();
        private int receipts;

        Phone(String... answers) throws IOException { this.answers.addAll(List.of(answers)); }

        GenUiCoordinator start() {
            return new GenUiCoordinator(new Context(root.toFile(), compiler), (delay, work) -> Unit.INSTANCE, request -> {
                prompts.add(request);
                return model.invoke(request);
            }, () -> account, () -> now);
        }

        JSONObject compose(JSONObject request) throws Exception { return coordinator.call("genui/cards/compose", request, OWNER); }

        String outcome(JSONObject request) throws Exception {
            JSONObject answer = compose(request);
            return answer.getString("outcome") + " " + answer.optString("code");
        }

        String refusal(JSONObject request) throws Exception {
            try {
                return "composed " + compose(request);
            } catch (IOException refused) {
                return refused.getMessage();
            }
        }

        JSONObject view() throws Exception { return coordinator.call("genui/views/get", new JSONObject().put("presentationRef", REF), OWNER); }

        JSONObject settle(JSONObject composed, String outcome) throws Exception { return settle(composed, composed.getString("publication"), outcome); }

        JSONObject settle(JSONObject composed, String publication, String outcome) throws Exception {
            return coordinator.call("genui/views/settle", new JSONObject(composed.getJSONObject("project").toString()).put("receiptId", "r" + ++receipts)
                    .put("publication", publication).put("accountGeneration", composed.getLong("accountGeneration")).put("outcome", outcome).put("code", "RUNTIME_ERROR").put("message", "PRIVATE"), OWNER);
        }

        @Override public void close() throws Exception {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }

    private static JSONObject request() { return request(CARD, "e:1"); }

    private static JSONObject request(String card, String publication) {
        return new JSONObject().put("cardId", card).put("publication", publication).put("design", "fp-1").put("brief", "A reminder about a new message.")
                .put("data", new JSONObject().put("sender", "text").put("say", "text"));
    }

    private static String answer(String source) {
        return new JSONObject().put("project", new JSONObject().put("purpose", "Message").put("files", new JSONObject().put("App.tsx", source))).toString();
    }

    private static String key(JSONObject composed) { return composed.getJSONObject("project").getString("artifactKey"); }

    private static void aDesignIsMadeOnceForACard() throws Exception {
        try (Phone phone = new Phone(answer(GOOD))) {
            JSONObject made = phone.compose(request()), asked = phone.prompts.get(0), project = made.getJSONObject("project");
            check(asked.getString("op").equals("ui") && asked.getString("catalogVersion").equals("taku-nsh-1"), "the Broker adds the authoring rules for this catalog");
            check(asked.getString("prompt").contains("A reminder about a new message.") && asked.getString("prompt").contains("sender"), "the purpose and the shape: " + asked);
            check(asked.getString("instructions").contains("draw no button"), "the buttons are Home's");
            check(made.getString("outcome").equals("compiled") && project.getString("presentationRef").equals(REF) && project.getString("buildId").startsWith("bld-"), "compiled and named: " + made);
            check(phone.view().getString("artifactKey").isEmpty(), "nothing is bound before Home shows it");

            phone.coordinator = phone.start();
            check(phone.compose(request(CARD, "e:2")).getJSONObject("project").similar(project) && phone.prompts.size() == 1 && phone.compiler.asked == 1,
                    "asked again after a restart and for new data, the same build and no work");
            phone.compose(request().put("brief", "Another purpose.").put("design", "fp-2"));
            check(phone.prompts.size() == 2, "another design is another project");
        }
    }

    private static void aBusyCompilerCostsOneModelCall() throws Exception {
        try (Phone phone = new Phone(answer(GOOD))) {
            phone.compiler.busy = "COMPILER_BUSY";
            JSONObject waiting = phone.compose(request());
            check(waiting.getString("outcome").equals("waiting") && waiting.getLong("retryAfterMs") == 2 * SECOND && phone.prompts.size() == 1, "compiled again later: " + waiting);
            check(phone.compose(request()).getString("outcome").equals("waiting") && phone.compiler.asked == 1, "not before it is due");
            for (int i = 0; i < 9; i++) {
                phone.now += 300 * SECOND;
                phone.compose(request());
            }
            check(phone.compiler.asked == 6 && phone.prompts.size() == 1, "five retries, then it rests: " + phone.compiler.asked);
            phone.compose(request(CARD, "e:2"));
            check(phone.compiler.asked == 7, "a new publication starts another round");
            phone.compiler.busy = "";
            phone.coordinator = phone.start();
            check(phone.compose(request(CARD, "e:2")).getString("outcome").equals("compiled") && phone.prompts.size() == 1, "and so does a restart, from the source that was kept");
        }
    }

    private static void aBadDesignEndsAfterThreeCalls() throws Exception {
        try (Phone phone = new Phone(answer("BROKEN"), "no JSON at all", answer("BROKEN 3"), answer(GOOD))) {
            check(phone.outcome(request()).equals("waiting COMPILE_FAILED") && phone.prompts.size() == 1, "one call for one request");
            check(phone.outcome(request()).equals("waiting INVALID_MODEL_OUTPUT") && phone.prompts.get(1).getString("instructions").contains("line 3: BROKEN"), "the compiler's words go back to the model");
            check(phone.outcome(request()).equals("exhausted COMPILE_FAILED"), "the third was the last");
            phone.now += 8 * DAY;
            phone.coordinator = phone.start();
            check(phone.outcome(request(CARD, "e:9")).equals("exhausted COMPILE_FAILED") && phone.prompts.size() == 3, "also after a restart, days later and for new data");
        }
        try (Phone phone = new Phone()) {
            for (int i = 1; i <= 3; i++) {
                JSONObject made = phone.compose(request());
                check(phone.settle(made, "adopted").getString("state").equals("applied") && phone.view().getString("artifactKey").equals(key(made)), "bound once Home shows it");
                check(phone.settle(made, "refused").isNull("project"), "nothing to go back to");
                check(phone.view().getString("artifactKey").isEmpty() && !phone.view().getJSONObject("refused").has("message"), "nothing is bound, and the script's words are not kept");
            }
            check(phone.outcome(request()).startsWith("exhausted") && phone.prompts.size() == 3, "a design that never draws ends too");
        }
    }

    private static void callsAreBoundedForACardAndForThePhone() throws Exception {
        try (Phone phone = new Phone()) {
            for (int i = 0; i < 6; i++) check(phone.outcome(request().put("brief", "Design " + i)).startsWith("compiled"), "call " + i);
            JSONObject seventh = phone.compose(request().put("brief", "Design 6"));
            check(seventh.getString("code").equals("DESIGN_BUDGET_SPENT") && seventh.getLong("retryAfterMs") > 0 && phone.prompts.size() == 6, "six a day for one card: " + seventh);
            for (int i = 0; i < 24; i++) check(phone.outcome(request("other." + i, "e:1")).startsWith("compiled"), "other card " + i);
            phone.coordinator = phone.start();
            check(phone.outcome(request("other.24", "e:1")).equals("waiting DESIGN_BUDGET_SPENT") && phone.prompts.size() == 30, "thirty a day for the phone, also across a restart");
            phone.now += DAY + 1;
            check(phone.outcome(request("other.24", "e:1")).startsWith("compiled"), "and again the next day");
        }
    }

    private static void onlyAnUnsentRequestIsFree() throws Exception {
        try (Phone phone = new Phone()) {
            Function1<JSONObject, JSONObject> working = phone.model;
            phone.model = GenUiCardComposer.Companion::askBroker;
            NativeClient.broker = (request, beforeWrite) -> sneak(new IOException("connect refused"));
            for (int i = 0; i < 5; i++) {
                check(phone.outcome(request()).equals("waiting RUNTIME_UNAVAILABLE"), "no Broker");
                phone.now += 1_800 * SECOND;
            }
            NativeClient.broker = (request, beforeWrite) -> {
                beforeWrite.check();
                return sneak(new NativeClient.Failure("UI_RATE_LIMITED", "busy", false));
            };
            check(phone.outcome(request()).equals("waiting UI_RATE_LIMITED"), "the Broker says it was not sent");
            phone.now += 1_800 * SECOND;
            NativeClient.broker = (request, beforeWrite) -> {
                beforeWrite.check();
                return sneak(new java.net.SocketTimeoutException());
            };
            for (int i = 0; i < 2; i++) {
                check(phone.outcome(request()).equals("waiting MODEL_UNAVAILABLE"), "an answer that never came is paid for");
                phone.now += 1_800 * SECOND;
            }
            phone.model = working;
            check(phone.outcome(request()).startsWith("compiled"), "the third call is still there");
        }
        try (Phone phone = new Phone()) {
            phone.model = request -> {
                phone.coordinator = phone.start();
                return sneak(new AssertionError("the process ends"));
            };
            for (int i = 0; i < 3; i++) {
                try {
                    phone.compose(request());
                } catch (AssertionError ended) {
                    check(ended.getMessage().equals("the process ends"), ended.toString());
                }
            }
            check(phone.outcome(request()).equals("exhausted INTERRUPTED"), "a call cut short by a restart is counted");
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> JSONObject sneak(Throwable failure) throws T { throw (T) failure; }

    private static void aLateDesignChangesNothing() throws Exception {
        try (Phone phone = new Phone()) {
            Function1<JSONObject, JSONObject> working = phone.model;
            phone.model = request -> {
                phone.account = "two";
                return working.invoke(request);
            };
            check(phone.outcome(request()).equals("waiting ACCOUNT_CHANGED") && phone.compiler.asked == 0, "an answer for another account is dropped, unused");
            phone.model = working;
            JSONObject old = phone.compose(request());
            check(phone.settle(old, "drawn").getString("state").equals("retry"), "a first frame that overtakes the adoption is asked for again");
            JSONObject other = phone.compose(request(CARD, "e:2").put("brief", "Another purpose.").put("design", "fp-2"));
            check(phone.settle(other, "adopted").getString("state").equals("applied") && phone.view().getString("publication").equals("e:2"), "the one Home shows");
            check(phone.settle(other, "e:1", "drawn").getString("state").equals("superseded") && !phone.view().getBoolean("confirmed"), "the frame of an earlier publication is not this one's");
            check(phone.settle(other, "drawn").getBoolean("confirmed"), "its own is");
            check(phone.settle(other, "e:3", "adopted").getBoolean("confirmed") && phone.view().getString("publication").equals("e:3"), "new data for a body that has drawn");
            phone.account = "one";
            check(phone.settle(old, "adopted").getString("state").equals("superseded") && phone.view().getString("artifactKey").equals(key(other)), "nothing of another account is adopted");
        }
    }

    private static void aStableVersionServesOnlyItsOwnDesign() throws Exception {
        try (Phone phone = new Phone()) {
            JSONObject good = phone.compose(request());
            phone.settle(good, "adopted");
            phone.settle(good, "drawn");
            JSONObject other = phone.compose(request(CARD, "e:2").put("brief", "Another purpose.").put("design", "fp-2"));
            phone.settle(other, "adopted");
            JSONObject answer = phone.settle(other, "refused");
            check(answer.isNull("project") && phone.view().getString("artifactKey").isEmpty(), "the body of another design does not fit this card's data: " + answer);
            check(phone.compose(request(CARD, "e:2").put("brief", "Another purpose.").put("design", "fp-2")).getString("outcome").equals("compiled") && phone.prompts.size() == 3, "it is designed again");
        }
    }

    private static void tidyingSparesABuildUnderWay() throws Exception {
        try (Phone phone = new Phone()) {
            JSONObject project = new JSONObject().put("projectId", "plan").put("files", new JSONObject().put("App.tsx", GOOD)).put("purpose", "Plan");
            JSONObject submit = new JSONObject().put("requestId", "r1").put("presentationRef", "chat:t:a").put("expectedProjectRevision", 0).put("project", project);
            JSONObject built = phone.coordinator.call("genui/builds/submit", submit, OWNER);
            Files.writeString(phone.root.resolve("nsh-genui/bindings.json"), "{}");
            phone.now += 30 * DAY;
            phone.coordinator = phone.start();
            phone.compiler.home = "{\"ok\":true,\"result\":{\"cardIds\":[],\"projects\":[]}}";
            phone.compiler.begun = new CountDownLatch(1);
            phone.compiler.goOn = new CountDownLatch(1);
            JSONObject[] out = new JSONObject[1];
            Thread reuse = new Thread(() -> {
                try {
                    out[0] = phone.coordinator.call("genui/builds/submit", new JSONObject().put("requestId", "r2").put("presentationRef", "chat:t:b").put("expectedProjectRevision", 0)
                            .put("project", new JSONObject().put("projectId", "plan").put("projectRevision", 1)), OWNER);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            });
            reuse.start();
            phone.compiler.begun.await();
            // Only the lease names it by now: the build's own record is as old as the clock makes it.
            phone.coordinator.tidy(phone.now + 30 * DAY);
            check(phone.compiler.pruned.getJSONArray("keepKeys").toList().contains(built.getString("artifactKey")), "the bundle being compiled stays: " + phone.compiler.pruned);
            check(new JSONObject(Files.readString(phone.root.resolve("nsh-genui/projects.json"))).has("plan@1"), "and so does its source");
            phone.compiler.goOn.countDown();
            reuse.join();
            check(out[0].getString("state").equals("compiled"), "" + out[0]);
            phone.compiler.begun = null;
            JSONObject stored = new JSONObject(Files.readString(phone.root.resolve("nsh-genui/projects.json"))).getJSONObject("plan@1");
            check(stored.getLong("lastUsedAt") == phone.now && stored.getJSONObject("files").has("App.tsx"), "used today: " + stored);
        }
    }

    private static void whatIsNotAskedFor() throws Exception {
        try (Phone phone = new Phone()) {
            check(phone.refusal(request().put("cardId", "rec.connector.gmail.x")).equals("RESERVED_PRESENTATION"), "reminders cards have their own designer");
            for (String missing : List.of("cardId", "publication", "design", "brief", "data")) {
                JSONObject incomplete = request();
                incomplete.remove(missing);
                check(phone.refusal(incomplete).equals("INVALID_ARGUMENT"), "without " + missing);
            }
            check(phone.prompts.isEmpty(), "no model call");
        }
    }

    public static void main(String[] args) throws Exception {
        aDesignIsMadeOnceForACard();
        aBusyCompilerCostsOneModelCall();
        aBadDesignEndsAfterThreeCalls();
        callsAreBoundedForACardAndForThePhone();
        onlyAnUnsentRequestIsFree();
        aLateDesignChangesNothing();
        aStableVersionServesOnlyItsOwnDesign();
        tidyingSparesABuildUnderWay();
        whatIsNotAskedFor();
        System.out.println("ComposedCardsTest passed");
    }
}
