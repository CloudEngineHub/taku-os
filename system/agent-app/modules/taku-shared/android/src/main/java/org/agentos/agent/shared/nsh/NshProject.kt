package org.agentos.agent.shared.nsh

import org.json.JSONObject

/** The compiled NSH project one presentation shows (`taku.nsh-genui/1`). */
data class NshProject(
  val presentationRef: String,
  val artifactKey: String,
  val projectId: String,
  val projectRevision: Long,
  /** The project's own data, as JSON text so an unchanged update compares equal. */
  val paramsJson: String = "{}",
  /**
   * Which publication of the presentation this is, where its publisher numbers them. Publishing again
   * can keep the compiled project and change only [paramsJson], which a card may read just once.
   */
  val publication: Long? = null,
) {
  companion object {
    /** Null unless [raw] names a compiled project completely. */
    fun parse(raw: JSONObject?): NshProject? {
      if (raw == null) return null
      val project = NshProject(
        presentationRef = raw.optString("presentationRef").trim(),
        artifactKey = raw.optString("artifactKey").trim(),
        projectId = raw.optString("projectId").trim(),
        projectRevision = raw.optLong("projectRevision", 0L),
        paramsJson = (raw.optJSONObject("params") ?: JSONObject()).toString(),
      )
      return project.takeIf {
        it.presentationRef.isNotEmpty() && it.artifactKey.isNotEmpty() && it.projectId.isNotEmpty() && it.projectRevision > 0
      }
    }
  }
}

/** Where a project is shown; the render host picks the backdrop and `host.params.surface` from [wire]. */
enum class NshSurface(val wire: String) {
  CHAT("chat"), PANELS("panels"), FEED("feed"), INLINE("inline");

  companion object {
    fun of(wire: String): NshSurface = entries.firstOrNull { it.wire == wire } ?: INLINE
  }
}
