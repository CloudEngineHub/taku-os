package org.agentos.memory;

import org.json.JSONException;
import org.json.JSONObject;
import java.util.regex.Pattern;

/** Shared by the Broker and Memory. Turn instructions apply to the entire message,
 * while only a short query may cross Binder for automatic retrieval. */
public record RecallRequest(String text, boolean skipMemory, boolean skipPreferences) {
    private static final int QUERY_LIMIT = 500;
    private static final String NEGATIVE = "(?:(?<![分特区])别|不要|不必|无需|不用|请勿|不)";
    private static final String SKIP_ZH = "(?:" + NEGATIVE + "(?:再|去|继续|自动)?"
            + "(?:使用|用|参考|考虑|根据|结合|依赖|读取|调用|调取|查找|查询|查看|检索|搜索|访问|提取|带入)"
            + "|不用|无需|不必|忽略|跳过)[^，,。！？!?；;\\n]{0,8}";
    private static final String SKIP_EN =
            "\\b(?:ignore|without|skip|don['’]t use|do not use)\\b[^,.!?;\\n]{0,24}\\b";
    // Consume “不要忽略” as a unit so its inner “忽略” cannot start an opt-out.
    // Continue looking for a separate instruction elsewhere in the same turn.
    private static final Pattern DIRECTIVE = Pattern.compile(
            NEGATIVE + "(?:再|去)?(?:忽略|忘记|忘了|跳过)|"
            + "\\b(?:don['’]t|do not)\\s+(?:ignore|forget|skip)\\b|"
            + "(?<memory>" + SKIP_ZH + "(?:记忆|历史记录)|" + SKIP_EN + "(?:memory|memories|history)\\b)|"
            + "(?<preferences>" + SKIP_ZH + "(?:偏好|习惯)|" + SKIP_EN + "preferences?\\b)",
            Pattern.CASE_INSENSITIVE);

    private static RecallRequest select(String full, boolean skipMemory, boolean skipPreferences) {
        var directives = DIRECTIVE.matcher(full);
        while (!skipMemory && directives.find()) {
            skipMemory = directives.group("memory") != null;
            skipPreferences |= directives.group("preferences") != null;
        }
        int end = Math.min(QUERY_LIMIT, full.length());
        if (end > 0 && Character.isHighSurrogate(full.charAt(end - 1))) end--;
        return new RecallRequest(skipMemory ? "" : full.substring(0, end).strip(), skipMemory, skipPreferences);
    }

    public static JSONObject forTurn(String prompt) throws JSONException {
        RecallRequest request = select(prompt, false, false);
        return new JSONObject().put("text", request.text).put("skipMemory", request.skipMemory)
                .put("skipPreferences", request.skipPreferences);
    }

    // Direct context calls can supply text without the Broker's precomputed flags.
    static RecallRequest read(JSONObject params) {
        return select(params.optString("text"), params.optBoolean("skipMemory"), params.optBoolean("skipPreferences"));
    }
}
