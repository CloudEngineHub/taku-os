package org.agentos.notebook;

import java.io.IOException;
import org.json.JSONObject;

public final class NotebookSidekickTest {
    private static final String IMAGE = "content://media/external_primary/images/media/12";

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    private interface Attempt { void run() throws Exception; }

    private static void rejects(String code, Attempt action) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected " + code);
        } catch (IOException failure) {
            check(code.equals(failure.getMessage()));
        }
    }

    private static JSONObject plan(String handler, String pkg) throws Exception {
        return new JSONObject().put("handler", handler).put("packageName", pkg).put("appLabel", "Source")
                .put("imageUri", IMAGE).put("capturedAt", 5000).put("targetLanguage", "fr-FR");
    }

    public static void main(String[] args) throws Exception {
        String reader = "org.example.reader";
        for (String op : new String[]{"SHARE", "EDIT"}) {
            for (String pkg : new String[]{"com.discord", "com.instagram.android", "com.twitter.android"}) {
                var action = NotebookSidekick.parse(plan(op, pkg), 6000, true);
                check(action.intentAction().equals(op.equals("SHARE") ? "send" : "edit") && IMAGE.equals(action.uri()));
            }
            rejects("NOTEBOOK_ACTION_UNAVAILABLE", () -> NotebookSidekick.parse(plan(op, reader), 6000, true));
        }
        check(IMAGE.equals(NotebookSidekick.parse(plan("SAVE", reader), 6000, true).uri()));
        rejects("SIDEKICK_SELECTION_EXPIRED", () -> NotebookSidekick.parse(plan("SAVE", reader), 65001, true));
        rejects("SIDEKICK_SELECTION_EXPIRED", () -> NotebookSidekick.parse(plan("SAVE", reader), 6000, false));
        rejects("SIDEKICK_SELECTION_EXPIRED", () -> NotebookSidekick.parse(
                plan("SAVE", reader).put("imageUri", "file:///secret"), 6000, true));
        rejects("NOTEBOOK_ACTION_UNAVAILABLE", () -> NotebookSidekick.parse(plan("UNKNOWN", reader), 6000, true));
        var ocr = NotebookSidekick.parse(plan("EXTRACT", reader), 6000, true);
        check(ocr.readImage(prompt -> {
            check(prompt.startsWith("Transcribe"));
            return "  line 1\nline 2  ";
        }, 2000).getString("extractedText").equals("line 1\nline 2"));
        var translation = NotebookSidekick.parse(plan("TRANSLATE", reader), 6000, true);
        check(translation.readImage(prompt -> {
            check(prompt.contains("fr-FR"));
            return "bonjour";
        }, 2000).getString("translation").equals("bonjour"));
        rejects("NO_TEXT", () -> ocr.readImage(prompt -> "[NO_TEXT]", 2000));
        rejects("AI_DISABLED", () -> ocr.readImage(prompt -> { throw new IOException("System AI is paused"); }, 2000));
        rejects("PERMISSION_DENIED", () -> ocr.readImage(prompt -> { throw new SecurityException(); }, 2000));
        rejects("AI_TIMEOUT", () -> ocr.readImage(prompt -> { Thread.sleep(10000); return "late"; }, 20));
        System.out.println("NotebookSidekickTest: image binding, actions, access, OCR and timeout passed");
    }
}
