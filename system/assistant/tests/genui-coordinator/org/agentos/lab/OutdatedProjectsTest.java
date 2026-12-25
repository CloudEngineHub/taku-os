package org.agentos.lab;

import android.content.ContentResolver;
import android.content.Context;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.agentos.assistant.GenUiCoordinator;
import org.agentos.genui.GenUiToolchain;
import org.json.JSONObject;

/** After an update of NSH or taku-ui, {@link GenUiCoordinator} compiles the projects it keeps again. */
public final class OutdatedProjectsTest {
    private static final String OWNER = "uid:1000";

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static final class Compiler extends ContentResolver {
        final List<JSONObject> requests = new ArrayList<>();
        String busy = "";

        @Override public String answer(String authority, String method, String argument) {
            JSONObject request = new JSONObject(argument);
            check(authority.equals("org.agentos.nshgenui.compiler") && method.equals("bundle"), authority + " " + method);
            requests.add(request);
            return request.getString("projectId").equals(busy)
                    ? new JSONObject().put("ok", false).put("code", "COMPILER_BUSY").toString()
                    : new JSONObject().put("ok", true).put("result", new JSONObject()).toString();
        }
    }

    private static JSONObject project(String id, String takuUi) {
        return new JSONObject().put("ownerKey", OWNER).put("projectId", id).put("projectRevision", 2).put("purpose", id).put("entry", "App.tsx")
                .put("files", new JSONObject().put("App.tsx", "mount(App); // " + id)).put("assets", new JSONObject()).put("requiredCapabilities", new JSONObject().put("haptics", true))
                .put("reusable", true).put("mountVerified", true).put("nshVersion", GenUiToolchain.NSH_VERSION).put("takuUiVersion", takuUi).put("artifactKey", "art-" + id);
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("taku-outdated-projects");
        try {
            Path stored = Files.createDirectories(root.resolve("nsh-genui")).resolve("projects.json");
            JSONObject bare = project("bare", "0.9.0");
            for (String optional : List.of("entry", "assets", "requiredCapabilities", "files")) bare.remove(optional);
            Files.writeString(stored, new JSONObject().put("bare@2", bare).put("old@2", project("old", "0.9.0")).put("waits@2", project("waits", "0.9.0"))
                    .put("current@2", project("current", GenUiToolchain.TAKU_UI_VERSION)).toString());
            Compiler compiler = new Compiler();
            compiler.busy = "waits";
            GenUiCoordinator coordinator = GenUiCoordinator.get(new Context(root.toFile(), compiler));

            coordinator.recompileOutdated();
            check(compiler.requests.size() == 3, "the current project is left alone, and an incomplete record stops nothing: " + compiler.requests);
            JSONObject old = compiler.requests.stream().filter(request -> request.getString("projectId").equals("old")).findFirst().orElseThrow();
            check(old.getString("artifactKey").equals("art-old") && old.getJSONObject("files").getString("App.tsx").endsWith("old")
                    && old.getJSONObject("grantedCapabilities").getBoolean("haptics"), "the stored source, under the key its card names: " + old);
            JSONObject kept = new JSONObject(Files.readString(stored));
            check(kept.getJSONObject("old@2").getString("takuUiVersion").equals(GenUiToolchain.TAKU_UI_VERSION) && kept.getJSONObject("old@2").getBoolean("mountVerified"), "recorded: " + kept);
            check(kept.getJSONObject("waits@2").getString("takuUiVersion").equals("0.9.0"), "a project that did not compile stays outdated");

            compiler.requests.clear();
            compiler.busy = "";
            coordinator.recompileOutdated();
            check(compiler.requests.size() == 1 && compiler.requests.get(0).getString("projectId").equals("waits"), "only that one is tried again: " + compiler.requests);
            coordinator.recompileOutdated();
            check(compiler.requests.size() == 1, "nothing is left to compile");
        } finally {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
        System.out.println("OutdatedProjectsTest passed");
    }
}
