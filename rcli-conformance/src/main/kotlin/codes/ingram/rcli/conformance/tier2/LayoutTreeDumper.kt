package codes.ingram.rcli.conformance.tier2

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.operations.layout.Component
import java.util.Collections
import java.util.Locale
import kotlin.math.abs

/** Canonical visibility state of a laid-out RemoteCompose component. */
enum class LayoutVisibility {
  VISIBLE,
  INVISIBLE,
  GONE,
}

/** Immutable snapshot of a single laid-out RemoteCompose component node and its children. */
data class LayoutNode(
  val id: Int,
  val type: String,
  val depth: Int,
  val x: Float,
  val y: Float,
  val width: Float,
  val height: Float,
  val visibility: LayoutVisibility,
  val children: List<LayoutNode> = emptyList(),
)

/** Classification of a structural or geometric divergence between two layout trees. */
enum class LayoutDiffKind {
  MISSING_NODE,
  EXTRA_NODE,
  ID_MISMATCH,
  TYPE_MISMATCH,
  VISIBILITY_MISMATCH,
  BOUNDS_EXCEEDED_TOLERANCE,
}

/** Single structured difference produced by [LayoutTreeDumper.diff]. */
data class LayoutDiffEntry(
  val path: String,
  val kind: LayoutDiffKind,
  val expected: String?,
  val actual: String?,
  val detail: String,
)

/**
 * Extracts, canonically formats, and structurally diffs RemoteCompose layout component trees for
 * Tier 2 layout-bounds conformance verification.
 */
object LayoutTreeDumper {
  /** Default geometric comparison tolerance in pixels. */
  const val DEFAULT_TOLERANCE_PX: Float = 1.0f

  /**
   * Extracts an immutable [LayoutNode] tree from [document]'s root layout component, or `null` if
   * the document has no root layout component.
   */
  fun extract(document: CoreDocument): LayoutNode? =
    document.rootLayoutComponent?.let { extract(it) }

  /** Extracts an immutable [LayoutNode] tree starting at [root] (depth `0`). */
  fun extract(root: Component): LayoutNode = buildLayoutNode(root, depth = 0)

  /**
   * Formats [document]'s layout tree into the canonical multi-line representation, or `""` when the
   * document has no root layout component.
   */
  fun dump(document: CoreDocument): String = format(extract(document))

  /**
   * Formats [root] into the canonical multi-line representation: `LAYOUT id=<id>
   * type=<SimpleClassName> x=<x> y=<y> w=<w> h=<h> vis=<VISIBLE|INVISIBLE|GONE>` with 2-space
   * indentation per depth level and `Locale.ROOT` 1-decimal float formatting.
   */
  fun format(root: LayoutNode?): String {
    if (root == null) return ""
    val lines = ArrayList<String>()
    appendFormattedNode(root, lines)
    return lines.joinToString("\n")
  }

  /**
   * Parses a canonical multi-line layout dump produced by [format], [dump], or
   * `DocumentInspector.dumpLayoutTree` back into an immutable [LayoutNode] tree.
   *
   * Returns `null` for an empty string `""`. Rejects malformed lines, `\r` line endings, odd/tab
   * indentation, skipped depth levels, multiple roots, out-of-range IDs, invalid visibility names,
   * and non-canonical coordinate tokens with [IllegalArgumentException].
   */
  fun parse(dump: String): LayoutNode? {
    if (dump.isEmpty()) return null
    require(!dump.contains('\r')) { "Canonical layout dump must use LF line endings" }
    val stack = ArrayDeque<ParsedNode>()
    fun collapseOne() {
      val top = stack.removeLast()
      val built = top.node.copy(children = Collections.unmodifiableList(top.children))
      stack.last().children.add(built)
    }
    for ((index, line) in dump.split('\n').withIndex()) {
      val lineNumber = index + 1
      val parsed = parseLayoutLine(line, lineNumber)
      if (index == 0) {
        require(parsed.node.depth == 0) { "Line 1 must have depth 0, was ${parsed.node.depth}" }
      } else {
        require(parsed.node.depth in 1..stack.size) {
          "Line $lineNumber has invalid depth ${parsed.node.depth} (expected 1..${stack.size})"
        }
        while (stack.size > parsed.node.depth) collapseOne()
      }
      stack.addLast(parsed)
    }
    while (stack.size > 1) collapseOne()
    val root = stack.removeLast()
    return root.node.copy(children = Collections.unmodifiableList(root.children))
  }

  /**
   * Structurally compares [expected] and [actual] layout trees, reporting missing/extra nodes,
   * identity/type/visibility mismatches, and bounds differing by more than [tolerancePx] (or
   * containing non-finite values).
   */
  fun diff(
    expected: LayoutNode?,
    actual: LayoutNode?,
    tolerancePx: Float = DEFAULT_TOLERANCE_PX,
  ): List<LayoutDiffEntry> {
    require(tolerancePx.isFinite() && tolerancePx >= 0f) {
      "tolerancePx must be finite and >= 0, was $tolerancePx"
    }
    return when {
      expected == null && actual == null -> emptyList()
      expected != null && actual == null ->
        listOf(
          LayoutDiffEntry(
            "/",
            LayoutDiffKind.MISSING_NODE,
            summarizeNode(expected),
            null,
            "Expected root node is missing",
          ),
        )
      expected == null && actual != null ->
        listOf(
          LayoutDiffEntry(
            "/",
            LayoutDiffKind.EXTRA_NODE,
            null,
            summarizeNode(actual),
            "Unexpected root node present",
          ),
        )
      else ->
        ArrayList<LayoutDiffEntry>().also { diffs ->
          compareLayoutNodes(checkNotNull(expected), checkNotNull(actual), "/", tolerancePx, diffs)
        }
    }
  }

  /** Convenience overload extracting and diffing the layout trees of two [CoreDocument]s. */
  fun diff(
    expectedDoc: CoreDocument,
    actualDoc: CoreDocument,
    tolerancePx: Float = DEFAULT_TOLERANCE_PX,
  ): List<LayoutDiffEntry> = diff(extract(expectedDoc), extract(actualDoc), tolerancePx)
}

private fun buildLayoutNode(component: Component, depth: Int): LayoutNode {
  val childComponents = ArrayList<Component>()
  component.getComponents(childComponents)
  return LayoutNode(
    id = component.componentId,
    type = component.javaClass.simpleName.ifEmpty { component.javaClass.name },
    depth = depth,
    x = normalizeZero(component.x),
    y = normalizeZero(component.y),
    width = normalizeZero(component.width),
    height = normalizeZero(component.height),
    visibility = resolveVisibility(component),
    children = childComponents.map { child -> buildLayoutNode(child, depth + 1) },
  )
}

private fun resolveVisibility(component: Component): LayoutVisibility =
  when {
    component.isGone -> LayoutVisibility.GONE
    component.isInvisible -> LayoutVisibility.INVISIBLE
    else -> LayoutVisibility.VISIBLE
  }

private fun appendFormattedNode(node: LayoutNode, out: MutableList<String>) {
  val indent = "  ".repeat(node.depth.coerceAtLeast(0))
  out.add(
    "${indent}LAYOUT id=${node.id} type=${node.type}" +
      " x=${formatFloat(node.x)} y=${formatFloat(node.y)}" +
      " w=${formatFloat(node.width)} h=${formatFloat(node.height)}" +
      " vis=${node.visibility.name}",
  )
  for (child in node.children) appendFormattedNode(child, out)
}

private fun compareLayoutNodes(
  expected: LayoutNode,
  actual: LayoutNode,
  path: String,
  tolerancePx: Float,
  diffs: MutableList<LayoutDiffEntry>,
) {
  if (expected.id != actual.id) {
    diffs.add(
      LayoutDiffEntry(
        path,
        LayoutDiffKind.ID_MISMATCH,
        expected.id.toString(),
        actual.id.toString(),
        "Component id mismatch: expected ${expected.id}, actual ${actual.id}",
      ),
    )
  }
  if (expected.type != actual.type) {
    diffs.add(
      LayoutDiffEntry(
        path,
        LayoutDiffKind.TYPE_MISMATCH,
        expected.type,
        actual.type,
        "Component type mismatch: expected ${expected.type}, actual ${actual.type}",
      ),
    )
  }
  if (expected.visibility != actual.visibility) {
    val (expVis, actVis) = expected.visibility.name to actual.visibility.name
    diffs.add(
      LayoutDiffEntry(
        path,
        LayoutDiffKind.VISIBILITY_MISMATCH,
        expVis,
        actVis,
        "Visibility mismatch: expected $expVis, actual $actVis",
      ),
    )
  }
  compareBound("x", expected.x, actual.x, path, tolerancePx, diffs)
  compareBound("y", expected.y, actual.y, path, tolerancePx, diffs)
  compareBound("w", expected.width, actual.width, path, tolerancePx, diffs)
  compareBound("h", expected.height, actual.height, path, tolerancePx, diffs)

  val maxChildren = maxOf(expected.children.size, actual.children.size)
  for (index in 0 until maxChildren) {
    val childPath = if (path == "/") "/$index" else "$path/$index"
    when {
      index >= actual.children.size ->
        diffs.add(
          LayoutDiffEntry(
            childPath,
            LayoutDiffKind.MISSING_NODE,
            summarizeNode(expected.children[index]),
            null,
            "Missing expected child at index $index",
          ),
        )
      index >= expected.children.size ->
        diffs.add(
          LayoutDiffEntry(
            childPath,
            LayoutDiffKind.EXTRA_NODE,
            null,
            summarizeNode(actual.children[index]),
            "Unexpected extra child at index $index",
          ),
        )
      else ->
        compareLayoutNodes(
          expected.children[index],
          actual.children[index],
          childPath,
          tolerancePx,
          diffs,
        )
    }
  }
}

private fun compareBound(
  field: String,
  expected: Float,
  actual: Float,
  path: String,
  tolerancePx: Float,
  diffs: MutableList<LayoutDiffEntry>,
) {
  if (!expected.isFinite() || !actual.isFinite()) {
    val expStr = formatFloat(expected)
    val actStr = formatFloat(actual)
    diffs.add(
      LayoutDiffEntry(
        path,
        LayoutDiffKind.BOUNDS_EXCEEDED_TOLERANCE,
        "$field=$expStr",
        "$field=$actStr",
        "Non-finite bound for $field: expected $expStr, actual $actStr",
      ),
    )
    return
  }
  val delta = abs(expected.toDouble() - actual.toDouble())
  if (delta > tolerancePx.toDouble()) {
    val deltaStr = String.format(Locale.ROOT, "%.1f", delta)
    diffs.add(
      LayoutDiffEntry(
        path,
        LayoutDiffKind.BOUNDS_EXCEEDED_TOLERANCE,
        "$field=${formatFloat(expected)}",
        "$field=${formatFloat(actual)}",
        "$field delta $deltaStr exceeds tolerance ${formatFloat(tolerancePx)}",
      ),
    )
  }
}

private fun summarizeNode(node: LayoutNode): String = "${node.type}(id=${node.id})"

private fun formatFloat(value: Float): String =
  when {
    value.isNaN() -> "NaN"
    value.isInfinite() -> if (value > 0f) "Infinity" else "-Infinity"
    else -> {
      val formatted = String.format(Locale.ROOT, "%.1f", normalizeZero(value))
      if (formatted == "-0.0") "0.0" else formatted
    }
  }

private val LAYOUT_LINE_REGEX =
  Regex(
    "^LAYOUT id=(-?\\d+) type=(\\S+) x=(\\S+) y=(\\S+) w=(\\S+) h=(\\S+) " +
      "vis=(VISIBLE|INVISIBLE|GONE)$",
  )

private val FINITE_FLOAT_REGEX = Regex("^-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?$")

private class ParsedNode(val node: LayoutNode) {
  val children: ArrayList<LayoutNode> = ArrayList()
}

private fun parseLayoutLine(line: String, lineNumber: Int): ParsedNode {
  var spaces = 0
  while (spaces < line.length && line[spaces] == ' ') spaces++
  require(spaces < line.length) { "Line $lineNumber in layout dump must not be blank" }
  require(spaces % 2 == 0) { "Line $lineNumber has odd indentation ($spaces spaces)" }
  val body = line.substring(spaces)
  val m =
    requireNotNull(LAYOUT_LINE_REGEX.matchEntire(body)) {
      "Line $lineNumber does not match canonical layout dump syntax: '$body'"
    }
  val id = requireNotNull(m.groupValues[1].toIntOrNull()) { "Line $lineNumber has invalid id" }
  return ParsedNode(
    LayoutNode(
      id = id,
      type = m.groupValues[2],
      depth = spaces / 2,
      x = parseCoordinate(m.groupValues[3], "x", lineNumber),
      y = parseCoordinate(m.groupValues[4], "y", lineNumber),
      width = parseCoordinate(m.groupValues[5], "w", lineNumber),
      height = parseCoordinate(m.groupValues[6], "h", lineNumber),
      visibility = LayoutVisibility.valueOf(m.groupValues[7]),
    ),
  )
}

private fun parseCoordinate(token: String, field: String, lineNumber: Int): Float =
  when (token) {
    "NaN" -> Float.NaN
    "Infinity" -> Float.POSITIVE_INFINITY
    "-Infinity" -> Float.NEGATIVE_INFINITY
    else -> {
      require(FINITE_FLOAT_REGEX.matches(token)) { "Line $lineNumber invalid $field='$token'" }
      val parsed = token.toFloatOrNull()
      require(parsed != null && parsed.isFinite()) { "Line $lineNumber overflow $field='$token'" }
      normalizeZero(parsed)
    }
  }
