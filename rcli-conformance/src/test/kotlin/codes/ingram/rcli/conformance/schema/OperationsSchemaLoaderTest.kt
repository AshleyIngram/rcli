package codes.ingram.rcli.conformance.schema

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class OperationsSchemaLoaderTest {
  @Test
  fun load_bundledRemoteGeneratorJar_parsesUpstreamOpcodes() {
    val schema = OperationsSchemaLoader.load()

    assertThat(schema.targetApiLevel).isAtLeast(7)
    assertThat(schema.operations.size).isGreaterThan(100)

    val byId = schema.operations.associateBy { it.id }
    assertThat(byId[0]?.name).isEqualTo("Header")
    assertThat(byId[42]?.name).isEqualTo("DrawRect")
    assertThat(byId[239]?.name).isEqualTo("CoreText")
  }

  @Test
  fun parseAndLoad_emptyDuplicateOrMissingSchema_throwsException() {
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
    val emptyLoader = java.net.URLClassLoader(emptyArray(), null)
    emptyLoader.use { loader ->
      assertFailsWith<IllegalStateException> { OperationsSchemaLoader.load(loader) }
    }
  }
}
