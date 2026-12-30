package org.agentos.assistant

import org.json.JSONObject
import java.io.IOException

/**
 * A place other than Chat that compiled builds are shown at. It shows a build at most once: the same build
 * again gets the same receipt, and a build is taken only in place of the version it is meant to replace.
 * Any failure but [Refused] may pass.
 */
internal interface GenUiDestination {
    /** What is there now; both are empty when there is nothing, or nothing of a build. */
    class Shown(val version: String, val buildId: String)

    /** [receipt] is kept with the build and answered to whoever submitted it. */
    class Landed(val receipt: JSONObject)

    /** It does not take this build, now or later. */
    class Refused(val code: String) : IOException(code)

    @Throws(Exception::class)
    fun shown(place: String): Shown

    @Throws(Exception::class)
    fun publish(request: JSONObject, replaces: String): Landed

    companion object {
        /** In a request: what the destination calls the presentation. */
        const val PLACE = "place"
        const val VERSION_CONFLICT = "VERSION_CONFLICT"
        val NOTHING = Shown("", "")
    }
}

/** The Home Feed, whose versions are the publications Home names. [call] asks its provider. */
internal class HomeFeedDestination(private val call: (method: String, input: JSONObject) -> JSONObject) : GenUiDestination {
    override fun shown(place: String): GenUiDestination.Shown {
        val answer = call("feed/get", JSONObject().put("id", place))
        if (!answer.optBoolean("ok", false)) {
            val code = answer.optString("code", UNAVAILABLE)
            if (code == "NOT_FOUND") return GenUiDestination.NOTHING
            throw IOException(code)
        }
        val card = answer.optJSONObject("result")?.optJSONObject("card") ?: return GenUiDestination.NOTHING
        return GenUiDestination.Shown(card.optString("publication"), card.optJSONObject("ui")?.optJSONObject("project")?.optString("buildId").orEmpty())
    }

    override fun publish(request: JSONObject, replaces: String): GenUiDestination.Landed {
        val card = request.getJSONObject("card")
        val answer = call("feed/publish", JSONObject().put("card", card).put("replaces", replaces))
        if (!answer.optBoolean("ok", false)) {
            val code = answer.optString("code", UNAVAILABLE)
            throw if (code in PASSING) IOException(code) else GenUiDestination.Refused(code)
        }
        // Without its name nobody can tell this publication from the next one.
        val publication = answer.optJSONObject("result")?.optString("publication").orEmpty()
        if (publication.isEmpty()) throw GenUiDestination.Refused("HOME_FEED_INVALID_ANSWER")
        return GenUiDestination.Landed(JSONObject().put("surface", "feed").put("feedCardId", card.getString("id")).put("publication", publication))
    }

    companion object {
        const val UNAVAILABLE = "HOME_FEED_UNAVAILABLE"
        /** Home is starting, or could not read or write its store just now. */
        private val PASSING = setOf(UNAVAILABLE, "UNAVAILABLE", "FEED_UNAVAILABLE", "STATE_READ_FAILED", "STATE_WRITE_FAILED")
    }
}

/** The Panels, whose versions are the `sourceVersion` of a panel's record. */
internal class PanelsDestination(private val registry: () -> PanelRegistry) : GenUiDestination {
    override fun shown(place: String): GenUiDestination.Shown {
        val panel = registry().nshPanel(place) ?: return GenUiDestination.NOTHING
        return GenUiDestination.Shown(panel.getLong("sourceVersion").toString(), panel.optJSONObject("nshGenUi")?.optString("buildId").orEmpty())
    }

    override fun publish(request: JSONObject, replaces: String): GenUiDestination.Landed {
        val panel = try {
            registry().upsertNshPanel(
                rawPanelId = request.getString(GenUiDestination.PLACE),
                rawTitle = request.getString("title"),
                originThreadId = request.getString("originThreadId"),
                project = request.getJSONObject("project"),
                replaces = replaces.ifEmpty { "0" }.toLong(),
            ).getJSONObject("panel")
        } catch (failure: IOException) {
            throw if (failure.message == GenUiDestination.VERSION_CONFLICT) GenUiDestination.Refused(GenUiDestination.VERSION_CONFLICT) else failure
        }
        return GenUiDestination.Landed(JSONObject().put("surface", "panels").put("panelId", panel.getString("panelId")))
    }
}
