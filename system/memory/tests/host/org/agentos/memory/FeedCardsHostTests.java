package org.agentos.memory;

import android.content.Context;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;

/** What Home needs from memory's cards: a body to have designed that quotes nothing, and the card's own words beside it. */
public final class FeedCardsHostTests {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static JSONObject data(JSONObject card, String brief) {
        JSONObject ui = card.getJSONObject("ui"), params = ui.getJSONObject("params");
        check(ui.keySet().equals(Set.of("catalog", "brief", "params")) && ui.getString("catalog").equals("taku-nsh-1"),
                "no built project: " + ui);
        check(ui.getString("brief").equals(brief) && brief.length() <= 1000, "cards of a kind share one description: " + ui);
        check(!params.has("summary") && !params.has("actions"), "Home gives the body the card's own summary and actions: " + params);
        check(!card.getString("summary").isBlank() && !card.getJSONObject("actions").isEmpty(), "the card reads and works without a body: " + card);
        return params;
    }

    public static void main(String[] args) throws Exception {
        Context context = new Context();
        long now = 1_797_472_800_000L;
        List<String> items = List.of("Pay the bill", "Pack the charger", "Call Alex", "Buy coffee");
        // ProactiveNotice publishes the bedtime brief as memory.brief.<nudge id>.
        for (String id : List.of("memory.brief.7", "memory.brief.preview")) {
            JSONObject brief = data(FeedCards.evening(context, id, "Thursday", items, now), FeedCards.EVENING_BODY);
            check(brief.getJSONArray("items").length() == 4 && brief.getString("title").equals("Thursday"), "every item reaches the body: " + brief);
        }
        for (String id : List.of("memory.nudge.8", "memory.nudge.evening-plans")) {
            JSONObject card = FeedCards.message(context, id, "Maya", "Dinner this evening?", "You are at the theatre.",
                    FeedCards.MessageKind.CONFLICT, "com.whatsapp", now);
            JSONObject chat = data(card, FeedCards.MESSAGE_BODY);
            check(chat.getString("sender").equals("Maya") && chat.getString("kind").equals("CONFLICT")
                    && card.getJSONObject("actions").keySet().equals(Set.of("open", "go")), "the message reaches the body: " + chat);
        }
        System.out.println("FeedCardsHostTests passed");
    }
}
