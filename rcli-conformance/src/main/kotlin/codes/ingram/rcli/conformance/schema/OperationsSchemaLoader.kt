package codes.ingram.rcli.conformance.schema

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Canonical RemoteCompose wire protocol schema loaded from `remote-generator`. */
@Serializable
data class OperationsSchema(
  val schemaVersion: String,
  val targetApiLevel: Int,
  val operations: List<OperationSchemaEntry>,
)

/** Single RemoteCompose wire operation entry in `schema/operations.json`. */
@Serializable
data class OperationSchemaEntry(
  val id: Int,
  val name: String,
  val category: String = "Uncategorized",
  val description: String = "",
  val profiles: List<String> = emptyList(),
  val isContainer: Boolean = false,
)

/** Loads the authoritative `schema/operations.json` bundled with `remote-generator`. */
object OperationsSchemaLoader {
  private const val SCHEMA_RESOURCE_PATH = "schema/operations.json"

  private val json = Json { ignoreUnknownKeys = true }

  /** Parses `schema/operations.json` from the classpath and validates opcode uniqueness. */
  fun load(
    classLoader: ClassLoader = OperationsSchemaLoader::class.java.classLoader,
  ): OperationsSchema {
    val stream =
      checkNotNull(classLoader.getResourceAsStream(SCHEMA_RESOURCE_PATH)) {
        "Could not locate $SCHEMA_RESOURCE_PATH on classpath (is remote-generator on classpath?)"
      }
    val raw = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    return parse(raw)
  }

  /** Parses raw `operations.json` text and validates basic schema invariants. */
  fun parse(rawJson: String): OperationsSchema {
    val schema = json.decodeFromString(OperationsSchema.serializer(), rawJson)
    require(schema.operations.isNotEmpty()) {
      "operations.json must contain at least one operation"
    }
    val duplicateIds =
      schema.operations.groupingBy { it.id }.eachCount().filterValues { it > 1 }.keys
    require(duplicateIds.isEmpty()) { "Duplicate opcode IDs in operations.json: $duplicateIds" }
    return schema
  }
}
