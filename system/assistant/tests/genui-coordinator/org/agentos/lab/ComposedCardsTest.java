package org.agentos.lab;

import android.content.ContentResolver;
import android.content.Context;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import kotlin.Unit;
import org.agentos.assistant.GenUiCoordinator;
import org.agentos.genui.GenUiToolchain;
import org.json.JSONArray;
import org.json.JSONObject;

/** The Agent designs the body of a system service's card from its purpose and the shape of its data. */
public final class ComposedCardsTest {
    private static final String OWNER = "u0", CARD = "memory.nudge.8", REF = "feed:" + CARD;
    private static final String GOOD = "host.call('taku.action', { actionId: 'open' }); host.call('taku.action', { actionId: 'go' }); mount(App);";

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** The compiler refuses a source that says so. */
    private static final class Compiler extends ContentResolver {
        String busy = "";
        int asked;

        @Override public String answer(String authority, String method, String argument) {
            if (!method.equals("bundle")) return new JSONObject().put("ok", true).put("result", new JSONObject()).toString();
            asked++;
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
        final GenUiCoordinator coordinator = new GenUiCoordinator(new Context(root.toFile(), compiler), (delay, work) -> Unit.INSTANCE, request -> {
            prompts.add(request);
            return new JSONObject().put("text", answers.remove()).put("model", "test");
        });

        Phone(String... answers) throws IOException { this.answers.addAll(List.of(answers)); }

        JSONObject compose(JSONObject request) throws Exception { return coordinator.call("genui/cards/compose", request, OWNER); }

        String refusal(JSONObject request) throws Exception {
            try {
                return "composed " + compose(request);
            } catch (IOException refused) {
                return refused.getMessage();
            }
        }

        JSONObject view() throws Exception { return coordinator.call("genui/views/get", new JSONObject().put("presentationRef", REF), OWNER); }

        void settle(JSONObject project, String outcome) throws Exception {
            coordinator.call("genui/views/settle", new JSONObject(project.toString()).put("outcome", outcome).put("code", "RUNTIME_ERROR").put("message", "PRIVATE"), OWNER);
        }

        @Override public void close() throws Exception {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }

    private static JSONObject request() {
        return new JSONObject().put("cardId", CARD).put("brief", "A reminder about a new message.").put("data", new JSONObject().put("sender", "text").put("say", "text"))
                .put("actions", new JSONArray().put(new JSONObject().put("id", "open").put("does", "open-app")).put(new JSONObject().put("id", "go").put("does", "ask-taku")));
    }

    private static String answer(String source) {
        return new JSONObject().put("project", new JSONObject().put("purpose", "Message").put("files", new JSONObject().put("App.tsx", source))).toString();
    }

    private static void aDesignIsMadeOnceForACard() throws Exception {
        try (Phone phone = new Phone(answer(GOOD), answer(GOOD + "// other"))) {
            JSONObject made = phone.compose(request()), asked = phone.prompts.get(0);
            check(asked.getString("op").equals("ui") && asked.getString("catalogVersion").equals("taku-nsh-1"), "the Broker adds the authoring rules for this catalog");
            check(asked.getString("prompt").contains("A reminder about a new message.") && asked.getString("prompt").contains("sender"), "the purpose and the shape: " + asked);
            check(made.getString("presentationRef").equals(REF) && made.getString("artifactKey").startsWith("art-"), "compiled and named: " + made);
            check(phone.view().getString("artifactKey").equals(made.getString("artifactKey")) && phone.view().getJSONObject("params").isEmpty(), "bound without data");

            JSONObject again = phone.compose(request());
            check(again.similar(made) && phone.prompts.size() == 1, "asked again after Home restarted, the same body and no model call");
            phone.compose(request().put("brief", "Another purpose."));
            check(phone.prompts.size() == 2, "another design is another project");
        }
    }

    private static void aBodyThatNeverDrewIsDesignedAnew() throws Exception {
        try (Phone phone = new Phone(answer(GOOD), answer(GOOD + "// second"))) {
            JSONObject first = phone.compose(request());
            phone.settle(first, "failed");
            check(phone.view().getString("artifactKey").isEmpty() && !phone.view().getJSONObject("refused").has("message"), "nothing is bound, and the script's words are not kept");
            JSONObject second = phone.compose(request());
            check(phone.prompts.size() == 2 && !second.getString("artifactKey").equals(first.getString("artifactKey")) && second.getLong("projectRevision") == 2, "a new design: " + second);
        }
    }

    private static void aRefusedAnswerIsCorrectedOnce() throws Exception {
        try (Phone phone = new Phone(answer("BROKEN" + GOOD), answer(GOOD))) {
            phone.compose(request());
            check(phone.prompts.size() == 2 && phone.prompts.get(1).getString("instructions").contains("line 3: BROKEN"), "the compiler's words go back to the model");
        }
        String oneButton = answer("host.call('taku.action', { actionId: 'open' }); mount(App);");
        try (Phone phone = new Phone(oneButton, "no JSON at all")) {
            check(phone.refusal(request()).equals("DESIGN_REFUSED") && phone.compiler.asked == 0, "an action without a button is not a body");
            check(phone.prompts.get(1).getString("instructions").contains("\"go\"") && phone.view().getString("artifactKey").isEmpty(), "said which, and nothing is left behind");
        }
        try (Phone phone = new Phone(answer("Object.entries(params().actions).map(([id]) => host.call('taku.action', { actionId: id })); mount(App);"))) {
            check(phone.compose(request()).has("artifactKey"), "a button for each action reaches them all");
        }
    }

    private static void whatMayPassIsNotTheDesignsFault() throws Exception {
        try (Phone phone = new Phone(answer(GOOD), answer(GOOD))) {
            phone.compiler.busy = "COMPILER_BUSY";
            check(phone.refusal(request()).equals("COMPILER_BUSY") && phone.prompts.size() == 1, "the model is not asked to correct it");
            phone.compiler.busy = "";
            check(phone.compose(request()).has("artifactKey"), "made once the compiler is free");
        }
        try (Phone phone = new Phone()) {
            check(phone.refusal(request().put("cardId", "rec.connector.gmail.x")).equals("RESERVED_PRESENTATION"), "reminders cards have their own designer");
            for (String missing : List.of("cardId", "brief", "data", "actions")) {
                JSONObject incomplete = request();
                incomplete.remove(missing);
                check(phone.refusal(incomplete).equals("INVALID_ARGUMENT"), "without " + missing);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        aDesignIsMadeOnceForACard();
        aBodyThatNeverDrewIsDesignedAnew();
        aRefusedAnswerIsCorrectedOnce();
        whatMayPassIsNotTheDesignsFault();
        System.out.println("ComposedCardsTest passed");
    }
}
