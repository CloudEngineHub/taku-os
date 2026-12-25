package org.agentos.assistant

import org.json.JSONObject
import java.io.IOException

/** Stands in for the Broker, which these tests replace with their own model. */
internal object NativeClient {
    class Failure(val code: String, message: String, val dispatched: Boolean? = null) : IOException(message)

    fun interface BeforeWrite {
        fun check()
    }

    @JvmField var broker: (JSONObject, BeforeWrite) -> JSONObject = { request, _ -> throw UnsupportedOperationException(request.optString("op")) }

    fun exchange(request: JSONObject, beforeWrite: BeforeWrite): JSONObject = broker(request, beforeWrite)
}
