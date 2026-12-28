package org.agentos.lab;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shared Yelp Business search and legacy details projections. Never walk unrelated arrays (ads, reviews). */
final class YelpBusinessResults {
    private YelpBusinessResults() {}

    static List<JSONObject> rows(JSONObject response, int limit) {
        List<JSONObject> rows = new ArrayList<>();
        collect(response, rows, limit, 0);
        return rows;
    }

    private static void collect(Object value, List<JSONObject> rows, int limit, int depth) {
        if (depth > 5 || rows.size() >= limit) return;
        if (value instanceof JSONArray array) {
            for (int i = 0; i < array.length() && rows.size() < limit; i++)
                collect(array.opt(i), rows, limit, depth + 1);
        } else if (value instanceof JSONObject row) {
            if (row.has("business_search_result")) {
                // Basic results are businesses. Advanced results wrap each business with annotations.
                JSONArray results = row.optJSONArray("business_search_result");
                if (results == null) return;
                for (int i = 0; i < results.length() && rows.size() < limit; i++) {
                    JSONObject item = results.optJSONObject(i);
                    if (item != null && item.has("business")) item = item.optJSONObject("business");
                    if (item != null && item.opt("name") instanceof String) rows.add(item);
                }
            } else if (row.opt("name") instanceof String) rows.add(row);
            else for (String key : List.of("data", "businesses", "business", "results"))
                if (!row.isNull(key)) { collect(row.opt(key), rows, limit, depth + 1); break; }
        }
    }

    static Number rating(JSONObject row) {
        for (String key : List.of("unrounded_avg_rating", "avg_rating", "rating"))
            if (row.opt(key) instanceof Number n && Double.isFinite(n.doubleValue())
                    && n.doubleValue() >= 1 && n.doubleValue() <= 5) return n;
        return null;
    }

    static Integer reviewCount(JSONObject row) {
        if (row.opt("review_count") instanceof Number n && Double.isFinite(n.doubleValue())
                && n.doubleValue() >= 0 && n.doubleValue() <= Integer.MAX_VALUE
                && n.doubleValue() == n.intValue())
            return n.intValue();
        return null;
    }

    static String price(JSONObject row) {
        return firstNonBlank(row, "localized_price", "price");
    }

    static String address(JSONObject row) {
        JSONObject addresses = row.optJSONObject("addresses");
        JSONObject primary = addresses == null ? null : addresses.optJSONObject("primary_language");
        if (primary != null && primary.opt("long_form") instanceof String text) {
            String flattened = flattenLines(text);
            if (!flattened.isEmpty()) return flattened;
        }
        Object location = row.opt("location");
        JSONObject object = location instanceof JSONObject nested ? nested : row;
        List<String> lines = new ArrayList<>();
        JSONArray display = object.optJSONArray("display_address");
        if (display != null && display.length() <= 8) for (int i = 0; i < display.length(); i++) {
            if (display.opt(i) instanceof String line) {
                String flattened = flattenLines(line);
                if (!flattened.isEmpty()) lines.add(flattened);
            }
        }
        if (!lines.isEmpty()) return String.join(", ", lines);
        for (String key : List.of("formatted_address", "full_address")) {
            if (object.opt(key) instanceof String formatted) {
                String flattened = flattenLines(formatted);
                if (!flattened.isEmpty()) return flattened;
            }
        }
        String structured = streetAddress(object);
        if (!structured.isEmpty()) return structured;
        for (String key : List.of("full_address", "address")) {
            if (row.opt(key) instanceof String direct) {
                String flattened = flattenLines(direct);
                if (!flattened.isEmpty()) return flattened;
            }
        }
        return location instanceof String ? flattenLines((String) location) : "";
    }

    static String streetAddress(JSONObject location) {
        if (!(location.opt("address1") instanceof String street) || street.isBlank()) return "";
        List<String> lines = new ArrayList<>();
        lines.add(flattenLines(street));
        for (String key : List.of("address2", "address3", "city", "state", "zip", "zip_code", "country")) {
            if (location.opt(key) instanceof String line && !line.isBlank()) lines.add(flattenLines(line));
        }
        return String.join(", ", lines);
    }

    static String photo(JSONObject row, UnaryOperator<String> validate) {
        for (String key : List.of("photo_url", "image_url")) {
            String url = validate.apply(row.optString(key, ""));
            if (!url.isEmpty()) return url;
        }
        JSONArray photos = row.optJSONArray("photos");
        String id = firstNonBlank(row, "id", "business_id");
        if (photos != null) for (int i = 0; i < photos.length(); i++) {
            Object item = photos.opt(i);
            String candidate;
            if (item instanceof String url) candidate = url;
            else if (item instanceof JSONObject photo) {
                if (photo.has("business_id") && (id.isBlank() || !id.equals(photo.opt("business_id")))) continue;
                if (photo.optInt("width", 999) <= 2 || photo.optInt("height", 999) <= 2) continue;
                candidate = firstNonBlank(photo, "contentUrl", "url");
                // Yelp's share_url links to a page, not the image. Use the same size as photo_url.
                if (candidate.isBlank() && !id.isBlank() && id.equals(photo.opt("business_id"))
                        && photo.opt("url_prefix") instanceof String prefix && prefix.endsWith("/")
                        && photo.opt("url_suffix") instanceof String suffix && suffix.matches("\\.(jpg|jpeg|png|webp)"))
                    candidate = prefix + "ms" + suffix;
            } else continue;
            String url = validate.apply(candidate);
            if (!url.isEmpty()) return url;
        }
        return "";
    }

    static String firstNonBlank(JSONObject row, String... keys) {
        for (String key : keys) {
            if (row.opt(key) instanceof String value && !value.isBlank()) return value.strip();
        }
        return "";
    }

    static String publicYelpUrl(String value, boolean image) {
        if (value == null || value.isBlank() || value.length() > 2048
                || value.codePoints().anyMatch(Character::isISOControl)) return "";
        try {
            URI uri = URI.create(value.strip());
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null
                    || uri.getRawFragment() != null || uri.getPort() != -1 && uri.getPort() != 443 || host == null) return "";
            host = host.toLowerCase(Locale.ROOT);
            if (image ? !(host.equals("yelpcdn.com") || host.endsWith(".yelpcdn.com"))
                    : !(host.equals("yelp.com") || host.equals("www.yelp.com"))) return "";
            String ascii = normalizeHttpsScheme(uri.toASCIIString());
            return ascii.length() <= 500 ? ascii : "";
        } catch (Exception invalid) {
            return "";
        }
    }

    static String normalizeHttpsScheme(String ascii) {
        if (ascii.length() >= 8 && ascii.substring(0, 8).equalsIgnoreCase("https://")) {
            return "https://" + ascii.substring(8);
        }
        return ascii;
    }

    static String truncateSafe(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) return text == null ? "" : text;
        int end = maxChars;
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end);
    }

    private static String flattenLines(String text) {
        List<String> parts = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            String trimmed = line.strip();
            if (!trimmed.isEmpty()) parts.add(trimmed);
        }
        return String.join(", ", parts);
    }
}
