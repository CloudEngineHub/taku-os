package org.agentos.agent.home.island

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * Which card SystemUI has open: known from its last good answer or its last accepted expansion, whichever came later;
 * unknown until the first ([snapshots] null). A failed read changes nothing, so an open card stays open until SystemUI
 * says otherwise. Each [showing] of a card is expanded once: putting the card away is not undone by a late retry.
 */
internal class IslandCards {
  /** SystemUI's `state` (JSON), with the card it has accepted since. */
  val snapshots = MutableStateFlow<String?>(null)
  /** Whether SystemUI answered the last time it was asked; if not, [snapshots] may be behind. */
  val answering = MutableStateFlow(false)
  private var last: Any? = null
  val open: String? get() = snapshots.value?.let { JSONObject(it).optJSONObject("presentation")?.optJSONObject("card")?.optString("key") }

  /** What a read gave; null when it failed. */
  fun read(state: JSONObject?) {
    if (state != null) snapshots.value = state.toString()
    answering.value = state != null
  }

  /** Whether the posted card [key] (null: it cannot be seen yet) needs no expansion for this [showing]. */
  fun done(key: String?, showing: Any?): Boolean {
    val isOpen = key != null && key == open
    if (isOpen && showing != null) last = showing
    return isOpen || showing != null && showing === last
  }

  /** SystemUI accepted it. */
  fun expanded(key: String, showing: Any?) {
    if (showing != null) last = showing
    val state = JSONObject(snapshots.value ?: "{}")
    val presentation = state.optJSONObject("presentation") ?: JSONObject()
    snapshots.value = state.put("presentation", presentation.put("card", JSONObject().put("key", key))).toString()
  }
}
