package org.agentos.lab;

import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

public final class YelpLookupTest {
    private static int checks;
    private static final String PAGE = "https://restaurant.example.org/branch";
    private static final String PHOTO = "https://images.example.org/dining.jpg";
    private static final String YELP_PHOTO = "https://s3-media0.fl.yelpcdn.com/bphoto/abc123/o.jpg";

    private static void check(boolean ok, String reason) {
        checks++;
        if (!ok) throw new AssertionError(reason);
    }

    private static TakuBusinessProxy proxyWith(TakuBusinessProxy.Transport transport) {
        return new TakuBusinessProxy(force -> TakuProxyRelay.TokenResult.ok("fixture-token"), transport);
    }

    private static String jsonld() {
        return "<script type='application/ld+json'>{\"@graph\":[{\"@type\":[\"Thing\",\"Restaurant\"],"
                + "\"name\":\"Cafe One\",\"image\":[{\"url\":\"/pixel.gif\",\"width\":1},"
                + "{\"contentUrl\":\"" + PHOTO + "\"}],\"openingHoursSpecification\":"
                + "[{\"dayOfWeek\":\"Monday\",\"opens\":\"11:00\",\"closes\":\"21:00\"}],"
                + "\"aggregateRating\":{\"ratingValue\":4.2,\"reviewCount\":12},"
                + "\"review\":[{\"reviewBody\":\"Published review\"}]}]}</script>";
    }

    private static JSONObject placeArgs(String name) throws Exception {
        return new JSONObject().put("name", name).put("location", "Example City");
    }

    private static void resetCacheAndThrottle() {
        RestaurantMetadataResolver.resetForTests();
    }

    private static void testProxyPathGuardAndErrors() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        TakuBusinessProxy proxy = proxyWith((method, uri, headers, timeout) -> {
            calls.incrementAndGet();
            check("GET".equals(method), "GET only");
            check("Bearer fixture-token".equals(headers.get("Authorization")), "bearer auth");
            if (uri.toString().contains("503")) return new TakuBusinessProxy.Response(503, "upstream-secret");
            if (uri.toString().contains("redact")) return new TakuBusinessProxy.Response(200, "{\"ok\":true,\"leak\":\"fixture-token\"}");
            return new TakuBusinessProxy.Response(200, "{\"business_search_result\":[]}");
        });

        for (String bad : List.of(
                "/service/yelp_business/status/upcheck",
                "/service/yelp_business/business/details/../other?x=1",
                "/service/yelp_business/search/search_by_term?q=a#frag",
                "/service/yelp_business/search/search_by_term?q=a b",
                "/service/other/path?x=1")) {
            try {
                proxy.call(bad, "GET");
                throw new AssertionError("Accepted disallowed path: " + bad);
            } catch (TakuBusinessProxy.Failure expected) {
                check("TAKU_PROXY_ARGUMENT_INVALID".equals(expected.getMessage()), "invalid path code: " + bad);
            }
        }
        try {
            proxy.call("/service/yelp_business/business/details?business_ids=abc", "POST");
            throw new AssertionError("Accepted POST");
        } catch (TakuBusinessProxy.Failure expected) {
            check("TAKU_PROXY_ARGUMENT_INVALID".equals(expected.getMessage()), "POST rejected");
        }
        check(calls.get() == 0, "invalid proxy calls never reach transport");

        try {
            proxy.call("/service/yelp_business/search/search_by_term?search_term=503", "GET");
            throw new AssertionError("503 must fail");
        } catch (TakuBusinessProxy.Failure expected) {
            check("TAKU_PROXY_UPSTREAM_UNAVAILABLE".equals(expected.getMessage()) && expected.status == 503,
                    "503 preserves exact HTTP status");
        }
        JSONObject redacted = proxy.call("/service/yelp_business/business/details?business_ids=redact", "GET");
        check("[redacted]".equals(redacted.getString("leak")), "access token redacted");
        // Consecutive dots in query string (e.g. "Cafe...") are allowed while path traversal before '?' is blocked
        JSONObject dottedQuery = proxy.call("/service/yelp_business/search/search_by_term?search_term=Cafe...&location=SF", "GET");
        check(dottedQuery.has("business_search_result"), "dots in query string allowed");
        try {
            proxy.call("/service/yelp_business/business/details?business_ids=abc", null);
            throw new AssertionError("Accepted null method");
        } catch (TakuBusinessProxy.Failure expected) {
            check("TAKU_PROXY_ARGUMENT_INVALID".equals(expected.getMessage()), "null method rejected without NPE");
        }
    }

    private static void testYelpBusinessResults() throws Exception {
        JSONObject payload = new JSONObject()
                .put("ad_business_search_result", new JSONArray()
                        .put(new JSONObject().put("name", "Sponsored Ad").put("id", "ad-1")))
                .put("business_search_result", new JSONArray()
                        .put(new JSONObject().put("business", new JSONObject()
                                .put("name", "Hog Island Oyster Co")
                                .put("business_id", "hog-1")
                                .put("unrounded_avg_rating", 4.63)
                                .put("avg_rating", 4.5)
                                .put("review_count", 7890)
                                .put("localized_price", "$$$")
                                .put("addresses", new JSONObject().put("primary_language",
                                        new JSONObject().put("long_form", "1 Ferry Bldg, San Francisco, CA 94111")))
                                .put("photos", new JSONArray()
                                        .put(new JSONObject().put("business_id", "other-biz").put("url", "https://s3-media0.fl.yelpcdn.com/bphoto/wrong/o.jpg"))
                                        .put(new JSONObject().put("business_id", "hog-1").put("url_prefix", "https://s3-media0.fl.yelpcdn.com/bphoto/hog1/").put("url_suffix", ".jpg"))))));

        List<JSONObject> rows = YelpBusinessResults.rows(payload, 20);
        check(rows.size() == 1 && "Hog Island Oyster Co".equals(rows.get(0).getString("name")),
                "organic wrapped business extracted and sponsored ads skipped");
        check(Math.abs(YelpBusinessResults.rating(rows.get(0)).doubleValue() - 4.63) < 0.001,
                "unrounded_avg_rating preferred over avg_rating");
        check(Integer.valueOf(7890).equals(YelpBusinessResults.reviewCount(rows.get(0))), "review_count parsed");
        check("$$$".equals(YelpBusinessResults.price(rows.get(0))), "localized_price parsed");
        check("1 Ferry Bldg, San Francisco, CA 94111".equals(YelpBusinessResults.address(rows.get(0))),
                "addresses.primary_language.long_form parsed");
        String photo = YelpBusinessResults.photo(rows.get(0), v -> v);
        check("https://s3-media0.fl.yelpcdn.com/bphoto/hog1/ms.jpg".equals(photo),
                "matching business_id url_prefix + ms + url_suffix synthesized");
        check(YelpBusinessResults.rating(new JSONObject().put("rating", 6.0)) == null, "out-of-range rating ignored");

        // Multiline long_form normalized to single line with ", "
        JSONObject multiline = new JSONObject().put("addresses", new JSONObject().put("primary_language",
                new JSONObject().put("long_form", "1 Ferry Bldg\r\nSan Francisco, CA 94111\n")));
        check("1 Ferry Bldg, San Francisco, CA 94111".equals(YelpBusinessResults.address(multiline)),
                "multiline long_form flattened without control chars");

        // Explicit "data": null falls through to "businesses"
        JSONObject nullData = new JSONObject().put("data", JSONObject.NULL)
                .put("businesses", new JSONArray().put(new JSONObject().put("name", "After Null")));
        check(YelpBusinessResults.rows(nullData, 10).size() == 1, "null data key does not hide businesses");

        // Uppercase HTTPS normalized to lowercase; >500-char expanded ASCII URL rejected; surrogate-safe truncation
        check("https://s3-media0.fl.yelpcdn.com/bphoto/1x1logo/o.jpg".equals(
                YelpBusinessResults.publicYelpUrl("HTTPS://s3-media0.fl.yelpcdn.com/bphoto/1x1logo/o.jpg", true)),
                "uppercase HTTPS normalized and Yelp CDN hash with 1x1logo accepted");
        check(YelpBusinessResults.publicYelpUrl("https://www.yelp.com/biz/" + "中".repeat(60), false).isEmpty(),
                "non-ASCII URL expanding past 500 chars rejected");
        String withEmoji = "A".repeat(79) + "\uD83C\uDF5C" + "Noodle";
        check(YelpBusinessResults.truncateSafe(withEmoji, 80).length() == 79,
                "surrogate pair not split at truncation boundary");
    }

    private static void testSinglePlaceResolver() throws Exception {
        // Public page parsing & unsafe photo rejection
        JSONObject parsed = RestaurantMetadataResolver.parsePage(jsonld(), PAGE, "Cafe One");
        check(PHOTO.equals(parsed.getString("photoUrl")), "JSON-LD extracts ImageObject and filters 1px pixel");
        check(parsed.getDouble("rating") == 4.2 && parsed.getInt("reviewCount") == 12, "JSON-LD rating and count");
        String og = "<META content='/real.jpg?a=1&amp;b=2' property='og:image'>";
        JSONObject openGraph = RestaurantMetadataResolver.parsePage(og, PAGE, "Cafe One");
        check("https://restaurant.example.org/real.jpg?a=1&b=2".equals(openGraph.getString("photoUrl")), "OG relative photo");
        check(!openGraph.has("rating"), "OG does not invent rating");
        check(RestaurantMetadataResolver.parsePage(jsonld(), PAGE, "Other Restaurant").getString("photoUrl").isEmpty(),
                "wrong restaurant rejected");
        check(RestaurantMetadataResolver.parsePage(jsonld() + jsonld(), PAGE, "Cafe One").getBoolean("needsBranchSelection"),
                "multiple JSON-LD branches not guessed");
        for (String invalid : List.of("http://images.example.org/real.jpg", "https://127.0.0.1/a.jpg",
                "https://localhost/a.jpg", "https://user:pass@images.example.org/a.jpg",
                "https://images.example.org/placeholder.png", "https://images.example.org/logo.png")) {
            check(RestaurantMetadataResolver.photoUrl(invalid, "").isEmpty(), "unsafe/placeholder rejected: " + invalid);
        }

        // Proxy lookup + turn-scoped dedupe + US state equivalence + replyBlock
        AtomicInteger proxyCalls = new AtomicInteger();
        List<String> requestedPaths = new ArrayList<>();
        TakuBusinessProxy proxy = proxyWith((method, uri, headers, timeout) -> {
            proxyCalls.incrementAndGet();
            requestedPaths.add(uri.getRawPath() + "?" + uri.getRawQuery());
            if (uri.toString().contains("business_url=")) {
                return new TakuBusinessProxy.Response(200, new JSONObject().put("business", new JSONObject()
                        .put("name", "Tartine Bakery")
                        .put("business_id", "tartine-sf")
                        .put("unrounded_avg_rating", 4.55)
                        .put("review_count", 9100)
                        .put("localized_price", "$$")
                        .put("categories", new JSONArray().put(new JSONObject().put("title", "Bakeries")))
                        .put("addresses", new JSONObject().put("primary_language",
                                new JSONObject().put("long_form", "600 Guerrero St\nSan Francisco, CA 94110")))
                        .put("photo_url", "https://s3-media0.fl.yelpcdn.com/bphoto/1x1logoHash/o.jpg")
                        .put("url", "https://www.yelp.com/biz/tartine-bakery-san-francisco")).toString());
            }
            return new TakuBusinessProxy.Response(200, new JSONObject().put("business_search_result", new JSONArray()
                    .put(new JSONObject()
                            .put("name", "Chez Panisse")
                            .put("id", "chez-berkeley")
                            .put("avg_rating", 4.4)
                            .put("review_count", 2500)
                            .put("price", "$$$$")
                            .put("categories", new JSONArray().put("Californian"))
                            .put("location", new JSONObject().put("city", "Berkeley").put("state", "CA")
                                    .put("address1", "1517 Shattuck Ave"))
                            .put("photo_url", YELP_PHOTO)
                            .put("url", "https://www.yelp.com/biz/chez-panisse-berkeley"))).toString());
        });

        resetCacheAndThrottle();
        RestaurantMetadataResolver resolver = new RestaurantMetadataResolver((u, t, b) -> {
            throw new AssertionError("public fetcher should not run when yelpFields or proxy succeeds");
        }, "", null, proxy);
        RestaurantMetadataResolver.YelpCalls turnCalls = new RestaurantMetadataResolver.YelpCalls();

        JSONObject first = resolver.resolve(new JSONObject()
                .put("name", "Chez Panisse")
                .put("location", "Berkeley, California")
                .put("yelpFields", new JSONArray().put("address").put("rating").put("priceRange").put("categories")), turnCalls);
        check("complete".equals(first.getJSONObject("yelpLookup").getString("status")), "US full state matches CA");
        check(first.getDouble("rating") == 4.4 && first.getInt("reviewCount") == 2500, "proxy rating and reviewCount");
        check(YELP_PHOTO.equals(first.getString("photoUrl")), "proxy photoUrl");
        check(first.has("replyBlock") && "media".equals(first.getJSONObject("replyBlock").getString("kind")),
                "replyBlock emitted for valid photo");

        // Repeat identical call in the same turn reuses proxy call without billing again
        JSONObject repeated = resolver.resolve(new JSONObject()
                .put("name", "Chez Panisse")
                .put("location", "Berkeley, California")
                .put("yelpFields", new JSONArray().put("rating")), turnCalls);
        check(proxyCalls.get() == 1 && repeated.getJSONArray("attempts").getJSONObject(0).optBoolean("reusedInTurn"),
                "identical proxy call reused within turn");

        // Verified Yelp /biz/ URL routes directly to /business/details
        JSONObject byUrl = resolver.resolve(new JSONObject()
                .put("name", "Tartine Bakery")
                .put("location", "San Francisco, CA")
                .put("url", "https://www.yelp.com/biz/tartine-bakery-san-francisco")
                .put("yelpFields", new JSONArray().put("rating").put("photoUrl")), turnCalls);
        check("complete".equals(byUrl.getJSONObject("yelpLookup").getString("status")), "Yelp /biz/ URL resolves via details with multiline address");
        check("https://s3-media0.fl.yelpcdn.com/bphoto/1x1logoHash/o.jpg".equals(byUrl.getString("photoUrl"))
                && byUrl.has("replyBlock"), "Yelp CDN hash containing 1x1logo preserved in dining_place and replyBlock");
        check(requestedPaths.get(1).startsWith("/service/yelp_business/business/details?business_url="),
                "verified Yelp URL hits details directly");

        // Non-Yelp proxy url/photoUrl rejected by dining_place trust boundary
        TakuBusinessProxy spoofedProxy = proxyWith((m, u, h, t) -> new TakuBusinessProxy.Response(200,
                new JSONObject().put("business", new JSONObject()
                        .put("name", "Spoofed Cafe").put("id", "spoof-1").put("rating", 4.5)
                        .put("location", new JSONObject().put("city", "Berkeley").put("state", "CA").put("address1", "10 Main St"))
                        .put("url", "https://evil.example.com/biz/spoof")
                        .put("photo_url", "https://evil.example.com/photo.jpg")).toString()));
        JSONObject spoofed = new RestaurantMetadataResolver((u, t, b) -> { throw new AssertionError("no public fetch"); }, "", null, spoofedProxy)
                .resolve(new JSONObject().put("name", "Spoofed Cafe").put("location", "Berkeley, CA")
                        .put("yelpFields", new JSONArray().put("rating")));
        check(spoofed.optString("yelpUrl").isEmpty() && spoofed.getString("photoUrl").isEmpty() && !spoofed.has("replyBlock"),
                "dining_place discards non-Yelp / non-YelpCDN proxy URLs");

        // Fallback to OSM + website when proxy is unavailable (503) and yelpFields omitted
        resetCacheAndThrottle();
        TakuBusinessProxy failingProxy = proxyWith((m, u, h, t) -> new TakuBusinessProxy.Response(503, ""));
        List<String> publicCalls = new ArrayList<>();
        RestaurantMetadataResolver fallbackResolver = new RestaurantMetadataResolver((url, timeout, bearer) -> {
            publicCalls.add(url);
            if (url.contains("yelp.com")) return new RestaurantMetadataResolver.Response(403, "DataDome", url);
            if (url.contains("nominatim")) {
                return new RestaurantMetadataResolver.Response(200,
                        "[{\"name\":\"Cafe One\",\"type\":\"restaurant\",\"display_name\":\"Example City\","
                                + "\"extratags\":{\"website\":\"" + PAGE + "\",\"opening_hours\":\"Mo-Fr 10:00-19:00\"}}]", url);
            }
            return new RestaurantMetadataResolver.Response(200, og, url);
        }, "", null, failingProxy);
        JSONObject fallback = fallbackResolver.resolve(placeArgs("Cafe One").put("url", "https://www.yelp.com/biz/cafe-one"));
        check(publicCalls.size() == 3, "proxy 503 falls back cleanly to public page -> OSM -> website");
        check("osm_website_og".equals(fallback.getString("photoSource")), "public website photo recovered");
        check("needs_app".equals(fallback.getJSONObject("yelpLookup").getString("status")),
                "OSM fallback never claims Yelp facts are verified");
        check(fallback.getJSONArray("attempts").getJSONObject(0).getInt("status") == 503,
                "proxy 503 status recorded in attempts");

        // Timeout budget stays bounded
        resetCacheAndThrottle();
        long start = System.nanoTime();
        JSONObject timedOut = new RestaurantMetadataResolver((u, t, b) -> {
            Thread.sleep(5000);
            return null;
        }, "", null, null).resolve(placeArgs("Cafe One").put("url", PAGE));
        check((System.nanoTime() - start) / 1_000_000 < 3800, "public fetch deadline bounded");
        check("timeout".equals(timedOut.getJSONArray("attempts").getJSONObject(0).getString("result")), "timeout recorded");
    }

    private static void testNearbyLookup() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        List<URI> uris = new ArrayList<>();
        TakuBusinessProxy proxy = proxyWith((method, uri, headers, timeout) -> {
            calls.incrementAndGet();
            uris.add(uri);
            if (uri.toString().contains("Empty+City")) {
                return new TakuBusinessProxy.Response(200, "{\"business_search_result\":[]}");
            }
            if (uri.toString().contains("Down+City")) {
                return new TakuBusinessProxy.Response(503, "service_down_raw_body");
            }
            if (uri.toString().contains("Group+City")) {
                JSONArray branches = new JSONArray();
                String[] names = {"Cafe", "CAFE", "Cafe", "Bistro"};
                int count = uri.toString().contains("Small+Group") ? 3 : 4;
                for (int i = 0; i < count; i++) {
                    branches.put(new JSONObject().put("business", new JSONObject()
                            .put("name", names[i]).put("business_id", "branch-" + i)
                            .put("location", new JSONObject().put("address1", i + " Main St").put("city", "Group City"))));
                }
                return new TakuBusinessProxy.Response(200, new JSONObject().put("business_search_result", branches).toString());
            }
            JSONArray results = new JSONArray()
                    .put(new JSONObject().put("business", new JSONObject()
                            .put("name", "Closed Place").put("business_id", "closed-1").put("is_closed", true)
                            .put("unrounded_avg_rating", 4.9).put("review_count", 500)
                            .put("addresses", new JSONObject().put("primary_language", new JSONObject().put("long_form", "1 Ferry Bldg, San Francisco, CA")))))
                    .put(new JSONObject().put("business", new JSONObject()
                            .put("name", "No Address").put("business_id", "noaddr-1").put("unrounded_avg_rating", 4.8)))
                    .put(new JSONObject().put("business", new JSONObject()
                            .put("name", "Hog Island Oyster Co").put("id", JSONObject.NULL).put("business_id", "hog-1")
                            .put("unrounded_avg_rating", 4.62).put("review_count", 7800).put("localized_price", "$$$")
                            .put("categories", new JSONArray().put(new JSONObject().put("title", "Seafood")))
                            .put("addresses", new JSONObject().put("primary_language", new JSONObject().put("long_form", "1 Ferry Bldg\nSan Francisco, CA 94111")))
                            .put("url", "https://www.yelp.com/biz/hog-island-oyster-co-san-francisco")
                            .put("photos", new JSONArray().put(new JSONObject().put("business_id", "hog-1")
                                    .put("url_prefix", "https://s3-media0.fl.yelpcdn.com/bphoto/hog1/").put("url_suffix", ".jpg")))))
                    .put(new JSONObject().put("business", new JSONObject()
                            .put("name", "Slanted Door").put("business_id", "slanted-1")
                            .put("avg_rating", 4.3).put("review_count", 4100).put("price", "$$$")
                            .put("categories", new JSONArray().put(new JSONObject().put("title", "Vietnamese")))
                            .put("location", new JSONObject().put("display_address", new JSONArray().put("1 Ferry Bldg").put("San Francisco, CA")))
                            .put("url", "https://www.yelp.com/biz/the-slanted-door-san-francisco")
                            .put("photo_url", "https://s3-media0.fl.yelpcdn.com/bphoto/slanted1/o.jpg")))
                    .put(new JSONObject().put("business", new JSONObject()
                            .put("name", "La Mar Cebicheria").put("business_id", "lamar-1")
                            .put("rating", 4.5).put("review_count", 5200).put("price", "$$$")
                            .put("categories", new JSONArray().put(new JSONObject().put("title", "Seafood")))
                            .put("location", new JSONObject().put("formatted_address", "Pier 1.5, San Francisco, CA"))
                            .put("url", "https://evil.example.com/biz/fake")
                            .put("photo_url", "https://evil.example.com/fake.jpg")))
                    .put(new JSONObject().put("business", new JSONObject()
                            .put("name", "Saved Bistro").put("business_id", "saved-1")
                            .put("rating", 4.1).put("review_count", 120).put("price", "$$")
                            .put("location", new JSONObject().put("address1", "10 Embarcadero").put("city", "San Francisco").put("state", "CA"))
                            .put("url", "https://www.yelp.com/biz/saved-bistro")
                            .put("photo_url", YELP_PHOTO)));
            return new TakuBusinessProxy.Response(200, new JSONObject()
                    .put("ad_business_search_result", new JSONArray().put(new JSONObject().put("name", "Ad Place").put("id", "ad-9")))
                    .put("business_search_result", results).toString());
        });

        YelpNearbyLookup lookup = new YelpNearbyLookup(proxy);
        RestaurantMetadataResolver.YelpCalls turnCalls = new RestaurantMetadataResolver.YelpCalls();

        // Mainland China short-circuits without any paid network call
        JSONObject cn = lookup.search(new JSONObject().put("area", "Shanghai, China").put("countryCode", "CN"), turnCalls);
        check("unsupported_region".equals(cn.getString("status")) && calls.get() == 0,
                "CN returns unsupported_region without calling proxy");

        // Reject coordinates, street numbers, URLs, and unknown fields before hitting network
        for (JSONObject bad : List.of(
                new JSONObject().put("area", "37.7955, -122.3937"),
                new JSONObject().put("area", "1 Ferry Building, San Francisco"),
                new JSONObject().put("area", "https://maps.google.com/?q=sf"),
                new JSONObject().put("area", "Ferry Building, San Francisco").put("eventId", "ev-1"),
                new JSONObject().put("area", "Ferry Building, San Francisco").put("countryCode", "USA"),
                new JSONObject().put("area", "Ferry Building, San Francisco").put("prices", new JSONArray().put("cheap")))) {
            try {
                lookup.search(bad, turnCalls);
                throw new AssertionError("Accepted invalid dining_nearby args: " + bad);
            } catch (IOException expected) {
                check(expected.getMessage().equals("DINING_COARSE_AREA_REQUIRED")
                        || expected.getMessage().equals("DINING_ARGUMENT_INVALID"),
                        "expected validation error, got: " + expected.getMessage());
            }
        }
        check(calls.get() == 0, "invalid dining_nearby calls never hit transport");

        // Valid ranked search (savedNames + cuisines) returns top 3 valid cards with ratings, photos, replyBlocks
        JSONObject ok = lookup.search(new JSONObject()
                .put("area", "Ferry Building, San Francisco, CA")
                .put("countryCode", "US")
                .put("cuisines", new JSONArray().put("Seafood"))
                .put("savedNames", new JSONArray().put("Saved Bistro")), turnCalls);
        check("recommendations".equals(ok.getString("status")), "status is recommendations");
        check(ok.getInt("httpStatus") == 200 && ok.getInt("candidateCount") == 6 && ok.getInt("eligibleCount") == 4,
                "counts exclude closed/no-address and ads");
        JSONArray cards = ok.getJSONArray("cards");
        check(cards.length() == 3, "bounded to top 3 cards");
        check("Saved Bistro".equals(cards.getJSONObject(0).getString("name")), "savedNames boosts rank #1");
        check("Hog Island Oyster Co".equals(cards.getJSONObject(1).getString("name")), "cuisine + rating ranks #2");
        check("https://s3-media0.fl.yelpcdn.com/bphoto/hog1/ms.jpg".equals(cards.getJSONObject(1).getString("photoUrl")),
                "nearby search synthesizes Yelp CDN photo");
        check(cards.getJSONObject(1).has("replyBlock") && cards.getJSONObject(1).has("replyElement"),
                "valid photo produces replyBlock and replyElement");
        check("La Mar Cebicheria".equals(cards.getJSONObject(2).getString("name"))
                && cards.getJSONObject(2).getString("url").isEmpty()
                && cards.getJSONObject(2).getString("photoUrl").isEmpty()
                && !cards.getJSONObject(2).has("replyBlock"),
                "non-Yelp / non-YelpCDN URLs discarded cleanly");
        check(uris.get(0).toString().contains("search_term=Seafood+restaurants"), "first cuisine prepends search_term");

        // Identical search in same turn reuses paid call
        lookup.search(new JSONObject()
                .put("area", "Ferry Building, San Francisco, CA")
                .put("countryCode", "US")
                .put("cuisines", new JSONArray().put("Seafood"))
                .put("savedNames", new JSONArray().put("Saved Bistro")), turnCalls);
        check(calls.get() == 1, "identical nearby search reused within turn");

        JSONObject group = new JSONObject().put("area", "Group City").put("groupMeal", true);
        JSONObject poll = lookup.search(group, turnCalls);
        JSONArray options = poll.getJSONArray("cards");
        check("recommendations".equals(poll.getString("status")) && options.length() == 2
                && "branch-3".equals(options.getJSONObject(1).getString("yelpBusinessId"))
                && "3 Main St, Group City".equals(options.getJSONObject(1).getString("address")),
                "group search skips duplicate poll names before the card limit, without requiring photos");
        check(lookup.search(new JSONObject().put("area", "Group City"), turnCalls).getJSONArray("cards").length() == 3
                && calls.get() == 2, "ordinary results retain branches and reuse the same paid call");
        JSONObject few = lookup.search(group.put("area", "Small Group City"), turnCalls);
        check("insufficient_candidates".equals(few.getString("status")) && few.getJSONArray("cards").length() == 1,
                "one distinct restaurant requires fallback");

        // HTTP 200 empty list reports httpStatus=200 and candidateCount=0
        JSONObject empty = lookup.search(new JSONObject().put("area", "Empty City, US").put("groupMeal", true).put("countryCode", "US"), turnCalls);
        check("no_candidates_or_unsupported_region".equals(empty.getString("status"))
                && empty.getInt("httpStatus") == 200
                && empty.getInt("candidateCount") == 0 && empty.getInt("eligibleCount") == 0,
                "empty 200 distinct from proxy failure");

        // HTTP 503 reports httpStatus=503, code=DINING_PROXY_UNAVAILABLE, no retry, no raw upstream body leak
        int before503 = calls.get();
        JSONObject down = lookup.search(new JSONObject().put("area", "Down City, US").put("groupMeal", true).put("countryCode", "US"), turnCalls);
        check("unavailable".equals(down.getString("status"))
                && "DINING_PROXY_UNAVAILABLE".equals(down.getString("code"))
                && down.getInt("httpStatus") == 503
                && !down.has("candidateCount")
                && !down.toString().contains("service_down_raw_body")
                && calls.get() == before503 + 1,
                "503 returns structured unavailable with httpStatus=503 and single attempt");

        AtomicInteger timeouts = new AtomicInteger();
        YelpNearbyLookup slow = new YelpNearbyLookup(proxyWith((method, uri, headers, timeout) -> {
            check(timeout > 15000 && timeout <= 45000, "bounded cold search budget");
            timeouts.incrementAndGet();
            throw new java.net.SocketTimeoutException("private transport detail");
        }));
        JSONObject delayed = new JSONObject().put("area", "Slow City").put("groupMeal", true);
        JSONObject lost = slow.search(delayed, turnCalls);
        slow.search(delayed, turnCalls);
        check("timeout".equals(lost.getString("reason")) && !lost.getBoolean("retryable")
                && !lost.toString().contains("private transport detail") && timeouts.get() == 1,
                "timeout does not repeat a potentially billed query");

        // Schema parity check: prices declares exact allowed enum
        JSONArray priceEnum = YelpNearbyLookup.schema().getJSONObject("prices").getJSONObject("items").getJSONArray("enum");
        check(priceEnum.length() == 4 && "$".equals(priceEnum.getString(0)) && "$$$$".equals(priceEnum.getString(3)),
                "dining_nearby prices schema declares $..$$$$ enum");
    }

    public static void main(String[] args) throws Exception {
        testProxyPathGuardAndErrors();
        testYelpBusinessResults();
        testSinglePlaceResolver();
        testNearbyLookup();
        System.out.println("YelpLookupTest: " + checks + " checks passed");
    }
}
