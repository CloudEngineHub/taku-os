package org.agentos.genui

import org.json.JSONObject

/**
 * The one version of a presentation that data or an operation is meant for. TakuAssistant names it from the
 * binding it checked, and the render host sends only when what it shows is that version: between the two a
 * card can be replaced, compiled again, published again or taken off the screen.
 */
data class RenderTarget(
  val presentationRef: String,
  val projectId: String,
  val projectRevision: Long,
  val artifactKey: String,
  /** Empty on a card from before builds were named. It can be shown, and nothing is sent to it. */
  val buildId: String,
  /** Which publication of a Home Feed card this is; null where publications are not told apart. */
  val publication: String? = null,
) {
  private val complete: Boolean
    get() = presentationRef.isNotEmpty() && projectId.isNotEmpty() && projectRevision > 0L && artifactKey.isNotEmpty() && buildId.isNotEmpty()

  /** Whether [mounted] is this version. A target that names no publication does not tell them apart. */
  fun isShownBy(mounted: RenderTarget): Boolean =
    complete && copy(publication = null) == mounted.copy(publication = null) && (publication == null || publication == mounted.publication)

  fun toJson(): JSONObject = JSONObject().put("presentationRef", presentationRef).put("projectId", projectId)
    .put("projectRevision", projectRevision).put("artifactKey", artifactKey).put("buildId", buildId)
    .also { out -> publication?.let { out.put("publication", it) } }

  companion object {
    /** Null unless [raw] names its version completely. */
    fun from(raw: JSONObject): RenderTarget? = RenderTarget(
      presentationRef = raw.optString("presentationRef").trim(),
      projectId = raw.optString("projectId").trim(),
      projectRevision = raw.optLong("projectRevision", 0L),
      artifactKey = raw.optString("artifactKey").trim(),
      buildId = raw.optString("buildId").trim(),
      publication = raw.optString("publication").trim().ifEmpty { null },
    ).takeIf { it.complete }
  }
}
