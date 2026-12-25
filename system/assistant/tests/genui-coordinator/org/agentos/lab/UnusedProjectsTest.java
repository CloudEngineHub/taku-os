package org.agentos.lab;

import android.content.ContentResolver;
import android.content.Context;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import kotlin.Unit;
import org.agentos.assistant.GenUiCoordinator;
import org.json.JSONArray;
import org.json.JSONObject;

/** What {@link GenUiCoordinator} forgets and deletes: only what nothing shows, returns to or may reuse. */
public final class UnusedProjectsTest {
    private static final long NOW = 1_800_000_000_000L, OLD = NOW - 8 * 86_400_000L, NEW = NOW - 86_400_000L;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** The Home Feed, and a render host that records what it is told to keep. */
    private static final class Providers extends ContentResolver {
        String home;
        JSONObject pruned;

        @Override public String answer(String authority, String method, String argument) {
            if (method.equals("feed/projects")) return home;
            check(authority.equals("org.agentos.nshgenui.compiler") && method.equals("pruneArtifacts"), authority + " " + method);
            pruned = new JSONObject(argument);
            return new JSONObject().put("ok", true).put("result", new JSONObject().put("removedCount", 1)).toString();
        }

        Set<String> kept() { return new TreeSet<>(pruned.getJSONArray("keepKeys").toList().stream().map(String::valueOf).toList()); }
    }

    private static JSONObject project(String id, long createdAt) {
        return new JSONObject().put("projectId", id).put("projectRevision", 1).put("artifactKey", "art-" + id).put("createdAt", createdAt);
    }

    private static JSONObject binding(String id, long updatedAt) {
        return new JSONObject().put("projectId", id).put("projectRevision", 1).put("artifactKey", "art-" + id).put("updatedAt", updatedAt);
    }

    private static Set<String> stored(Path root, String file) throws Exception { return new TreeSet<>(new JSONObject(Files.readString(root.resolve("nsh-genui/" + file))).keySet()); }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("taku-unused-projects");
        try {
            run(root);
        } finally {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
        System.out.println("UnusedProjectsTest passed");
    }

    private static void run(Path root) throws Exception {
        Path store = Files.createDirectories(root.resolve("nsh-genui"));
        JSONObject projects = new JSONObject();
        for (String id : new String[] {"chat", "candidate", "stable", "card", "gone", "superseded"}) projects.put(id + "@1", project(id, OLD));
        projects.put("just-built@1", project("just-built", NEW));
        projects.put("unseen@1", project("unseen", OLD).put("reusable", true));
        for (int i = 0; i < 70; i++) projects.put("reuse-" + i + "@1", project("reuse-" + i, OLD - i).put("reusable", true).put("mountVerified", true));
        Files.writeString(store.resolve("projects.json"), projects.toString());
        Files.writeString(store.resolve("bindings.json"), new JSONObject()
                .put("chat:t:turn", binding("chat", OLD))
                .put("panel:trip", binding("candidate", OLD).put("confirmed", false).put("stable", binding("stable", OLD)))
                .put("feed:held", binding("card", OLD)).put("feed:gone", binding("gone", OLD)).put("feed:new", binding("just-built", NEW)).toString());
        Files.writeString(store.resolve("builds.json"), new JSONObject().put("bld-old", new JSONObject().put("updatedAt", OLD)).put("bld-new", new JSONObject().put("updatedAt", NEW))
                .put("_requests", new JSONObject().put("r-old", new JSONObject().put("buildId", "bld-old")).put("r-new", new JSONObject().put("buildId", "bld-new"))).toString());
        Files.writeString(store.resolve("receipts.json"), new JSONObject().put("rcpt-old", new JSONObject().put("createdAt", OLD)).put("rcpt-new", new JSONObject().put("createdAt", NEW)).toString());

        Providers providers = new Providers();
        GenUiCoordinator coordinator = new GenUiCoordinator(new Context(root.toFile(), providers), (delay, work) -> Unit.INSTANCE);
        Set<String> before = stored(root, "projects.json");
        for (String silent : new String[] {"{\"ok\":false,\"code\":\"FEED_UNAVAILABLE\"}", "{}"}) {
            providers.home = silent;
            coordinator.tidy(NOW);
            check(providers.pruned == null && stored(root, "projects.json").equals(before), "without the Feed's word nothing is unused");
        }

        // An automatic reminders card has no project record named by a binding; the Feed names its bundle.
        providers.home = new JSONObject().put("ok", true).put("result", new JSONObject().put("cardIds", new JSONArray().put("held").put("rec.connector.gmail.a"))
                .put("artifactKeys", new JSONArray().put("art-card").put("art-reminder").put("taku-memory-evening-v1"))).toString();
        coordinator.tidy(NOW);
        Set<String> kept = providers.kept(), left = stored(root, "projects.json");
        for (String shown : new String[] {"art-chat", "art-candidate", "art-stable", "art-card", "art-just-built", "art-reminder", "taku-memory-evening-v1", "art-reuse-0", "art-reuse-63"})
            check(kept.contains(shown), shown + " is still named: " + kept);
        for (String unused : new String[] {"gone", "superseded", "unseen", "reuse-64", "reuse-69"})
            check(!kept.contains("art-" + unused) && !left.contains(unused + "@1"), unused + " goes with its bundle");
        check(left.size() == 5 + 64 && providers.pruned.getLong("minAgeMs") == 86_400_000L, "a bound on what is only kept for reuse, and time for a build under way: " + left.size());
        check(stored(root, "bindings.json").equals(Set.of("chat:t:turn", "panel:trip", "feed:held", "feed:new")), "a card's binding goes with the card");
        check(stored(root, "builds.json").equals(Set.of("_requests", "bld-new")) && stored(root, "receipts.json").equals(Set.of("rcpt-new"))
                && new JSONObject(Files.readString(store.resolve("builds.json"))).getJSONObject("_requests").keySet().equals(Set.of("r-new")), "history is bounded too");
    }
}
