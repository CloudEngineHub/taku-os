package org.agentos.agent.home.panels

import androidx.annotation.StringRes
import org.agentos.agent.home.R
import org.agentos.agent.shared.nsh.NshProject
import org.json.JSONArray
import org.json.JSONObject

/** What a Panel page shows now. */
internal sealed interface PanelContent {
  data object Loading : PanelContent
  /** The directory no longer holds the panel. */
  data object Missing : PanelContent
  data class Failed(val code: String) : PanelContent
  data class Ready(val detail: PanelDetail, val body: PanelBody) : PanelContent
}

internal sealed interface PanelBody {
  /** The panel's own NSH project. */
  data class Project(val project: NshProject, val fallbackText: String) : PanelBody
  /** A panel pinned from a chat card: the live matter behind it. */
  data class Matter(val matter: PanelMatter) : PanelBody
  data object Unavailable : PanelBody
}

/** The directory's record of one panel (`panels/get`). */
internal data class PanelDetail(
  val panelId: String,
  val matterId: String,
  val title: String,
  val sourceState: String,
  val sourceCode: String,
  val sourceObservedAt: Long,
  val updateOutcome: String?,
  val updateCode: String,
  val updatedAt: Long,
  val canContinue: Boolean,
) {
  /** The last edit from the chat was refused and the page still shows the content before it. */
  val updateRejected: Boolean get() = updateOutcome != null && updateOutcome != "pending" && updateOutcome != "published"

  companion object {
    fun parse(raw: JSONObject): PanelDetail {
      val panel = raw.optJSONObject("panel")
      val panelId = panel?.text("panelId").orEmpty()
      val matterId = panel?.text("matterId").orEmpty()
      if (panel == null || panelId.isEmpty() || matterId.isEmpty()) throw PanelReadException("INVALID_PANEL", "the Assistant sent an unexpected panel")
      val source = raw.optJSONObject("sourceState")
      val receipt = raw.optJSONObject("updateReceipt")
      return PanelDetail(
        panelId = panelId, matterId = matterId, title = panel.text("title"),
        sourceState = source?.text("state").orEmpty().ifEmpty { "unavailable" },
        sourceCode = source?.text("code").orEmpty(),
        sourceObservedAt = source?.optLong("observedAt", 0L) ?: 0L,
        updateOutcome = receipt?.let { it.text("outcome").ifEmpty { "unknown" } },
        updateCode = receipt?.text("code").orEmpty(),
        updatedAt = receipt?.optLong("updatedAt", 0L) ?: 0L,
        canContinue = raw.optJSONObject("capabilities")?.optBoolean("canContinue") == true,
      )
    }
  }
}

/** One snapshot of a matter (`taku.matter/1`), reduced to what a Panel page draws. */
internal data class PanelMatter(
  val matterId: String,
  val revision: Long,
  val key: String,
  val title: String,
  val text: String,
  val phase: Phase,
  val project: NshProject?,
  val sources: List<PanelSource>,
) {
  enum class Phase { SETTLED, UPDATING, INTERRUPTED, FAILED }

  /** [snapshot] in place of this one, unless it is older. A project found outside the snapshots stays. */
  fun updated(snapshot: JSONObject): PanelMatter {
    val next = parse(snapshot, matterId) ?: return this
    if (next.revision < revision) return this
    return if (next.project == null) next.copy(project = project) else next
  }

  companion object {
    /** Null when [snapshot] is not the presentation of [matterId]. */
    fun parse(snapshot: JSONObject?, matterId: String): PanelMatter? {
      if (snapshot == null || snapshot.text("schema") != "taku.matter/1" || snapshot.text("matterId") != matterId) return null
      val presentation = snapshot.optJSONObject("presentation") ?: return null
      val reply = if (presentation.text("kind") == "primary") presentation.optJSONObject("reply") ?: return null else null
      val request = (if (reply != null) reply.optJSONObject("card")?.optJSONObject("request") else presentation.optJSONObject("request")) ?: return null
      return PanelMatter(
        matterId = matterId,
        revision = snapshot.optLong("revision", 0L),
        key = request.text("key"),
        title = request.text("title"),
        text = reply?.text("readableText").orEmpty()
          .ifEmpty { request.text("summary") }
          .ifEmpty { blockText(request.optJSONArray("blocks")) },
        phase = when (reply?.optJSONObject("lifecycle")?.text("phase")) {
          "streaming", "sealed" -> Phase.UPDATING
          "interrupted" -> Phase.INTERRUPTED
          "failed" -> Phase.FAILED
          else -> Phase.SETTLED
        },
        project = inlineProject(presentation) ?: inlineProject(request),
        sources = snapshot.optJSONObject("meta")?.optJSONObject("sources")?.let { all ->
          all.keys().asSequence().mapNotNull { all.optJSONObject(it) }.map(PanelSource::parse).toList()
        }.orEmpty(),
      )
    }

    private fun inlineProject(carrier: JSONObject): NshProject? =
      NshProject.parse(carrier.optJSONObject("nshProject") ?: carrier.optJSONObject("project"))

    private fun blockText(blocks: JSONArray?): String = (0 until (blocks?.length() ?: 0))
      .mapNotNull { blocks!!.optJSONObject(it) }
      .map { block -> listOf("title", "text", "value").map(block::text).filter(String::isNotBlank).joinToString(" · ") }
      .filter(String::isNotEmpty).joinToString("\n")
  }
}

/** One data source of a matter, and what its state means for the user. */
internal data class PanelSource(
  val kind: String, val state: String, val code: String, val validUntil: Long?, val complete: Boolean, val readAt: Long,
) {
  /** Null while the source is available and fresh: nothing to say. */
  @StringRes fun notice(now: Long): Int? = when {
    // A recording is its own evidence; it has no freshness to report.
    kind == "audio-session" -> null
    state != "available" -> when (code) {
      "LOCATION_OR_CITY_REQUIRED" -> R.string.panel_source_city_needed
      "LOCATION_PERMISSION_DENIED" -> R.string.panel_source_location_denied
      "NETWORK_UNAVAILABLE" -> R.string.panel_source_no_network
      else -> if (state == "denied") R.string.panel_source_denied else R.string.panel_source_stopped
    }
    validUntil != null && validUntil < now -> R.string.panel_source_stale
    !complete -> R.string.panel_source_limited
    else -> null
  }

  @get:StringRes val nameRes: Int get() = when (kind) {
    "weather-model" -> R.string.panel_source_name_weather
    "public-feed" -> R.string.panel_source_name_figma
    "memory-record" -> R.string.panel_source_name_memory
    "task-broker-receipt" -> R.string.panel_source_name_task
    else -> R.string.panel_source_name_other
  }

  companion object {
    fun parse(raw: JSONObject) = PanelSource(
      kind = raw.optJSONObject("provenance")?.text("kind").orEmpty(),
      state = raw.text("state"),
      code = raw.text("code"),
      validUntil = (raw.opt("validUntil") as? Number)?.toLong(),
      complete = raw.opt("coverageComplete") != false,
      readAt = ((raw.opt("lastSuccessfulAt") ?: raw.opt("observedAt")) as? Number)?.toLong() ?: 0L,
    )
  }
}

/** The string at [key], or "" when it is absent or something else (`optString` would print it). */
private fun JSONObject.text(key: String): String = opt(key) as? String ?: ""
