package org.agentos.assistant

import org.json.JSONObject

/** Stands in for the Broker, which these tests replace with their own model. */
internal object NativeClient {
    fun exchange(request: JSONObject): JSONObject = throw UnsupportedOperationException(request.optString("op"))
}
