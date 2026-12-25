package org.agentos.agent.home.panels

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withTimeoutOrNull
import org.agentos.agent.home.assistant.AgentGateway
import org.agentos.agent.home.assistant.GatewayException
import org.agentos.agent.shared.nsh.NshProject
import org.agentos.agent.shared.panels.MatterEventReader
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Reads what one Panel page shows: the directory record through the public Panel Interface, then its
 * NSH project or the matter it was pinned from through the Assistant gateway. Kept free of Android
 * types so the rules are testable; call off the main thread.
 */
internal class PanelReader(
  private val directory: PanelCall, private val gateway: PanelCall, private val pause: (Long) -> Unit = Thread::sleep,
) {
  private var verified = false

  fun read(panelId: String): PanelContent = try {
    if (!verified) {
      PanelDirectoryPages.verify(directory)
      verified = true
    }
    val detail = PanelDetail.parse(whileBusy { directory.call("panels/get", JSONObject().put("panelId", panelId)) })
    PanelContent.Ready(detail, body(detail))
  } catch (e: PanelReadException) {
    if (e.code == "PANEL_NOT_FOUND") PanelContent.Missing else PanelContent.Failed(e.code)
  }

  private fun body(detail: PanelDetail): PanelBody {
    published("panel:${detail.panelId}")?.let { return it }
    // Such a record has no matter behind it, only the project that could not be read.
    if (detail.matterId.startsWith("nsh:")) return PanelBody.Unavailable
    val snapshot = whileBusy { gateway.call("readMatter", JSONObject().put("matterId", detail.matterId)) }.optJSONObject("snapshot")
    val matter = PanelMatter.parse(snapshot, detail.matterId) ?: return PanelBody.Unavailable
    return PanelBody.Matter(if (matter.project != null) matter else matter.copy(project = published("panel:${matter.key}")?.project))
  }

  /** The project compiled for [presentationRef]; null when there is none or it cannot be read now. */
  private fun published(presentationRef: String): PanelBody.Project? {
    val view = try {
      whileBusy { gateway.call("genui/views/get", JSONObject().put("presentationRef", presentationRef)) }
    } catch (_: PanelReadException) {
      return null
    }
    return NshProject.parse(view)?.let { PanelBody.Project(it, view.optString("fallbackText")) }
  }

  /** The gateway refuses a call it has no room for before running it, so a read is simply asked again. */
  private fun whileBusy(read: () -> JSONObject): JSONObject {
    var attempt = 1
    while (true) {
      try {
        return read()
      } catch (e: PanelReadException) {
        if (e.code != "BUSY" || attempt >= BUSY_ATTEMPTS) throw e
      }
      pause(BUSY_PAUSE_MS * attempt++)
    }
  }

  companion object {
    private const val BUSY_ATTEMPTS = 4
    private const val BUSY_PAUSE_MS = 150L

    fun of(context: Context): PanelReader {
      val gateway = AgentGateway(context.applicationContext.contentResolver)
      return PanelReader(PanelDirectory.get(context).interfaceCall, { action, params ->
        try {
          gateway.call(action, params)
        } catch (e: GatewayException) {
          throw PanelReadException(e.code, e.message)
        }
      })
    }
  }
}

/**
 * Keeps a lease on [matterId] and hands every snapshot to [onSnapshot] until cancelled. The lease is
 * what keeps the matter's sources refreshing, so only the panel the user looks at holds one. Each
 * lease starts with a full snapshot; a renewed or reopened one therefore misses nothing.
 */
internal suspend fun followMatter(context: Context, matterId: String, onSnapshot: (JSONObject) -> Unit) {
  while (true) {
    val expired = withTimeoutOrNull(LEASE_RENEWAL_MS) { matterLease(context, matterId).collect { onSnapshot(it) } } == null
    if (!expired) delay(LEASE_RETRY_MS)
  }
}

private fun matterLease(context: Context, matterId: String): Flow<JSONObject> = callbackFlow {
  val reader = MatterEventReader(
    context.applicationContext.contentResolver, AgentGateway.AUTHORITY, Handler(Looper.getMainLooper()),
    UUID.randomUUID().toString(), JSONObject().put("matterIds", JSONArray().put(matterId)).toString(),
  ) { batch ->
    (batch["events"] as String).lineSequence().filter(String::isNotEmpty).map(::JSONObject)
      .mapNotNull { it.optJSONObject("snapshot") }.forEach(::trySend)
    if (batch["closed"] == true) close()
  }
  reader.start()
  awaitClose { reader.stop() }
}.conflate() // Every snapshot is complete, so only the latest matters.

/** The Assistant ends a lease after 120 s; renewing earlier leaves no gap. */
private const val LEASE_RENEWAL_MS = 90_000L
private const val LEASE_RETRY_MS = 3_000L
