// SPDX-License-Identifier: Apache-2.0
package org.agentos.lab;

import org.json.JSONObject;

/** Voice keys present on the host double; key writes belong to the real ByokProviders, not this bridge. */
final class ByokProviders {
  static final String GEMINI_FILE = "gemini-live.json";
  static final String MOSS_FILE = "moss.json";
  final java.util.Set<String> keys = new java.util.HashSet<>();
  boolean hasKeyFile(String name) { return keys.contains(name); }
  JSONObject falSettings() { return configured("fal.json"); }
  JSONObject geminiSettings() { return configured(GEMINI_FILE); }
  JSONObject mossSettings() { return configured(MOSS_FILE); }
  private JSONObject configured(String name) { return new JSONObject().put("configured", keys.contains(name)); }
  JSONObject falControl(JSONObject request) { throw new AssertionError("unrelated credential write"); }
  void liveControl(JSONObject request) { throw new AssertionError("unrelated credential write"); }
  void mossControl(JSONObject request) { throw new AssertionError("unrelated credential write"); }
  JSONObject falCredential() { throw new AssertionError("credential read"); }
  JSONObject liveCredential() { throw new AssertionError("credential read"); }
  JSONObject mossCredential() { throw new AssertionError("credential read"); }
  String displayKey(JSONObject request) { throw new AssertionError("credential display"); }
}
