package org.agentos.nshgenui;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.json.JSONObject;

/** What the user set in a card is still there when its surface comes back to it. */
public final class CardStatesTest {
    private static final long NEVER = 3_600_000L;
    private static final String REF = "panel:habits";

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void eventually(BooleanSupplier met, String message) throws InterruptedException {
        for (long end = System.currentTimeMillis() + 5_000L; !met.getAsBoolean(); Thread.sleep(5)) check(System.currentTimeMillis() < end, message);
    }

    private static JSONObject ticks(int bits) { return new JSONObject().put("bits", bits); }

    /** The bits a session of {@code project} starts with, or -1 when nothing is restored. */
    private static int restored(CardStates states, String ref, String project) {
        JSONObject params = new JSONObject();
        CardStates.Saved saved = states.restore(ref, project, params);
        check((saved != null) == params.has("state"), "the project is given exactly what is restored");
        return saved == null ? -1 : params.getJSONObject("state").getInt("bits");
    }

    private static void theNextSessionSeesWhatIsNotWrittenYet(File directory) {
        CardStates states = new CardStates(directory, NEVER);
        check(restored(states, REF, "proj-1") == -1, "nothing was reported");
        states.save(REF, "proj-1", 1L, 7L, ticks(5));
        states.save(REF, "proj-1", 1L, 8L, ticks(6));
        check(restored(states, REF, "proj-1") == 6, "the latest report");
        check(states.restore(REF, "proj-1", new JSONObject()).getRevision() == 8L, "its revision goes on from there");
        check(!directory.exists(), "a report is not written while more may come");
    }

    private static void aNewProcessReadsWhatWasFlushed(File directory) throws InterruptedException {
        CardStates before = new CardStates(directory, NEVER);
        before.save(REF, "proj-1", 3L, 4L, ticks(9));
        before.flush(REF);
        File file = new File(directory, "panel_habits.json");
        eventually(file::isFile, "flushing does not wait for the delay");
        CardStates after = new CardStates(directory, NEVER);
        check(restored(after, REF, "proj-1") == 9, "restored from the file");
        check(directory.list().length == 1, "no staged file is left behind");
        after.flush("panel:never-reported");
    }

    private static void aLaterReportIsWrittenToo(File directory) throws InterruptedException {
        CardStates states = new CardStates(directory, 1L);
        for (int bits = 1; bits <= 200; bits++) states.save(REF, "proj-1", 1L, bits, ticks(bits));
        eventually(() -> restored(new CardStates(directory, NEVER), REF, "proj-1") == 200, "the last of many reports is the one kept");
    }

    private static void aStateStaysWithItsProjectAndPresentation(File directory) throws InterruptedException {
        CardStates states = new CardStates(directory, NEVER);
        states.save(REF, "proj-1", 1L, 1L, ticks(5));
        check(restored(states, REF, "proj-2") == -1, "another project starts afresh");
        check(restored(states, "panel:other", "proj-1") == -1, "so does the same project elsewhere");
        String shared = "feed:" + "x".repeat(120);
        states.save(shared + "1", "proj-1", 1L, 1L, ticks(5));
        states.flush(shared + "1");
        eventually(() -> restored(new CardStates(directory, NEVER), shared + "1", "proj-1") == 5, "a long name is cut");
        check(restored(new CardStates(directory, NEVER), shared + "2", "proj-1") == -1, "two refs with one file name are told apart");
    }

    private static void whatTheCallerGivesComesFirst(File directory) {
        CardStates states = new CardStates(directory, NEVER);
        states.save(REF, "proj-1", 1L, 1L, ticks(5));
        JSONObject given = new JSONObject().put("state", ticks(1));
        check(states.restore(REF, "proj-1", given) == null && given.getJSONObject("state").getInt("bits") == 1, "the caller's state is used");
        JSONObject empty = new JSONObject().put("city", "Tokyo").put("state", new JSONObject());
        check(states.restore(REF, "proj-1", empty) != null && empty.getJSONObject("state").getInt("bits") == 5 && empty.getString("city").equals("Tokyo"), "an empty one is none");
    }

    private static void remindersAreNeverKept(File directory) throws InterruptedException {
        CardStates states = new CardStates(directory, 0L);
        String reminder = CardStates.REMINDER_CARDS + "gmail.x";
        states.save(reminder, "proj-1", 1L, 1L, new JSONObject().put("bits", 1).put("draft", "PRIVATE-MAIL"));
        states.flush(reminder);
        states.save(REF, "proj-1", 1L, 1L, ticks(5));
        eventually(() -> new File(directory, "panel_habits.json").isFile(), "another card is kept");
        check(restored(states, reminder, "proj-1") == -1 && directory.list().length == 1, "mail text stays in the card");
    }

    private static void aBrokenFileIsNoState(File directory) throws Exception {
        Files.createDirectories(directory.toPath());
        Files.writeString(directory.toPath().resolve("panel_habits.json"), "{\"state\":");
        check(restored(new CardStates(directory, NEVER), REF, "proj-1") == -1, "the project starts afresh");
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("taku-card-states");
        try {
            theNextSessionSeesWhatIsNotWrittenYet(root.resolve("1").toFile());
            aNewProcessReadsWhatWasFlushed(root.resolve("2").toFile());
            aLaterReportIsWrittenToo(root.resolve("3").toFile());
            aStateStaysWithItsProjectAndPresentation(root.resolve("4").toFile());
            whatTheCallerGivesComesFirst(root.resolve("5").toFile());
            remindersAreNeverKept(root.resolve("6").toFile());
            aBrokenFileIsNoState(root.resolve("7").toFile());
        } finally {
            try (Stream<Path> all = Files.walk(root)) {
                for (Path file : all.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
        System.out.println("CardStatesTest passed");
    }
}
