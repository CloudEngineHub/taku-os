package org.agentos.lab;

import android.content.ContentResolver;
import android.content.Context;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import kotlin.Unit;
import org.agentos.assistant.GenUiCoordinator;
import org.agentos.assistant.GenUiPin;
import org.agentos.genui.GenUiToolchain;
import org.json.JSONObject;

/** A card pinned to the top is a pill with a short name and the glyph of what it is about, whether or not the model named them. */
public final class CardPinTest {
    private static final String OWNER = "u0";
    private static final Path HOME_GLYPHS = Path.of("system/agent-app/modules/taku-home/android/src/main/java/org/agentos/agent/home/design/PixelGlyphs.kt");

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static final class Providers extends ContentResolver {
        JSONObject card;

        @Override public String answer(String authority, String method, String argument) {
            JSONObject request = new JSONObject(argument), result = new JSONObject();
            if (method.equals("bundle")) GenUiToolchain.INSTANCE.stamp(result.put("artifactKey", request.getString("artifactKey")));
            if (method.equals("feed/publish")) {
                card = request.getJSONObject("card");
                result.put("publication", "home:1");
            }
            return new JSONObject().put("ok", true).put("result", result).toString();
        }
    }

    private final Providers providers = new Providers();
    private final GenUiCoordinator coordinator;
    private int submissions;

    private CardPinTest(Path root) { coordinator = new GenUiCoordinator(new Context(root.toFile(), providers), (delay, work) -> Unit.INSTANCE); }

    /** The pin Home is given for a card that is for {@code purpose}: its glyph, its name and its value. */
    private String pinned(String slug, String purpose, JSONObject pin) throws Exception {
        String ref = "feed:" + slug;
        long revision = coordinator.call("genui/views/get", new JSONObject().put("presentationRef", ref), OWNER).optLong("projectRevision");
        JSONObject submit = new JSONObject().put("requestId", "r" + ++submissions).put("presentationRef", ref).put("expectedProjectRevision", revision)
            .put("project", new JSONObject().put("projectId", slug).put("purpose", purpose).put("files", new JSONObject().put("App.tsx", "mount(App);//" + submissions)));
        if (pin != null) submit.put("pin", pin);
        coordinator.call("genui/builds/submit", submit, OWNER);
        JSONObject given = providers.card.getJSONObject("pin"), icon = given.getJSONObject("icon");
        check(icon.getString("kind").equals("pixel") && given.getString("label").length() <= 24, "Home takes it: " + given);
        return (icon.getString("glyph") + " " + given.getString("label") + " " + given.optString("value")).trim();
    }

    private void is(String expected, String actual) { check(expected.equals(actual), "expected " + expected + ", not " + actual); }

    private void run() throws Exception {
        is("timer 复古黑胶番茄钟", pinned("vinyl", "复古黑胶番茄钟 · 25 分钟", null));
        is("wallet 东京周末两日游预算", pinned("budget", "东京周末两日游预算：分段比例、滑块和保存", null));
        is("plane 羽田至关西航线动画示", pinned("route", "羽田至关西航线动画示意，非实时航班追踪", null));
        is("check 七天习惯打卡", pinned("habits", "七天习惯打卡", null));
        is("trophy Live basketball", pinned("game", "Live basketball scoreboard with every quarter", null));
        is("spark 给妈妈的话", pinned("note", "给妈妈的话", null));

        is("plane HND → KIX 18:20", pinned("route", "羽田至关西航线动画示意", new JSONObject().put("label", "HND → KIX").put("value", "18:20").put("glyph", "plane")));
        is("plane HND → KIX 18:20", pinned("route", "羽田至关西", null));
        is("moon 晚安", pinned("sleep", "晚安", new JSONObject().put("label", "a name far longer than a pill has room for").put("value", "more than 12 characters").put("glyph", "moon")));
        is("spark 晚安", pinned("night", "晚安", new JSONObject().put("glyph", "rocket")));

        check(List.copyOf(GenUiPin.INSTANCE.getGLYPHS()).equals(PhoneGenUi.PIN_GLYPHS), "the tool offers what is taken");
        String home = Files.readString(HOME_GLYPHS);
        for (String glyph : PhoneGenUi.PIN_GLYPHS) {
            check(pinned("any", "x", new JSONObject().put("glyph", glyph)).startsWith(glyph + " "), glyph + " is taken");
            check(glyph.equals("sun") || home.contains('"' + glyph + "\" to listOf("), "Home draws " + glyph);
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("taku-card-pin");
        try {
            new CardPinTest(root).run();
        } finally {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
        System.out.println("CardPinTest passed");
    }
}
