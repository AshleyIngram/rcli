package codes.ingram.rcli.core.inspect

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operation
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.RootContentDescription
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.Container
import androidx.compose.remote.core.operations.layout.LayoutComponent
import androidx.compose.remote.core.operations.layout.modifiers.ComponentModifiers
import androidx.compose.remote.core.operations.layout.modifiers.DrawContentOperation
import codes.ingram.rcli.core.context.TerminalRemoteContext
import java.util.IdentityHashMap
import java.util.TreeMap

internal data class CollectedDocument(
  val apiLevel: Int,
  val declaredProfiles: Int,
  val width: Int,
  val height: Int,
  val contentDescription: String?,
  val totalOperations: Int,
  val opcodeCounts: Map<Int, Int>,
  val namedVariables: List<NamedVariableInfo>,
)

/**
 * Walks every reachable [Operation] in a [CoreDocument] without double-counting or cycling,
 * extracting exact wire opcodes, header metadata, and [NamedVariable] declarations.
 */
internal object DocumentTraversal {
  private const val UNKNOWN_OPCODE = -1
  private const val OPCODE_BYTE_MASK = 0xFF
  private const val SCRATCH_BUFFER_SIZE = 256
  private const val HEADER_MAGIC_NUMBER = 76283904
  private const val MAGIC_VERSION_THRESHOLD = 65536
  private const val MAGIC_MASK = -65536
  private const val MAJOR_VERSION_MASK = 0xFFFF
  private const val BASE_API_LEVEL = 6
  private val HEADER_VERSION_REGEX = Regex("""^HEADER v(\d+)\.(\d+)\.(\d+)""")

  fun collect(document: CoreDocument): CollectedDocument {
    val state = TraversalState()
    for (op in document.operations) {
      visitOperation(op, state)
    }
    visitOperation(document.rootLayoutComponent, state)
    for (referenced in document.mReferencedOperations.values) {
      visitOperation(referenced, state)
    }
    return buildCollectedDocument(document, state)
  }

  private fun visitOperation(op: Operation?, state: TraversalState) {
    if (op == null || state.visited.put(op, true) != null) return

    when (op) {
      is Header -> if (state.header == null) state.header = op
      is NamedVariable -> {
        state.namedVariables.add(
          NamedVariableInfo(id = op.mVarId, name = op.mVarName, type = op.mVarType),
        )
      }
      is TextData -> state.textsById[op.mTextId] = op.mText
      is RootContentDescription -> {
        if (state.rootContentDescId == null) {
          state.rootContentDescId = op.contentDescriptionId
        }
      }
    }

    val opcode = extractOpcode(op, state.scratchBuffer)
    if (opcode != UNKNOWN_OPCODE) {
      state.opcodeCounts[opcode] = (state.opcodeCounts[opcode] ?: 0) + 1
      state.totalOperations++
    }

    visitChildren(op, state)
  }

  private fun visitChildren(op: Operation, state: TraversalState) {
    if (op is Container) {
      visitAll(op.list, state)
    }
    if (op is LayoutComponent) {
      visitOperation(op.componentModifiers, state)
      visitOperation(op.layoutContent, state)
      visitOperation(op.canvasOperations, state)
      visitAll(op.childrenComponents, state)
    }
    if (op is ComponentModifiers) {
      visitAll(op.list, state)
      visitAll(op.modifiersList, state)
    }
  }

  private fun visitAll(items: Iterable<*>?, state: TraversalState) {
    if (items == null) return
    for (item in items) {
      if (item is Operation) {
        visitOperation(item, state)
      }
    }
  }

  private fun extractOpcode(op: Operation, scratchBuffer: WireBuffer): Int {
    if (op is ComponentModifiers) return UNKNOWN_OPCODE
    if (op.javaClass == Component::class.java || op.javaClass == LayoutComponent::class.java) {
      return UNKNOWN_OPCODE
    }
    if (op is Header) return Operations.HEADER
    if (op is DrawContentOperation) return Operations.MODIFIER_DRAW_CONTENT

    scratchBuffer.reset(0)
    op.write(scratchBuffer)
    return if (scratchBuffer.size() > 0) {
      scratchBuffer.buffer[0].toInt() and OPCODE_BYTE_MASK
    } else {
      UNKNOWN_OPCODE
    }
  }

  private fun buildCollectedDocument(
    document: CoreDocument,
    state: TraversalState,
  ): CollectedDocument {
    val header = state.header
    val apiLevel = extractApiLevel(header, state.scratchBuffer)
    val declaredProfiles =
      if (document.profileMask != 0) document.profileMask else header?.profiles ?: 0

    var headerWidth = (header?.get(Header.DOC_WIDTH) as? Number)?.toInt() ?: 0
    var headerHeight = (header?.get(Header.DOC_HEIGHT) as? Number)?.toInt() ?: 0
    if (header != null && headerWidth == 0 && headerHeight == 0) {
      val scratchDoc = CoreDocument()
      val scratchContext = TerminalRemoteContext().apply { setDocument(scratchDoc) }
      header.apply(scratchContext)
      headerWidth = scratchDoc.width
      headerHeight = scratchDoc.height
    }

    val headerDesc = header?.get(Header.DOC_CONTENT_DESCRIPTION) as? String
    val rootDesc = state.rootContentDescId?.let { state.textsById[it] }
    val sortedVariables =
      state.namedVariables
        .distinct()
        .sortedWith(
          compareBy<NamedVariableInfo> { it.id }.thenBy { it.type }.thenBy { it.name },
        )

    return CollectedDocument(
      apiLevel = apiLevel,
      declaredProfiles = declaredProfiles,
      width = if (document.width > 0) document.width else headerWidth,
      height = if (document.height > 0) document.height else headerHeight,
      contentDescription = document.contentDescription ?: headerDesc ?: rootDesc,
      totalOperations = state.totalOperations,
      opcodeCounts = state.opcodeCounts,
      namedVariables = sortedVariables,
    )
  }

  private fun extractApiLevel(header: Header?, scratchBuffer: WireBuffer): Int {
    if (header == null) return 0
    val match = HEADER_VERSION_REGEX.find(header.toString())
    if (match != null) {
      val major = match.groupValues[1].toIntOrNull()
      val minor = match.groupValues[2].toIntOrNull()
      if (major != null && minor != null) {
        return resolveApiLevel(major, minor)
      }
    }
    scratchBuffer.reset(0)
    header.write(scratchBuffer)
    scratchBuffer.setIndex(0)
    return Header.peekApiLevel(scratchBuffer).coerceAtLeast(0)
  }

  internal fun resolveApiLevel(major: Int, minor: Int): Int {
    val normalizedMajor =
      if (major >= MAGIC_VERSION_THRESHOLD) {
        if ((major and MAGIC_MASK) != HEADER_MAGIC_NUMBER) return 0
        major and MAJOR_VERSION_MASK
      } else {
        major
      }
    return when {
      normalizedMajor == 1 && minor >= 0 -> BASE_API_LEVEL + minor
      normalizedMajor == 0 && minor in 0..3 -> BASE_API_LEVEL
      else -> 0
    }
  }

  private class TraversalState {
    val visited: IdentityHashMap<Any, Boolean> = IdentityHashMap()
    val scratchBuffer: WireBuffer = WireBuffer(SCRATCH_BUFFER_SIZE)
    val opcodeCounts: TreeMap<Int, Int> = TreeMap()
    val namedVariables: MutableList<NamedVariableInfo> = mutableListOf()
    val textsById: MutableMap<Int, String> = mutableMapOf()
    var header: Header? = null
    var rootContentDescId: Int? = null
    var totalOperations: Int = 0
  }
}
