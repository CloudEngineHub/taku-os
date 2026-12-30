package org.agentos.assistant

import android.content.Context
import org.json.JSONObject

/** Stands in for the coordinator: the panels of this test are matters, and none has an NSH project to read. */
class GenUiCoordinator private constructor() {
    fun call(method: String, input: JSONObject, ownerKey: String): JSONObject = throw AssertionError("$method of $ownerKey: $input")

    companion object {
        fun get(context: Context): GenUiCoordinator = GenUiCoordinator()
    }
}
