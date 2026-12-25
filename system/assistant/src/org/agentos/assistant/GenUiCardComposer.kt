package org.agentos.assistant

import org.agentos.genui.GenUiToolchain
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Has the Agent design the body of a Home Feed card that a system service published without one
 * (`ui.brief`). The model is told what the card is for, what its data is called and which actions it
 * has, never what the card says: the project reads that from `host.params` on the phone. It can
 * therefore change neither the card's text nor its actions, and the design stays good for new data.
 *
 * [ask] is the Broker's UI model, which adds the authoring rules (`GenUiGuide`) for this catalog;
 * [submit] compiles and binds a project; [shown] reads what a presentation is bound to.
 */
internal class GenUiCardComposer(
    private val ask: (JSONObject) -> JSONObject,
    private val submit: (JSONObject) -> JSONObject,
    private val shown: (String) -> JSONObject,
) {
    private class Refused(message: String) : Exception(message)

    /** Answers the compiled project, or fails with [DESIGN_REFUSED] or the code of what may pass. */
    fun compose(input: JSONObject, digest: (String) -> String): JSONObject {
        val cardId = input.optString("cardId")
        val brief = input.optString("brief").trim()
        val data = input.optJSONObject("data")
        val actions = input.optJSONArray("actions")
        if (!CARD_ID.matches(cardId) || brief.isEmpty() || data == null || actions == null) throw IOException("INVALID_ARGUMENT")
        val prompt = JSONObject().put("purpose", brief).put("params", data).put("actions", actions).toString(1)
        if (prompt.length > MAX_PROMPT) throw IOException("INVALID_ARGUMENT")
        val ref = "feed:$cardId"
        if (!COMPOSING.add(ref)) throw IOException("BUSY")
        try {
            // One project for each card and design, so asking again finds what was already made for it.
            val projectId = "card-" + digest("$cardId\n$prompt").take(24)
            return designed(ref, projectId) ?: design(ref, projectId, prompt, actions)
        } finally {
            COMPOSING.remove(ref)
        }
    }

    private fun designed(ref: String, projectId: String): JSONObject? {
        val view = shown(ref)
        if (view.optString("projectId") != projectId) return null
        val revision = view.getLong("projectRevision")
        return try {
            compiled(submission(ref, revision, JSONObject().put("projectId", projectId).put("projectRevision", revision)))
        } catch (_: Refused) {
            null
        }
    }

    private fun design(ref: String, projectId: String, prompt: String, actions: JSONArray): JSONObject {
        var complaint = ""
        repeat(ATTEMPTS) {
            val reply = ask(
                JSONObject().put("op", "ui").put("instructions", INSTRUCTIONS + complaint).put("prompt", prompt).put("catalogVersion", CATALOG),
            )
            complaint = try {
                val project = project(reply.optString("text"), actions).put("projectId", projectId)
                return compiled(submission(ref, shown(ref).optLong("projectRevision", 0L), project))
            } catch (refused: Refused) {
                "\nYour last project was refused: ${refused.message.orEmpty().take(MAX_COMPLAINT)}\nReturn the whole corrected project."
            }
        }
        throw IOException(DESIGN_REFUSED)
    }

    private fun submission(ref: String, expectedRevision: Long, project: JSONObject) = submit(
        JSONObject().put("requestId", "compose-" + java.util.UUID.randomUUID()).put("presentationRef", ref).put("skipAutoPublish", true)
            .put("expectedProjectRevision", expectedRevision).put("project", project),
    )

    private fun compiled(build: JSONObject): JSONObject {
        if (build.optString("state") == "compiled") {
            return JSONObject().put("presentationRef", build.getString("presentationRef")).put("projectId", build.getString("projectId"))
                .put("projectRevision", build.getLong("projectRevision")).put("artifactKey", build.getString("artifactKey"))
        }
        val diagnostics = build.optJSONObject("diagnostics")
        val code = diagnostics?.optString("code").orEmpty().ifEmpty { "CANCELLED" }
        if (GenUiToolchain.mayPass(code)) throw IOException(code)
        throw Refused("$code: ${diagnostics?.optString("message")}")
    }

    /** The project in the model's answer; the card's actions must all be reachable from it. */
    private fun project(text: String, actions: JSONArray): JSONObject {
        val project = try {
            JSONObject(text.trim()).getJSONObject("project")
        } catch (_: JSONException) {
            throw Refused("the answer is not one JSON object with a project")
        }
        val files = project.optJSONObject("files") ?: throw Refused("project.files is missing")
        val entry = project.optString("entry").ifBlank { "App.tsx" }
        if (files.optString(entry).isBlank()) throw Refused("project.files has no $entry")
        val source = files.keys().asSequence().joinToString("\n") { files.optString(it) }
        val generic = LABELS_BY_ACTION.containsMatchIn(source)
        for (i in 0 until actions.length()) {
            val id = actions.getJSONObject(i).getString("id")
            if ("taku.action" !in source || (!generic && !Regex("[\"'`]${Regex.escape(id)}[\"'`]").containsMatchIn(source))) {
                throw Refused("""no button calls host.call("taku.action", { actionId: "$id" })""")
            }
        }
        return JSONObject().put("entry", entry).put("files", files).put("purpose", project.optString("purpose").trim().take(120))
            .put("reusable", false)
    }

    companion object {
        /** The model had its attempts and none could be used; asking again at once would only repeat it. */
        const val DESIGN_REFUSED = "DESIGN_REFUSED"
        private const val CATALOG = "taku-nsh-1"
        private const val ATTEMPTS = 2
        private const val MAX_PROMPT = 8_000
        private const val MAX_COMPLAINT = 2_000
        private val CARD_ID = Regex("^[A-Za-z0-9._:-]{1,96}$")
        private val COMPOSING = ConcurrentHashMap.newKeySet<String>()
        /** A button for each of `host.params.actions` reaches them all. */
        private val LABELS_BY_ACTION = Regex("Object\\.(?:keys|entries)\\([\\s\\S]{0,80}?\\bactions\\b")

        private val INSTRUCTIONS = """
            Design the body of one Home Feed card as an on-device NSH TSX project, using taku-ui and NSH primitives.
            The prompt gives the card's purpose, the names and types of its data in host.params, and its actions. You are not given the values.
            - Read every value from host.params while the card runs. Write no sample value and invent no fact, name or number.
            - Any value can be missing or empty, a text can be long and in any language, a list can have any length: leave out what is absent and let text wrap.
            - Do not write words of your own that the data already carries. The card's frame has no title, so put the most useful value first.
            - Give every action one button. Its label is host.params.actions[id].label; pressing it runs host.call("taku.action", { actionId: id }). The main action comes last.
            - Keep the data in a signal and replace it when host.on("taku.data", (message) => ...) brings message.data.
            - Once, call host.call("taku.ready", { state: {...what is shown...}, operations: [] }).
            - The card is about 340 wide and grows with its content: no fixed height and no scrolling page.
            Return exactly one JSON object and nothing around it: {"project":{"entry":"App.tsx","purpose":"short title","files":{"App.tsx":"..."}}}
        """.trimIndent()
    }
}
