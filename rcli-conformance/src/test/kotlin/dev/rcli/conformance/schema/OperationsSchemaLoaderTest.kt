package dev.rcli.conformance.schema

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class OperationsSchemaLoaderTest {
  @Test
  fun loadsUpstreamSchemaFromRemoteGeneratorJar() {
    val schema = OperationsSchemaLoader.load()

    assertThat(schema.targetApiLevel).isAtLeast(7)
    assertThat(schema.operations.size).isGreaterThan(100)

    val byId = schema.operations.associateBy { it.id }
    assertThat(byId[0]?.name).isEqualTo("Header")
    assertThat(byId[42]?.name).isEqualTo("DrawRect")
    assertThat(byId[239]?.name).isEqualTo("CoreText")
  }

  @Test
  fun rejectsEmptyOrDuplicateOpcodeSchemas() {
    assertFailsWith<IllegalArgumentException> {
      OperationsSchemaLoader.parse("""{"schemaVersion":"1","targetApiLevel":8,"operations":[]}""")
    }
    assertFailsWith<IllegalArgumentException> {
      OperationsSchemaLoader.parse(
        """
        {
          "schemaVersion": "1",
          "targetApiLevel": 8,
          "operations": [
            {"id": 42, "name": "DrawRect"},
            {"id": 42, "name": "DuplicateOp"}
          ]
        }
        """
          .trimIndent(),
      )
    }
  }
}
