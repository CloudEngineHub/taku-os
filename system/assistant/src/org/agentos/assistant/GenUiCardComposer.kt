package org.agentos.assistant

import org.agentos.genui.GenUiToolchain
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/**
 * Has the Agent design the body of a Home Feed card that a system service published without one
 * (`ui.brief`). The model is told what the card is for and what its data is called, never what the card
 * says: the project reads that from `host.params` on the phone. It can therefore not change the card's
 * text, and the design stays good for new data. The card's buttons are Home's own, below the body.
 *
 * A request takes a design one step further, as [ledger] allows, and spends at most one model call. It
 * binds nothing: Home does that once it knows which publication the design still belongs to.
 *
 * [ask] is the Broker's UI model, which adds the authoring rules (`GenUiGuide`) for this catalog;
 * [compile] compiles a source; [account] names who is signed in. None of them runs under [lock].
 */
internal class GenUiCardComposer(
    private val lock: Any,
    private val ledger: GenUiDesignLedger,
    private val ask: (JSONObject) -> JSONObject,
    private val compile: (ownerKey: String, ref: String, projectId: String, designKey: String, source: JSONObject) -> JSONObject,
    private val account: () -> String,
    private val clock: () -> Long,
) {
    /** The request certainly never reached the model, so it costs nothing. */
    class Unsent(val code: String, cause: Exception? = null) : IOException(code, cause)

    private class Refused(message: String) : Exception(message)

    /** Answers `compiled` with the project, `waiting` with when to ask again, or `exhausted`. */
    fun compose(ownerKey: String, input: JSONObject, digest: (String) -> String): JSONObject {
        val cardId = input.optString("cardId")
        val publication = input.optString("publication")
        val design = input.optString("design")
        val brief = input.optString("brief").trim()
        val data = input.optJSONObject("data")
        if (!CARD_ID.matches(cardId) || publication.isEmpty() || design.isEmpty() || brief.isEmpty() || data == null) throw IOException("INVALID_ARGUMENT")
        val prompt = JSONObject().put("purpose", brief).put("params", data).toString(1)
        if (prompt.length > MAX_PROMPT) throw IOException("INVALID_ARGUMENT")
        val designKey = "dsn-" + digest("$ownerKey\n$cardId\n$prompt").take(32)

        // Only the first two questions reserve a step, and each of those is taken right here.
        val request = { GenUiDesignLedger.Request(designKey, design, ownerKey, cardId, publication, account()) }
        var step = next(request(), mayAsk = true, mayCompile = true)
        if (step is GenUiDesignLedger.Step.Ask) {
            val asked = step
            taking(designKey, asked.attemptId) { design(designKey, asked, prompt) }
            step = next(request(), mayAsk = false, mayCompile = true)
        }
        if (step is GenUiDesignLedger.Step.Compile) {
            val written = step
            taking(designKey, written.attemptId) { build(ownerKey, designKey, "feed:$cardId", "card-" + digest(designKey).take(24), written) }
            step = next(request(), mayAsk = false, mayCompile = false)
        }
        return when (step) {
            is GenUiDesignLedger.Step.Ready -> compiled("feed:$cardId", step.entry)
            is GenUiDesignLedger.Step.Wait -> JSONObject().put("outcome", "waiting").put("retryAfterMs", step.afterMs).put("code", step.code)
            is GenUiDesignLedger.Step.Exhausted -> JSONObject().put("outcome", "exhausted").put("code", step.code)
            is GenUiDesignLedger.Step.Ask, is GenUiDesignLedger.Step.Compile -> throw IllegalStateException("A design took two steps at once")
        }
    }

    private fun next(request: GenUiDesignLedger.Request, mayAsk: Boolean, mayCompile: Boolean) = synchronized(lock) { ledger.begin(request, clock(), mayAsk, mayCompile) }

    /** Takes a reserved step. However [work] ends, the attempt is over: one left behind would keep the design busy for good. */
    private fun taking(designKey: String, attemptId: String, work: () -> Unit) {
        try {
            work()
        } finally {
            synchronized(lock) { ledger.abandoned(designKey, attemptId, clock()) }
        }
    }

    private fun design(designKey: String, step: GenUiDesignLedger.Step.Ask, prompt: String) {
        val complaint = if (step.complaint.isEmpty()) "" else "\nYour last project was refused: ${step.complaint}\nReturn the whole corrected project."
        val reply = try {
            ask(JSONObject().put("op", "ui").put("instructions", INSTRUCTIONS + complaint).put("prompt", prompt).put("catalogVersion", CATALOG))
        } catch (failure: Exception) {
            val code = (failure as? Unsent)?.code ?: "MODEL_UNAVAILABLE"
            return synchronized(lock) { ledger.askFailed(designKey, step.attemptId, code, failure !is Unsent, clock()) }
        }
        val signedIn = account()
        try {
            val source = source(reply.optString("text"))
            synchronized(lock) { ledger.answered(designKey, step.attemptId, signedIn, source) }
        } catch (refused: Refused) {
            synchronized(lock) { ledger.designRefused(designKey, step.attemptId, "INVALID_MODEL_OUTPUT", refused.message.orEmpty()) }
        }
    }

    private fun build(ownerKey: String, designKey: String, ref: String, projectId: String, step: GenUiDesignLedger.Step.Compile) {
        val build = try {
            compile(ownerKey, ref, projectId, designKey, step.source)
        } catch (failure: Exception) {
            synchronized(lock) { ledger.compileDelayed(designKey, step.attemptId, "INTERNAL_ERROR", clock()) }
            throw failure
        }
        val signedIn = account()
        val diagnostics = build.optJSONObject("diagnostics")
        val code = diagnostics?.optString("code").orEmpty().ifEmpty { "CANCELLED" }
        synchronized(lock) {
            when {
                build.optString("state") == "compiled" -> ledger.compiled(designKey, step.attemptId, signedIn, build)
                GenUiToolchain.mayPass(code) -> ledger.compileDelayed(designKey, step.attemptId, code, clock())
                else -> ledger.designRefused(designKey, step.attemptId, code, "$code: ${diagnostics?.optString("message")}".take(MAX_COMPLAINT))
            }
        }
    }

    private fun compiled(ref: String, entry: JSONObject) = JSONObject().put("outcome", "compiled").put("accountGeneration", entry.getLong("accountGeneration"))
        .put("publication", entry.getString("publication"))
        .put(
            "project",
            JSONObject().put("presentationRef", ref).put("projectId", entry.getString("projectId")).put("projectRevision", entry.getLong("projectRevision"))
                .put("artifactKey", entry.getString("artifactKey")).put("buildId", entry.getString("buildId")).put("design", entry.getString("design")),
        )

    private fun source(text: String): JSONObject {
        val project = try {
            JSONObject(text.trim()).getJSONObject("project")
        } catch (_: JSONException) {
            throw Refused("the answer is not one JSON object with a project")
        }
        val files = project.optJSONObject("files") ?: throw Refused("project.files is missing")
        val entry = project.optString("entry").ifBlank { "App.tsx" }
        if (files.optString(entry).isBlank()) throw Refused("project.files has no $entry")
        return JSONObject().put("entry", entry).put("files", files).put("purpose", project.optString("purpose").trim().take(120))
    }

    companion object {
        private const val CATALOG = "taku-nsh-1"
        private const val MAX_PROMPT = 8_000
        private const val MAX_COMPLAINT = 2_000
        private val CARD_ID = Regex("^[A-Za-z0-9._:-]{1,96}$")

        private val INSTRUCTIONS = """
            Design the body of one Home Feed card as an on-device NSH TSX project, using taku-ui and NSH primitives.
            The prompt gives the card's purpose and the names and types of its data in host.params. You are not given the values.
            - Read every value from host.params while the card runs. Write no sample value and invent no fact, name or number.
            - Any value can be missing or empty, a text can be long and in any language, a list can have any length: leave out what is absent and let text wrap.
            - Do not write words of your own that the data already carries. The card's frame has no title, so put the most useful value first.
            - The card's buttons stand below the body and are not yours: draw no button and nothing that looks like one, and never call host.call("taku.action").
            - Keep the data in a signal and replace it when host.on("taku.data", (message) => ...) brings message.data.
            - Once, call host.call("taku.ready", { state: {...what is shown...}, operations: [] }).
            - The card is about 340 wide and grows with its content: no fixed height and no scrolling page.
            Return exactly one JSON object and nothing around it: {"project":{"entry":"App.tsx","purpose":"short title","files":{"App.tsx":"..."}}}
        """.trimIndent()

        /** Asks the Broker. Only a failure to connect, or its own word, proves that nothing was sent to the model. */
        fun askBroker(request: JSONObject): JSONObject {
            var writing = false
            try {
                return NativeClient.exchange(request, NativeClient.BeforeWrite { writing = true })
            } catch (failure: Exception) {
                if (!writing) throw Unsent("RUNTIME_UNAVAILABLE", failure)
                if (failure is NativeClient.Failure && failure.dispatched == false) throw Unsent(failure.code, failure)
                throw failure
            }
        }
    }
}
