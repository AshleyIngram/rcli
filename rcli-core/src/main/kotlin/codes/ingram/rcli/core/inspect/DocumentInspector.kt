package codes.ingram.rcli.core.inspect

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.LayoutComponent
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import codes.ingram.rcli.core.profile.OpcodeDiagnostic
import codes.ingram.rcli.core.profile.ProfileCompatibilityReport
import codes.ingram.rcli.core.profile.TerminalProfile
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import java.util.Locale

/** Metadata describing a named variable declaration discovered in a [CoreDocument]. */
public data class NamedVariableInfo(
  public val id: Int,
  public val name: String,
  public val type: Int,
)

/**
 * Structured inspection summary of a [CoreDocument] evaluated against a [TerminalProfile].
 *
 * Includes document metadata, complete nested operation count, deterministically sorted named
 * variable declarations, and a deduplicated [ProfileCompatibilityReport].
 */
public data class DocumentInspection(
  public val apiLevel: Int,
  public val declaredProfiles: Int,
  public val width: Int,
  public val height: Int,
  public val contentDescription: String?,
  public val totalOperations: Int,
  public val namedVariables: List<NamedVariableInfo>,
  public val compatibilityReport: ProfileCompatibilityReport,
)

/**
 * Headless inspector for [CoreDocument] metadata, nested opcode compatibility reports, and
 * canonical layout tree dumps.
 */
public object DocumentInspector {
  private val defaultOpcodeNames: Map<Int, String> by lazy(::loadDefaultOpcodeNames)

  /**
   * Inspects [document] against [profile], walking all top-level and nested operations to collect
   * header metadata, named variables, and per-opcode compatibility diagnostics.
   */
  public fun inspect(
    document: CoreDocument,
    profile: TerminalProfile,
    opcodeNameResolver: (Int) -> String = ::defaultOpcodeName,
  ): DocumentInspection {
    val collected = DocumentTraversal.collect(document)
    val report = buildReport(collected, profile, opcodeNameResolver)
    return DocumentInspection(
      apiLevel = collected.apiLevel,
      declaredProfiles = collected.declaredProfiles,
      width = collected.width,
      height = collected.height,
      contentDescription = collected.contentDescription,
      totalOperations = collected.totalOperations,
      namedVariables = collected.namedVariables,
      compatibilityReport = report,
    )
  }

  /**
   * Builds a deduplicated, opcode-sorted [ProfileCompatibilityReport] covering every operation
   * reachable in [document] under [profile].
   */
  public fun buildCompatibilityReport(
    document: CoreDocument,
    profile: TerminalProfile,
    opcodeNameResolver: (Int) -> String = ::defaultOpcodeName,
  ): ProfileCompatibilityReport {
    val collected = DocumentTraversal.collect(document)
    return buildReport(collected, profile, opcodeNameResolver)
  }

  /**
   * Formats the measured/inflated layout hierarchy of [document] in canonical Tier 2 format:
   * `LAYOUT id=<id> type=<SimpleClassName> x=<x> y=<y> w=<w> h=<h> vis=<VISIBLE|INVISIBLE|GONE>`,
   * indented two spaces per tree depth with [Locale.ROOT] formatting and no trailing newline.
   * Returns `""` if [document] has no root layout component.
   */
  public fun dumpLayoutTree(document: CoreDocument): String {
    val root = document.rootLayoutComponent ?: return ""
    val lines = mutableListOf<String>()
    val visited = IdentityHashMap<Component, Boolean>()
    appendLayoutNode(root, depth = 0, visited = visited, lines = lines)
    return lines.joinToString(separator = "\n")
  }

  /**
   * Resolves a canonical wire opcode name from [Operations] constants, falling back to
   * `"OP_<opcode>"` for unregistered or unknown opcode numbers.
   */
  public fun defaultOpcodeName(opcode: Int): String =
    defaultOpcodeNames[opcode] ?: fallbackOpcodeName(opcode)

  private fun buildReport(
    collected: CollectedDocument,
    profile: TerminalProfile,
    opcodeNameResolver: (Int) -> String,
  ): ProfileCompatibilityReport {
    val diagnostics =
      collected.opcodeCounts.entries.map { (opcode, count) ->
        val resolvedName = opcodeNameResolver(opcode)
        val safeName = if (resolvedName.isBlank()) fallbackOpcodeName(opcode) else resolvedName
        OpcodeDiagnostic(
          opcode = opcode,
          name = safeName,
          supportLevel = profile.opcodeSupport(opcode),
          count = count,
        )
      }
    return ProfileCompatibilityReport(
      profileId = profile.id,
      apiLevel = collected.apiLevel,
      declaredProfiles = collected.declaredProfiles,
      totalOperations = collected.totalOperations,
      diagnostics = diagnostics,
    )
  }
}

private fun appendLayoutNode(
  component: Component,
  depth: Int,
  visited: IdentityHashMap<Component, Boolean>,
  lines: MutableList<String>,
) {
  if (visited.put(component, true) != null) return
  val indent = "  ".repeat(depth)
  val typeName = component.javaClass.simpleName.ifEmpty { component.javaClass.name }
  val x = formatCoordinate(component.x)
  val y = formatCoordinate(component.y)
  val w = formatCoordinate(component.width)
  val h = formatCoordinate(component.height)
  val vis = resolveVisibilityLabel(component)
  lines.add(
    "${indent}LAYOUT id=${component.componentId} type=$typeName x=$x y=$y w=$w h=$h vis=$vis",
  )

  val children = mutableListOf<Component>()
  collectChildComponents(component, visited, children)
  for (child in children) {
    appendLayoutNode(child, depth + 1, visited, lines)
  }
}

private fun collectChildComponents(
  component: Component,
  visited: IdentityHashMap<Component, Boolean>,
  out: MutableList<Component>,
) {
  if (component is LayoutComponent) {
    val layoutChildren = component.childrenComponents
    if (!layoutChildren.isNullOrEmpty()) {
      layoutChildren.filterNotNullTo(out)
      return
    }
  }
  collectChildComponentsFromOps(component.list, visited, out)
}

private fun collectChildComponentsFromOps(
  ops: Iterable<*>?,
  visited: IdentityHashMap<Component, Boolean>,
  out: MutableList<Component>,
) {
  if (ops == null) return
  for (op in ops) {
    when (op) {
      is LayoutComponentContent -> {
        if (visited.put(op, true) == null) {
          collectChildComponents(op, visited, out)
        }
      }
      is Component -> out.add(op)
    }
  }
}

private fun resolveVisibilityLabel(component: Component): String =
  when {
    component.isGone -> "GONE"
    component.isInvisible -> "INVISIBLE"
    else -> "VISIBLE"
  }

private fun formatCoordinate(value: Float): String {
  if (!value.isFinite()) return value.toString()
  val normalized = if (value == 0f) 0f else value
  val formatted = String.format(Locale.ROOT, "%.1f", normalized)
  return if (formatted == "-0.0") "0.0" else formatted
}

private fun fallbackOpcodeName(opcode: Int): String = "OP_$opcode"

private fun loadDefaultOpcodeNames(): Map<Int, String> {
  val map = mutableMapOf<Int, String>()
  for (field in Operations::class.java.declaredFields) {
    val modifiers = field.modifiers
    val isConstantInt =
      Modifier.isPublic(modifiers) &&
        Modifier.isStatic(modifiers) &&
        Modifier.isFinal(modifiers) &&
        field.type == Int::class.javaPrimitiveType
    if (isConstantInt) {
      map[field.getInt(null)] = field.name
    }
  }
  return map
}
