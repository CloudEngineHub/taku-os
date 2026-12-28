package org.agentos.agent.home.onboarding

import android.content.Context
import android.os.Bundle
import android.os.ParcelFileDescriptor
import java.io.File
import org.agentos.agent.home.assistant.AgentGateway
import org.json.JSONObject

/** Only the public profile and the current ephemeral challenge cross into the native card. */
class AgentOption(val id: String, profile: JSONObject, val active: Boolean, available: Boolean) {
  val name = when (id) {
    "opencode" -> "OpenCode"
    "claude" -> "Claude Code"
    "dsh" -> "DeepSeek Harness"
    else -> "Codex"
  }
  val installed = profile.optBoolean("installed")
  val download: JSONObject? = profile.optJSONObject("download")
  val state = download?.optString("state").orEmpty()
  val left = download?.optLong("remainingBytes", -1) ?: -1
  val done = download?.optLong("downloadedBytes") ?: 0
  val total = download?.optLong("totalBytes") ?: 0
  val percent = (100 * done / total.coerceAtLeast(1)).coerceIn(0, 100)
  val metered = download?.optBoolean("metered") == true
  val missing = (left - (download?.optLong("freeBytes", Long.MAX_VALUE) ?: 0)).coerceAtLeast(0)
  val quoted = state in setOf("available", "paused", "failed") && download?.optBoolean("costConfirmed") == true && left >= 0
  val transferring = state in setOf("downloading", "pausing", "checking", "removing")
  private val account = profile.optJSONObject("account") ?: JSONObject()
  private val challenge = account.optJSONObject("subscription")
  val mode = account.optString("connectionMode")
  val auth = account.optString("authKind")
  val phase = challenge?.optString("phase").orEmpty()
  val pending = phase in setOf("starting", "pending", "verifying")
  val failure = challenge?.optString("error").orEmpty().ifBlank { download?.optString("error").orEmpty() }
  val url = challenge?.optString("url").orEmpty().takeIf { phase == "pending" && it.startsWith("https://") }.orEmpty()
  val code = challenge?.optString("code").orEmpty().takeIf { phase == "pending" }.orEmpty()
  val configured = account.optBoolean("configured")
  val saved = configured && (mode != "magpie" || account.optLong("updatedAt") > 0)
  val connected = installed && active && available
  val connection = when {
    pending -> Connection.CONNECTING
    connected || installed && !active && account.optBoolean("verified") -> Connection.CONNECTED
    else -> Connection.NOT_CONNECTED
  }

  fun describe() = JSONObject().put("id", id).put("name", name).put("installed", installed)
    .put("download", download ?: JSONObject.NULL).put("connection", connection.id)
}

/** Does not start a transfer or an OAuth attempt on read. */
internal class OnboardingAgents(private val context: Context, private val gateway: AgentGateway) {
  fun list(available: String?): List<AgentOption> {
    val result = gateway.call("runtime/list")
    val profiles = result.getJSONArray("runtimes")
    val rows = (0 until profiles.length()).map { profiles.getJSONObject(it) }.associateBy { it.optString("id") }
    return OnboardingRules.agents.mapNotNull { id ->
      val row = rows[id] ?: return@mapNotNull null
      if (!row.optBoolean("builtIn", true) || !row.optBoolean("installed") && row.optJSONObject("download") == null && id != "codex")
        return@mapNotNull null
      AgentOption(id, row, result.optString("active") == id, available == id)
    }
  }

  private fun params(id: String) = JSONObject().put("id", id)

  fun download(quote: AgentOption, pause: String?) {
    if (pause != null) {
      val old = params(pause)
      val current = gateway.call("runtime/read", old).optJSONObject("download")
      if (current?.optString("state") == "downloading" && current.optLong("remainingBytes") > 0) {
        gateway.call("runtime/install/cancel", old)
        for (i in 0 until 30) {
          if (gateway.call("runtime/read", old).optJSONObject("download")?.optBoolean("busy") != true) break
          Thread.sleep(100)
        }
      }
    }
    val id = quote.id
    val profile = gateway.call("runtime/read", params(id))
    val fresh = AgentOption(id, profile, false, false)
    if (fresh.installed) return
    if (fresh.download?.optBoolean("busy") == true) throw OnboardingException("RUNTIME_DOWNLOAD_BUSY", "Another transfer is running")
    if (profile.optString("id") != id || !quote.quoted || !fresh.quoted || fresh.left > quote.left || fresh.metered && !quote.metered)
      throw OnboardingException("RUNTIME_COST_CHANGED", "Confirm the current download size")
    if (fresh.missing > 0) throw OnboardingException("RUNTIME_STORAGE_ERROR", "Free up space")
    gateway.call("runtime/install", params(id))
  }

  /** Pass a read-only, unlinked private file. No credential is a JSON parameter or JS value. */
  fun credential(id: String, secret: String, paste: Boolean) {
    if (paste) {
      if (id != "claude" || secret.isBlank() || secret.length > 4096 || secret.any { it.isISOControl() })
        throw OnboardingException("INVALID_CREDENTIAL", "Invalid code")
    } else OnboardingRules.agentKey(id, secret)
    val request = params(id)
    if (!paste) request.put("connectionMode", "direct").put("authKind", "api_key")
    val file = File.createTempFile("setup", null, context.cacheDir)
    val bytes = secret.toByteArray()
    try {
      file.writeBytes(bytes)
      ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
        check(file.delete())
        gateway.call(if (paste) "runtime/account/auth" else "runtime/account/save", request,
          Bundle().apply { putParcelable("credential", descriptor) })
      }
    } finally {
      bytes.fill(0)
      file.delete()
    }
  }
}
