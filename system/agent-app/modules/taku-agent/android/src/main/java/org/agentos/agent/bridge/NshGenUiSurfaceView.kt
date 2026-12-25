package org.agentos.agent.bridge

import android.content.Context
import android.graphics.Color
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import org.agentos.agent.shared.nsh.FeedCardActions
import org.agentos.agent.shared.nsh.NshGenUiHostView
import org.agentos.agent.shared.nsh.NshProject
import org.agentos.agent.shared.nsh.NshSurface
import org.agentos.genui.CardGround

/** Chat's React Native handle on [NshGenUiHostView]: props in, mount and height events out. */
class NshGenUiSurfaceView(context: Context, appContext: AppContext) : ExpoView(context, appContext), NshGenUiHostView.Listener {
  val onMountStatus by EventDispatcher()
  val onContentSize by EventDispatcher()

  var presentationRef = ""
  var artifactKey = ""
  var projectId = ""
  var projectRevision = 1.0
  var surfaceKind = ""
  var paramsJson = ""
  var grantsJson = ""
  var dark = false
  var behind = Color.TRANSPARENT

  private val host = NshGenUiHostView(context)

  init {
    addView(host, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
  }

  /** Applies the props React just set, together. */
  fun update() {
    if (presentationRef.isEmpty() || artifactKey.isEmpty()) return host.clear()
    host.listener = this
    host.actions = FeedCardActions.forPresentation(context, presentationRef)
    host.show(
      NshProject(
        presentationRef = presentationRef,
        artifactKey = artifactKey,
        projectId = projectId.ifBlank { "taku.genui" },
        projectRevision = projectRevision.toLong().coerceAtLeast(1L),
        paramsJson = paramsJson.ifBlank { "{}" },
      ),
      NshSurface.of(surfaceKind),
      CardGround(dark, behind),
      grantsJson,
    )
  }

  override fun onMounted(presentationRef: String, mountId: String) =
    onMountStatus(mapOf("status" to "mounted", "presentationRef" to presentationRef, "mountId" to mountId))

  override fun onFailed(presentationRef: String, code: String, message: String?) =
    onMountStatus(buildMap {
      put("status", "failed")
      put("code", code)
      message?.let { put("message", it) }
      put("presentationRef", presentationRef)
    })

  override fun onContentHeight(presentationRef: String, heightDp: Int) =
    onContentSize(mapOf("height" to heightDp, "presentationRef" to presentationRef))
}
