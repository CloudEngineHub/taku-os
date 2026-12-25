package org.agentos.agent.home.feed

import org.json.JSONArray
import org.json.JSONObject

/**
 * What the Agent designs a card's body from: its publisher's `ui.brief`, and the names and types of the
 * data and actions it draws. What the card says stays in the Feed. Two publications with the same
 * design share a body, which reads its data when it runs.
 */
internal data class FeedDesign(val brief: String, private val data: String, private val actions: String) {
  fun request(cardId: String): JSONObject = JSONObject().put("cardId", cardId).put("brief", brief)
    .put("data", JSONObject(data)).put("actions", JSONArray(actions))

  companion object {
    /** Null on a card whose publisher brought the body itself. */
    fun of(card: FeedCard): FeedDesign? {
      val ui = card.json.getJSONObject("ui")
      val brief = ui.optString("brief").ifBlank { return null }
      val params = JSONObject((ui.optJSONObject("params") ?: JSONObject()).toString()).apply { remove(STATE) }
      val actions = JSONArray(card.actions.values.map { action ->
        val intent = card.json.getJSONObject("actions").getJSONObject(action.id).getJSONObject("intent")
        JSONObject().put("id", action.id).put("does", intent.optString("type"))
      })
      return FeedDesign(brief, shape(params).toString(), actions.toString())
    }

    /** What the body gets as `host.params`: the card's data, its summary, and a label for each action. */
    fun params(card: FeedCard): JSONObject {
      val data = JSONObject((card.json.getJSONObject("ui").optJSONObject("params") ?: JSONObject()).toString())
      val labels = JSONObject()
      for (action in card.actions.values) labels.put(action.id, JSONObject().put("label", action.label))
      return data.put("summary", card.summary).put("actions", labels)
    }

    /** The publisher's bookkeeping, which no body draws. */
    private const val STATE = "state"

    private fun shape(value: Any?): Any = when (value) {
      is JSONObject -> JSONObject().also { out -> for (key in value.keys().asSequence().sorted()) out.put(key, shape(value.opt(key))) }
      is JSONArray -> JSONArray().apply { if (value.length() > 0) put(shape(value.opt(0))) }
      is Number -> "number"
      is Boolean -> "true or false"
      else -> "text"
    }
  }
}

/** The card with [project] as its body, or with none. Its text, data and actions stay as published. */
internal fun FeedCard.withBody(project: JSONObject?): FeedCard {
  val next = JSONObject(json.toString())
  val ui = next.getJSONObject("ui")
  if (project == null) ui.remove("project") else ui.put("project", JSONObject(project.toString()))
  return copy(json = next)
}

internal val FeedCard.body: JSONObject? get() = json.getJSONObject("ui").optJSONObject("project")
