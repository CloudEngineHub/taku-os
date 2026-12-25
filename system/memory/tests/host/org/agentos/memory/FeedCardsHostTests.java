package org.agentos.memory;

import android.content.Context;
import java.util.List;
import org.json.JSONObject;

/** What Home needs from memory's cards: each kind names its own built-in NSH project, whatever its ID. */
public final class FeedCardsHostTests {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static JSONObject project(JSONObject card, String projectId, String artifactKey) {
        JSONObject ui = card.getJSONObject("ui"), project = ui.getJSONObject("project");
        check(ui.getString("catalog").equals("taku-nsh-1") && !ui.has("state") && !ui.has("spec"), "an NSH body: " + ui);
        check(project.getString("projectId").equals(projectId) && project.getString("artifactKey").equals(artifactKey)
                && project.getInt("projectRevision") == 1 && project.getString("presentationRef").equals("feed:" + card.getString("id")),
                card.getString("id") + " is drawn by " + projectId + ": " + project);
        check(project.getJSONObject("params").getJSONObject("actions").similar(card.getJSONObject("actions")), "the body shows the card's own actions");
        return project.getJSONObject("params");
    }

    public static void main(String[] args) throws Exception {
        Context context = new Context();
        long now = 1_797_472_800_000L;
        List<String> items = List.of("Pay the bill", "Pack the charger", "Call Alex", "Buy coffee");
        // ProactiveNotice publishes the bedtime brief as memory.brief.<nudge id>.
        for (String id : List.of("memory.brief.7", "memory.brief.preview", "memory.evening.7")) {
            JSONObject brief = project(FeedCards.evening(context, id, "Thursday", items, now), "taku.memory.evening", "taku-memory-evening-v1");
            check(brief.getJSONArray("items").length() == 4 && brief.getString("title").equals("Thursday")
                    && brief.getJSONObject("state").getJSONObject("ui").getInt("page") == 0, "the brief's items reach its template: " + brief);
        }
        for (String id : List.of("memory.nudge.8", "memory.nudge.evening-plans")) {
            JSONObject chat = project(FeedCards.message(context, id, "Maya", "Dinner this evening?", "You are at the theatre.",
                    FeedCards.MessageKind.CONFLICT, "com.whatsapp", now), "taku.memory.message", "taku-memory-message-v1");
            check(chat.getString("sender").equals("Maya") && chat.getString("kind").equals("CONFLICT")
                    && List.copyOf(chat.getJSONObject("actions").keySet()).containsAll(List.of("open", "go")), "the message reaches its template: " + chat);
        }
        System.out.println("FeedCardsHostTests passed");
    }
}
