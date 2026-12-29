package org.agentos.lab

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/** A models read checks the saved key without creating a turn or sending any user content. */
internal object RuntimeVerification {
    fun checkResponse(status: Int, body: String, model: String = "") {
        when (status) {
            401, 403 -> throw IOException("INVALID_CREDENTIAL")
            402, 429 -> throw IOException("QUOTA_EXCEEDED")
            !in 200..299 -> throw IOException("NETWORK_FAILED")
        }
        val models = runCatching { JSONObject(body).getJSONArray("data") }.getOrNull()
            ?: throw IOException("NETWORK_FAILED")
        if ((0 until models.length()).none {
                val id = models.optJSONObject(it)?.optString("id").orEmpty()
                id.isNotBlank() && (model.isEmpty() || model == id)
            }) throw IOException("NO_MODEL")
    }

    /** DeepSeek lists models for an account without credit; only its balance tells that calls will fail. */
    fun checkBalance(status: Int, body: String) {
        when (status) {
            401, 403 -> throw IOException("INVALID_CREDENTIAL")
            402, 429 -> throw IOException("QUOTA_EXCEEDED")
            !in 200..299 -> throw IOException("NETWORK_FAILED")
        }
        val balance = runCatching { JSONObject(body) }.getOrNull() ?: throw IOException("NETWORK_FAILED")
        if (!balance.optBoolean("is_available", true)) throw IOException("QUOTA_EXCEEDED")
    }

    fun checkKey(id: String, account: JSONObject, key: String) {
        val base = account.optString("baseUrl").trimEnd('/')
        // Never substitute another provider for a custom origin or forward a key on redirect.
        if (!RuntimeRegistry.validDirectUrl(base)) throw IOException("INVALID_RUNTIME_CONFIG")
        val anthropic = id == RuntimeRegistry.CLAUDE_ID
        val origin = base.ifEmpty {
            when (id) {
                RuntimeRegistry.CLAUDE_ID -> "https://api.anthropic.com"
                RuntimeRegistry.DSH_ID -> "https://api.deepseek.com"
                RuntimeRegistry.HOSTED_OPENCODE_ID -> "https://api.openai.com/v1"
                else -> throw IOException("UNSUPPORTED_RUNTIME_CAPABILITY")
            }
        }
        val path = if (anthropic && !origin.endsWith("/v1")) "/v1/models" else "/models"
        val response = get(origin + path, anthropic, key)
        checkResponse(response.first, response.second, account.optString("directModel"))
        if (id == RuntimeRegistry.DSH_ID && origin.removeSuffix("/v1") == "https://api.deepseek.com") {
            val balance = get("https://api.deepseek.com/user/balance", false, key)
            checkBalance(balance.first, balance.second)
        }
    }

    private fun get(address: String, anthropic: Boolean, key: String): Pair<Int, String> =
        try {
            val connection = URL(address).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5000
                connection.readTimeout = 8000
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                if (anthropic) {
                    connection.setRequestProperty("x-api-key", key)
                    connection.setRequestProperty("anthropic-version", "2023-06-01")
                } else connection.setRequestProperty("Authorization", "Bearer $key")
                val status = connection.responseCode
                status to if (status in 200..299) connection.inputStream.use { NativeBridge.read(it, 1048576) } else ""
            } finally {
                connection.disconnect()
            }
        } catch (_: Exception) {
            throw IOException("NETWORK_FAILED")
        }
}
