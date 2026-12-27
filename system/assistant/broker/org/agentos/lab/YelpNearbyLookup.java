package org.agentos.lab;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import org.json.*;

/** Read-only nearby Yelp restaurant lookup via Taku Business Proxy. No GPS, persistence, or write actions. */
final class YelpNearbyLookup {
    private static final int MAX_CANDIDATES = 20, MAX_CARDS = 3, MAX_PAYLOAD_BYTES = 7500;
    private static final Set<String> ALLOWED_FIELDS = Set.of("area", "countryCode", "cuisines", "prices",
            "savedNames", "wishlistNames", "groupMeal");
    private final TakuBusinessProxy proxy;

    YelpNearbyLookup() { this(new TakuBusinessProxy()); }
    YelpNearbyLookup(TakuBusinessProxy proxy) { this.proxy = proxy; }

    static JSONObject schema() throws JSONException {
        JSONObject fields = new JSONObject()
                .put("groupMeal", new JSONObject().put("type", "boolean"))
                .put("area", new JSONObject().put("type", "string").put("minLength", 2).put("maxLength", 160))
                .put("countryCode", new JSONObject().put("type", "string").put("minLength", 2).put("maxLength", 2));
        for (String key : new String[]{"cuisines", "savedNames", "wishlistNames"}) {
            fields.put(key, new JSONObject().put("type", "array").put("maxItems", 20)
                    .put("items", new JSONObject().put("type", "string").put("minLength", 1).put("maxLength", 120)));
        }
        fields.put("prices", new JSONObject().put("type", "array").put("maxItems", 4)
                .put("items", new JSONObject().put("type", "string")
                        .put("enum", new JSONArray().put("$").put("$$").put("$$$").put("$$$$"))));
        return fields;
    }

    JSONObject search(JSONObject args) throws Exception {
        return search(args, new RestaurantMetadataResolver.YelpCalls());
    }

    JSONObject search(JSONObject args, RestaurantMetadataResolver.YelpCalls calls) throws Exception {
        if (args == null) throw new IOException("DINING_ARGUMENT_INVALID");
        for (Iterator<String> keys = args.keys(); keys.hasNext();) {
            if (!ALLOWED_FIELDS.contains(keys.next())) throw new IOException("DINING_ARGUMENT_INVALID");
        }
        if (args.has("groupMeal") && !(args.opt("groupMeal") instanceof Boolean))
            throw new IOException("DINING_ARGUMENT_INVALID");
        boolean groupMeal = args.optBoolean("groupMeal", false);
        String area = text(args, "area", 160, true);
        // Coarse labels only: no URLs, street numbers, coordinate strings, or geohashes.
        if (!area.matches("[\\p{L}\\p{M} ,.'’()-]{2,160}")) throw new IOException("DINING_COARSE_AREA_REQUIRED");
        String country = text(args, "countryCode", 2, false).toUpperCase(Locale.ROOT);
        if (!country.isEmpty() && !country.matches("[A-Z]{2}")) throw new IOException("DINING_ARGUMENT_INVALID");
        JSONArray cuisines = stringList(args, "cuisines", false);
        JSONArray prices = stringList(args, "prices", true);
        JSONArray savedNames = stringList(args, "savedNames", false);
        JSONArray wishlistNames = stringList(args, "wishlistNames", false);

        JSONObject out = boundary().put("cards", new JSONArray()).put("area", area).put("untrustedContent", true);
        if ("CN".equals(country)) {
            return out.put("status", "unsupported_region")
                    .put("message", "Yelp does not cover Mainland China. Ask for a supported city without opening Yelp or substituting another destination.");
        }

        String term = cuisines.length() == 0 ? "restaurants" : cuisines.getString(0) + " restaurants";
        String path = "/service/yelp_business/search/search_by_term?search_term=" + TakuBusinessProxy.encode(term)
                + "&location=" + TakuBusinessProxy.encode(area) + "&limit=" + MAX_CANDIDATES + "&business_details_type=basic";
        JSONObject data;
        try {
            data = calls.get(proxy, path, null);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (TakuBusinessProxy.Failure failure) {
            if ("TAKU_PROXY_TIMEOUT".equals(failure.getMessage()))
                out.put("reason", "timeout").put("retryable", false);
            if (failure.status > 0) out.put("httpStatus", failure.status);
            return out.put("status", "unavailable").put("code", "DINING_PROXY_UNAVAILABLE");
        } catch (Exception failure) {
            return out.put("status", "unavailable").put("code", "DINING_PROXY_UNAVAILABLE");
        }

        List<JSONObject> candidates = YelpBusinessResults.rows(data, MAX_CANDIDATES);
        List<JSONObject> ranked = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JSONObject row : candidates) {
            try {
                String name = text(row, "name", 120, true);
                String id = text(row, "id", 160, false);
                if (id.isEmpty()) id = text(row, "business_id", 160, true);
                if (!id.matches("[A-Za-z0-9_-]+") || !seen.add(id) || row.optBoolean("is_closed")) continue;
                String address = text(new JSONObject().put("value", YelpBusinessResults.address(row)), "value", 400, false);
                if (address.isEmpty()) continue;

                JSONObject card = boundary().put("name", name).put("yelpBusinessId", id)
                        .put("source", "taku_proxy_yelp_business").put("address", address);
                String url = YelpBusinessResults.publicYelpUrl(YelpBusinessResults.firstNonBlank(row, "url", "business_url"), false);
                String photo = YelpBusinessResults.photo(row, value -> YelpBusinessResults.publicYelpUrl(value, true));
                card.put("url", url).put("image", photo).put("photoUrl", photo).put("photoVerified", false);
                String price = YelpBusinessResults.price(row);
                if (!price.isEmpty()) card.put("priceRange", price);
                Number rating = YelpBusinessResults.rating(row);
                Integer reviews = YelpBusinessResults.reviewCount(row);
                int saved = contains(savedNames, name) || contains(wishlistNames, name) ? 1 : 0;
                int cuisine = cuisineMatch(cuisines, row.optJSONArray("categories")) ? 1 : 0;
                int priceMatch = literalContains(prices, price) ? 1 : 0;
                double score = saved * 10000 + cuisine * 1000 + priceMatch * 100
                        + (rating == null ? 0 : rating.doubleValue() * 10)
                        + Math.log10(1.0 + (reviews == null ? 0 : Math.min(1000000, reviews)));
                card.put("score", score).put("savedMatch", saved == 1).put("cuisineMatch", cuisine == 1)
                        .put("priceMatch", priceMatch == 1)
                        .put("rating", rating == null ? JSONObject.NULL : rating)
                        .put("reviewCount", reviews == null ? JSONObject.NULL : reviews);
                if (!photo.isEmpty()) media(card, "dining-" + ranked.size());
                ranked.add(card);
            } catch (Exception malformed) {
                // Drop malformed upstream candidates; never echo raw upstream data.
            }
        }
        // TakuBusinessProxy.call returns a JSON object only after HTTP 200.
        out.put("httpStatus", 200).put("candidateCount", candidates.size()).put("eligibleCount", ranked.size());
        ranked.sort((a, b) -> Double.compare(b.optDouble("score"), a.optDouble("score")));
        JSONArray cards = out.getJSONArray("cards");
        Set<String> pollNames = new HashSet<>();
        for (JSONObject card : ranked) {
            if (cards.length() == MAX_CARDS) break;
            if (groupMeal && !pollNames.add(normalize(card.getString("name")))) continue;
            if (out.toString().getBytes(StandardCharsets.UTF_8).length
                    + card.toString().getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) break;
            cards.put(card);
        }
        if (groupMeal && cards.length() == 1) return out.put("status", "insufficient_candidates");
        return out.put("status", cards.length() == 0 ? "no_candidates_or_unsupported_region" : "recommendations");
    }

    private static JSONObject boundary() throws JSONException {
        return new JSONObject().put("actionsPerformed", false).put("submitted", false);
    }

    private static JSONArray stringList(JSONObject args, String key, boolean priceOnly) throws IOException, JSONException {
        JSONArray list = args.has(key) ? args.optJSONArray(key) : new JSONArray();
        if (list == null || list.length() > (priceOnly ? 4 : 20)) throw new IOException("DINING_ARGUMENT_INVALID");
        JSONArray clean = new JSONArray();
        for (int i = 0; i < list.length(); i++) {
            String value = text(new JSONObject().put("value", list.get(i)), "value", 120, true);
            if (priceOnly && !value.matches("\\${1,4}")) throw new IOException("DINING_ARGUMENT_INVALID");
            clean.put(value);
        }
        return clean;
    }

    private static boolean cuisineMatch(JSONArray prefs, JSONArray categories) {
        if (categories == null) return false;
        for (int i = 0; i < Math.min(30, categories.length()); i++) {
            Object v = categories.opt(i);
            if (v instanceof JSONObject o && (contains(prefs, o.optString("title")) || contains(prefs, o.optString("alias"))
                    || contains(prefs, o.optString("name")) || contains(prefs, o.optString("category_filter")))) return true;
            if (v instanceof String s && contains(prefs, s)) return true;
        }
        return false;
    }

    private static void media(JSONObject card, String id) throws JSONException {
        String title = YelpBusinessResults.truncateSafe(card.getString("name"), 80);
        JSONObject block = new JSONObject().put("type", "block").put("id", id).put("kind", "media").put("title", title)
                .put("text", "Yelp · source-declared image").put("image", card.getString("image"))
                .put("url", card.getString("url")).put("config", new JSONObject().put("mediaType", "image"));
        JSONObject props = new JSONObject();
        for (String field : new String[]{"title", "text", "image", "url", "config"})
            props.put(field, new JSONObject().put("$state", "/data/blocksById/" + id + "/" + field));
        card.put("replyBlock", block).put("replyElement", new JSONObject().put("type", "element").put("id", id + "-view")
                .put("parent", "root").put("component", "MediaSurface").put("props", props));
    }

    private static String text(JSONObject object, String key, int max, boolean required) throws IOException {
        Object raw = object.opt(key);
        if ((raw == null || raw == JSONObject.NULL) && !required) return "";
        if (!(raw instanceof String s) || s.length() > max || s.codePoints().anyMatch(Character::isISOControl)
                || s.contains("://") || required && s.isBlank()) throw new IOException("DINING_ARGUMENT_INVALID");
        return s.strip();
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private static boolean literalContains(JSONArray values, String value) {
        for (int i = 0; i < values.length(); i++) if (value.equals(values.optString(i))) return true;
        return false;
    }

    private static boolean contains(JSONArray values, String name) {
        String norm = normalize(name);
        if (norm.isEmpty()) return false;
        for (int i = 0; i < values.length(); i++) if (norm.equals(normalize(values.optString(i)))) return true;
        return false;
    }
}
