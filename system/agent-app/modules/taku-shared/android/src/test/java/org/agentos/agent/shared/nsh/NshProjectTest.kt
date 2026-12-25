package org.agentos.agent.shared.nsh

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NshProjectTest {
  private fun raw() = JSONObject("""{"presentationRef":"panel:p","artifactKey":"k","projectId":"taku.x","projectRevision":3,"params":{"a":1}}""")

  @Test fun readsACompleteProject() =
    assertEquals(NshProject("panel:p", "k", "taku.x", 3L, """{"a":1}"""), NshProject.parse(raw()))

  @Test fun aProjectMissingAnyPartIsNotShown() {
    assertNull(NshProject.parse(null))
    for (part in listOf("presentationRef", "artifactKey", "projectId", "projectRevision")) {
      assertNull(part, NshProject.parse(raw().apply { remove(part) }))
    }
  }
}
