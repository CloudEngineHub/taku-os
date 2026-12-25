package org.agentos.genui

import org.json.JSONObject

/**
 * What cards are compiled with: the NSH bundler and the `taku-ui` library the render host ships. A
 * compiled card has that `taku-ui` inside it, so these versions are part of every cache key, and an
 * artifact made with other ones is compiled again instead of shown.
 *
 * `nsh-genui/tests/test_contract.py` checks them against the library's package and the NSH pin.
 */
object GenUiToolchain {
  const val NSH_VERSION = "0.10.1"
  const val TAKU_UI_VERSION = "2.0.0"

  /** Whether [record], an artifact's manifest or a stored project, was compiled with these versions. */
  fun compiled(record: JSONObject): Boolean =
    record.optString("nshVersion") == NSH_VERSION && record.optString("takuUiVersion") == TAKU_UI_VERSION

  /** Writes into [record] that it was compiled with these versions. */
  fun stamp(record: JSONObject): JSONObject = record.put("nshVersion", NSH_VERSION).put("takuUiVersion", TAKU_UI_VERSION)
}
