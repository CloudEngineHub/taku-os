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
        String home, views = "{\"ok\":true,\"result\":{\"views\":[]}}";
        JSONObject pruned;
        /** What the Feed holds by the time the render host has answered. */
        String homeAfterwards;

        @Override public String answer(String authority, String method, String argument) {
            if (method.equals("feed/projects")) return home;
            if (method.equals("view/list")) {
                if (homeAfterwards != null) home = homeAfterwards;
                return views;
            }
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

    private static String home(String cursor, JSONObject... projects) {
        JSONObject held = new JSONObject().put("cardIds", new JSONArray()).put("projects", new JSONArray(projects));
        if (cursor != null) held.put("eventCursor", cursor);
        return new JSONObject().put("ok", true).put("result", held).toString();
    }

    /** Home publishes a card with an old project after it was asked what it holds. */
    private static void aCardPublishedMeanwhileKeepsItsProject(Path root) throws Exception {
        Files.writeString(Files.createDirectories(root.resolve("nsh-genui")).resolve("projects.json"), new JSONObject().put("old@1", project("old", OLD)).toString());
        Providers providers = new Providers();
        GenUiCoordinator coordinator = new GenUiCoordinator(new Context(root.toFile(), providers), (delay, work) -> Unit.INSTANCE);
        providers.home = home(null);
        coordinator.tidy(NOW);
        check(providers.pruned == null && stored(root, "projects.json").contains("old@1"), "a Home that does not say as of when is not enough");
        providers.home = home("e:7");
        for (String afterwards : new String[] {home("e:8", project("old", 0)), "{\"ok\":false,\"code\":\"FEED_UNAVAILABLE\"}"}) {
            providers.home = home("e:7");
            providers.homeAfterwards = afterwards;
            coordinator.tidy(NOW);
            check(providers.pruned == null && stored(root, "projects.json").contains("old@1"), "source and bundle stay: " + afterwards);
        }
        providers.home = providers.homeAfterwards = home("e:8", project("old", 0));
        coordinator.tidy(NOW);
        check(providers.kept().contains("art-old") && stored(root, "projects.json").contains("old@1"), "the next round finds it on the card");
        providers.home = providers.homeAfterwards = home("e:9");
        coordinator.tidy(NOW);
        check(providers.kept().isEmpty() && stored(root, "projects.json").isEmpty(), "and it goes once the card has");
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("taku-unused-projects");
        try {
            run(root);
            aCardPublishedMeanwhileKeepsItsProject(root.resolve("another"));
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
        for (String id : new String[] {"chat", "candidate", "stable", "card", "gone", "superseded", "on-screen", "built", "designed"}) projects.put(id + "@1", project(id, OLD));
        // The same source under a revision nothing names any more: its bundle stays, its record does not.
        projects.put("card@2", project("card", OLD).put("projectRevision", 2));
        projects.put("used@1", project("used", OLD).put("lastUsedAt", NEW));
        projects.put("just-built@1", project("just-built", NEW));
        projects.put("unseen@1", project("unseen", OLD).put("reusable", true));
        for (int i = 0; i < 70; i++) projects.put("reuse-" + i + "@1", project("reuse-" + i, OLD - i).put("reusable", true).put("mountVerified", true));
        Files.writeString(store.resolve("projects.json"), projects.toString());
        Files.writeString(store.resolve("bindings.json"), new JSONObject()
                .put("chat:t:turn", binding("chat", OLD))
                .put("panel:trip", binding("candidate", OLD).put("confirmed", false).put("stable", binding("stable", OLD)))
                .put("feed:held", binding("card", OLD)).put("feed:gone", binding("gone", OLD)).put("feed:new", binding("just-built", NEW)).toString());
        Files.writeString(store.resolve("builds.json"), new JSONObject().put("bld-old", new JSONObject().put("updatedAt", OLD)).put("bld-new", new JSONObject().put("updatedAt", NEW))
                .put("bld-today", project("built", NOW).put("updatedAt", NOW - 1))
                .put("_requests", new JSONObject().put("r-old", new JSONObject().put("buildId", "bld-old")).put("r-new", new JSONObject().put("buildId", "bld-new"))).toString());
        Files.writeString(store.resolve("receipts.json"), new JSONObject().put("rcpt-old", new JSONObject().put("createdAt", OLD)).put("rcpt-new", new JSONObject().put("createdAt", NEW)).toString());

        Files.writeString(store.resolve("designs.json"), new JSONObject().put("designs", new JSONObject()
                .put("dsn-held", project("designed", OLD).put("buildId", "bld-designed").put("cardId", "held").put("state", "COMPILED").put("modelCalls", 1))
                .put("dsn-spent", new JSONObject().put("cardId", "held").put("state", "EXHAUSTED").put("modelCalls", 3))
                .put("dsn-gone", new JSONObject().put("cardId", "gone").put("state", "EXHAUSTED").put("modelCalls", 3))).toString());

        Providers providers = new Providers();
        GenUiCoordinator coordinator = new GenUiCoordinator(new Context(root.toFile(), providers), (delay, work) -> Unit.INSTANCE);
        Set<String> before = stored(root, "projects.json");
        for (String silent : new String[] {"{\"ok\":false,\"code\":\"FEED_UNAVAILABLE\"}", "{}"}) {
            providers.home = silent;
            coordinator.tidy(NOW);
            check(providers.pruned == null && stored(root, "projects.json").equals(before), "without the Feed's word nothing is unused");
        }

        // An automatic reminders card has no project record named by a binding; the Feed names its project.
        providers.home = new JSONObject().put("ok", true).put("result", new JSONObject().put("cardIds", new JSONArray().put("held").put("rec.connector.gmail.a"))
                .put("projects", new JSONArray().put(project("card", 0)).put(project("reminder", 0))).put("eventCursor", "e:7")).toString();
        String shown = new JSONObject().put("ok", true).put("result", new JSONObject().put("views", new JSONArray().put(project("on-screen", 0)))).toString();
        providers.views = "{\"ok\":false,\"code\":\"RENDER_HOST_UNAVAILABLE\"}";
        coordinator.tidy(NOW);
        check(providers.pruned == null && stored(root, "projects.json").equals(before), "nor without the render host's");
        providers.views = shown;
        coordinator.tidy(NOW);
        Set<String> kept = providers.kept(), left = stored(root, "projects.json");
        for (String named : new String[] {"chat", "candidate", "stable", "card", "used", "just-built", "reminder", "on-screen", "built", "designed", "reuse-0", "reuse-63"})
            check(kept.contains("art-" + named), named + " is still named: " + kept);
        for (String unused : new String[] {"gone", "superseded", "unseen", "reuse-64", "reuse-69"})
            check(!kept.contains("art-" + unused) && !left.contains(unused + "@1"), unused + " goes with its bundle");
        check(!left.contains("card@2") && left.contains("card@1"), "a source stays for the revision that is named");
        check(left.size() == 9 + 64 && providers.pruned.getLong("minAgeMs") == 86_400_000L, "a bound on what is only kept for reuse, and time for a build under way: " + left.size());
        check(stored(root, "bindings.json").equals(Set.of("chat:t:turn", "panel:trip", "feed:held", "feed:new")), "a card's binding goes with the card");
        check(stored(root, "builds.json").equals(Set.of("_requests", "bld-new", "bld-today")) && stored(root, "receipts.json").equals(Set.of("rcpt-new"))
                && new JSONObject(Files.readString(store.resolve("builds.json"))).getJSONObject("_requests").keySet().equals(Set.of("r-new")), "history is bounded too");
        check(new JSONObject(Files.readString(store.resolve("designs.json"))).getJSONObject("designs").keySet().equals(Set.of("dsn-held", "dsn-spent")), "what a design cost is kept while its card is");
    }
}
