package codes.ingram.rcli.app

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.inspect.DocumentInspection
import codes.ingram.rcli.core.inspect.NamedVariableInfo
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.OpcodeDiagnostic
import codes.ingram.rcli.core.profile.ProfileCompatibilityReport
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.kitty.KittyTerminalProfile
import codes.ingram.rcli.lib.RcliPlayer
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.path
import java.nio.file.Path
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Headless inspection subcommand (`rcli inspect <file.rc>`) reporting document header metadata,
 * profile compatibility diagnostics, optional opcode histograms, named variables, layout trees, and
 * structured JSON output.
 */
public class InspectCommand : CliktCommand(name = "inspect") {
  private val file: Path by
    argument(name = "file", help = "Path to a RemoteCompose .rc document")
      .path(mustExist = true, canBeDir = false, mustBeReadable = true)

  private val profileName: String by
    option("--profile", help = "Target terminal profile (standard or kitty)")
      .choice("standard", "kitty", ignoreCase = true)
      .default("standard")

  private val showLayout: Boolean by
    option("--layout", help = "Include measured layout tree dump").flag()

  private val showOps: Boolean by
    option("--ops", help = "Include opcode histogram and compatibility diagnostics").flag()

  private val showVars: Boolean by
    option("--vars", help = "Include named variable declarations table").flag()

  private val jsonOutput: Boolean by
    option("--json", help = "Emit structured JSON instead of text").flag()

  override fun help(context: Context): String =
    "Inspect a RemoteCompose (.rc) document's metadata, compatibility, opcodes, " +
      "variables, and layout."

  override fun run() {
    val bytes = readDocumentBytes(file)
    val clock = ManualRemoteClock(initialMillis = 0L)
    val profile = resolveProfile(profileName)
    val player =
      when (profile) {
        is KittyTerminalProfile -> createKittyPlayer(clock)
        else -> RcliPlayer.standard(clock = clock)
      }

    val (inspection, layoutTree) =
      try {
        withDebugOutputOnStderr {
          val result = player.inspect(bytes)
          val tree = if (showLayout) measureLayoutTree(bytes, profile, clock) else null
          result to tree
        }
      } catch (e: IllegalArgumentException) {
        throw cliError(
          message = "Invalid RemoteCompose document '$file': ${e.message}",
          cause = e,
        )
      }

    if (jsonOutput) {
      echo(formatInspectionJson(file, inspection, layoutTree, showOps, showVars))
    } else {
      echo(formatInspectionText(file, inspection, layoutTree, showOps, showVars))
    }
  }

  private fun measureLayoutTree(
    bytes: ByteArray,
    profile: TerminalProfile,
    clock: ManualRemoteClock,
  ): String {
    val docPlayer =
      TerminalDocumentPlayer(
        profile = profile,
        clock = clock,
        bitmapLoader = NO_OP_BITMAP_LOADER,
      )
    docPlayer.setViewport(TerminalMetrics(columns = DEFAULT_COLS, rows = DEFAULT_ROWS))
    docPlayer.load(bytes.copyOf())
    docPlayer.renderFrame()
    return docPlayer.dumpLayoutTree()
  }

  private companion object {
    private const val DEFAULT_COLS: Int = 80
    private const val DEFAULT_ROWS: Int = 24
  }
}

private fun resolveProfile(name: String): TerminalProfile =
  when (name.lowercase()) {
    "kitty" -> KittyTerminalProfile()
    else -> StandardTerminalProfile()
  }

@OptIn(ExperimentalSerializationApi::class)
private val inspectJson: Json = Json {
  prettyPrint = true
  encodeDefaults = true
  explicitNulls = false
}

@Serializable
private data class InspectReportJson(
  val file: String,
  val profile: String,
  val apiLevel: Int,
  val declaredProfiles: Int,
  val width: Int,
  val height: Int,
  val contentDescription: String? = null,
  val totalOperations: Int,
  val compatibility: CompatibilitySummaryJson,
  val opcodes: List<OpcodeDiagnosticJson>? = null,
  val variables: List<NamedVariableJson>? = null,
  val layoutTree: String? = null,
)

@Serializable
private data class CompatibilitySummaryJson(
  val supportedOpcodeCount: Int,
  val approximatedOpcodeCount: Int,
  val unsupportedOpcodeCount: Int,
  val isFullySupported: Boolean,
)

@Serializable
private data class OpcodeDiagnosticJson(
  val opcode: Int,
  val name: String,
  val supportLevel: String,
  val count: Int,
  val note: String? = null,
)

@Serializable private data class NamedVariableJson(val id: Int, val name: String, val type: Int)

private fun formatInspectionJson(
  file: Path,
  inspection: DocumentInspection,
  layoutTree: String?,
  showOps: Boolean,
  showVars: Boolean,
): String {
  val report = inspection.compatibilityReport
  val payload =
    InspectReportJson(
      file = file.toString(),
      profile = report.profileId,
      apiLevel = inspection.apiLevel,
      declaredProfiles = inspection.declaredProfiles,
      width = inspection.width,
      height = inspection.height,
      contentDescription = inspection.contentDescription,
      totalOperations = inspection.totalOperations,
      compatibility =
        CompatibilitySummaryJson(
          supportedOpcodeCount = report.supportedOpcodeCount,
          approximatedOpcodeCount = report.approximatedOpcodeCount,
          unsupportedOpcodeCount = report.unsupportedOpcodeCount,
          isFullySupported = report.isFullySupported,
        ),
      opcodes = if (showOps) report.diagnostics.map(::toOpcodeJson) else null,
      variables = if (showVars) inspection.namedVariables.map(::toVariableJson) else null,
      layoutTree = layoutTree,
    )
  return inspectJson.encodeToString(payload)
}

private fun toOpcodeJson(diagnostic: OpcodeDiagnostic): OpcodeDiagnosticJson =
  OpcodeDiagnosticJson(
    opcode = diagnostic.opcode,
    name = diagnostic.name,
    supportLevel = diagnostic.supportLevel.name,
    count = diagnostic.count,
    note = diagnostic.note,
  )

private fun toVariableJson(variable: NamedVariableInfo): NamedVariableJson =
  NamedVariableJson(id = variable.id, name = variable.name, type = variable.type)

private fun formatInspectionText(
  file: Path,
  inspection: DocumentInspection,
  layoutTree: String?,
  showOps: Boolean,
  showVars: Boolean,
): String = buildString {
  val report = inspection.compatibilityReport
  appendLine("File: $file")
  appendLine("Profile: ${report.profileId}")
  appendLine("API Level: ${inspection.apiLevel}")
  appendLine("Declared Profiles: ${inspection.declaredProfiles}")
  appendLine("Dimensions: ${inspection.width}x${inspection.height}")
  if (inspection.contentDescription != null) {
    appendLine("Content Description: ${inspection.contentDescription}")
  }
  appendLine("Total Operations: ${inspection.totalOperations}")
  append(formatCompatibilityLine(report))
  if (showOps) {
    appendLine()
    appendOpsSection(report.diagnostics)
  }
  if (showVars) {
    appendLine()
    appendVarsSection(inspection.namedVariables)
  }
  if (layoutTree != null) {
    appendLine()
    appendLine("Layout Tree:")
    if (layoutTree.isEmpty()) {
      append("  (none)")
    } else {
      append(layoutTree)
    }
  }
}

private fun formatCompatibilityLine(report: ProfileCompatibilityReport): String =
  "Compatibility: ${report.supportedOpcodeCount} supported, " +
    "${report.approximatedOpcodeCount} approximated, " +
    "${report.unsupportedOpcodeCount} unsupported " +
    "(fullySupported=${report.isFullySupported})"

private fun StringBuilder.appendOpsSection(diagnostics: List<OpcodeDiagnostic>) {
  appendLine("Opcodes:")
  if (diagnostics.isEmpty()) {
    append("  (none)")
    return
  }
  diagnostics.forEachIndexed { index, diag ->
    if (index > 0) appendLine()
    val noteSuffix = diag.note?.let { " ($it)" } ?: ""
    append("  [${diag.opcode}] ${diag.name} x${diag.count} -> ${diag.supportLevel}$noteSuffix")
  }
}

private fun StringBuilder.appendVarsSection(variables: List<NamedVariableInfo>) {
  appendLine("Named Variables:")
  if (variables.isEmpty()) {
    append("  (none)")
    return
  }
  variables.forEachIndexed { index, variable ->
    if (index > 0) appendLine()
    append("  id=${variable.id} name=${variable.name} type=${variable.type}")
  }
}
