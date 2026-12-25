package org.agentos.assistant;

import org.json.*;

import java.time.*;
import java.util.*;

/**
 * The receipt of a dining event saved in Google Calendar, drawn by the built-in {@code
 * dining-calendar} NSH project; both native Home and Agents read this exact card.
 */
final class DiningBookingCalendarCard {
    private static final String[] WEEKDAYS = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};

    private DiningBookingCalendarCard() {}

    static JSONObject calendar(JSONObject meal, long now) throws Exception {
        String id = "dining.calendar." + meal.getString("id");
        JSONObject action =
                new JSONObject()
                        .put("label", "View event")
                        .put(
                                "intent",
                                new JSONObject()
                                        .put("type", "open-app")
                                        .put("package", "com.google.android.calendar")
                                        .put(
                                                "uri",
                                                "content://com.android.calendar/events/"
                                                        + meal.getLong("eventId")));
        return new JSONObject()
                .put("schema", "taku.feed-card/1")
                .put("id", id)
                .put(
                        "source",
                        new JSONObject()
                                .put("id", "agent")
                                .put("app", "Google Calendar")
                                .put("package", "com.google.android.calendar"))
                .put("layout", new JSONObject().put("span", "full").put("surface", "card"))
                .put("rank", 999999)
                .put("createdAt", now)
                .put("expiresAt", meal.getLong("end") + 24 * 60 * 60_000L)
                .put("pinned", false)
                .put(
                        "summary",
                        meal.getString("restaurant")
                                + " · "
                                + DiningBookingCalendarPolicy.when(meal)
                                + " · Added to Google Calendar")
                .put(
                        "pin",
                        new JSONObject()
                                .put("label", "Dining event")
                                .put(
                                        "icon",
                                        new JSONObject()
                                                .put("kind", "image")
                                                .put("src", "asset:feed/icons/check.svg")))
                .put("actions", new JSONObject().put("open-calendar", action))
                .put(
                        "ui",
                        new JSONObject()
                                .put("catalog", "taku-nsh-1")
                                .put(
                                        "project",
                                        new JSONObject()
                                                .put("presentationRef", "feed:" + id)
                                                .put("projectId", "taku.dining.calendar")
                                                .put("projectRevision", 1)
                                                .put("artifactKey", "taku-dining-calendar-v1")
                                                .put("params", params(meal))));
    }

    /** What the project draws: the event's week, Sunday first, and the event itself. */
    private static JSONObject params(JSONObject meal) throws Exception {
        LocalDate date =
                LocalDate.of(meal.getInt("year"), meal.getInt("month"), meal.getInt("day"));
        LocalDate sunday = date.minusDays(date.getDayOfWeek().getValue() % 7);
        JSONArray days = new JSONArray();
        for (int i = 0; i < WEEKDAYS.length; i++) {
            LocalDate day = sunday.plusDays(i);
            days.put(
                    new JSONObject()
                            .put("weekday", WEEKDAYS[i])
                            .put("day", day.getDayOfMonth())
                            .put("selected", day.equals(date)));
        }
        LocalTime start = LocalTime.of(meal.getInt("hour"), meal.getInt("minute"));
        LocalTime end = start.plusMinutes(90);
        return new JSONObject()
                .put("month", date.getYear() + " / " + date.getMonthValue())
                .put("days", days)
                .put("restaurant", meal.getString("restaurant"))
                .put(
                        "time",
                        String.format(
                                Locale.ROOT,
                                "%02d:%02d – %02d:%02d · %d guests",
                                start.getHour(),
                                start.getMinute(),
                                end.getHour(),
                                end.getMinute(),
                                meal.getInt("partySize")))
                .put("address", meal.getString("address"));
    }
}
