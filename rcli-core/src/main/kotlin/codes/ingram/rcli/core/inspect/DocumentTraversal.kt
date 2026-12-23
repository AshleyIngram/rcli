package codes.ingram.rcli.core.inspect

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operation
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.ColorExpression
import androidx.compose.remote.core.operations.FontData
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.RootContentDescription
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.Container
import androidx.compose.remote.core.operations.layout.ImpulseOperation
import androidx.compose.remote.core.operations.layout.LayoutComponent
import androidx.compose.remote.core.operations.layout.managers.CollapsibleColumnLayout
import androidx.compose.remote.core.operations.layout.managers.CollapsibleRowLayout
import androidx.compose.remote.core.operations.layout.managers.TextInputLayout
import androidx.compose.remote.core.operations.layout.modifiers.ComponentModifiers
import androidx.compose.remote.core.operations.layout.modifiers.DrawContentOperation
import codes.ingram.rcli.core.context.TerminalRemoteContext
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap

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

private const val UNKNOWN_OPCODE = -1
private const val OPCODE_BYTE_MASK = 0xFF
private const val SCRATCH_BUFFER_SIZE = 256
private const val HEADER_MAGIC_NUMBER = 76283904
private const val MAGIC_VERSION_THRESHOLD = 65536
private const val MAGIC_MASK = -65536
private const val MAJOR_VERSION_MASK = 0xFFFF
private const val BASE_API_LEVEL = 6

/**
 * Walks every reachable [Operation] in a [CoreDocument] without double-counting or cycling,
 * extracting exact wire opcodes, header metadata, and [NamedVariable] declarations.
 */
internal object DocumentTraversal {
  private val opcodeCache: ConcurrentHashMap<Class<out Operation>, Int> = ConcurrentHashMap()

  fun collect(document: CoreDocument): CollectedDocument {
    val state = TraversalState()
    visitAll(document.operations, state)
    visitOperation(document.rootLayoutComponent, state)
    visitAll(document.mReferencedOperations?.values, state)
    return buildCollectedDocument(document, state)
  }

  private fun visitOperation(op: Operation?, state: TraversalState) {
    if (op == null || state.visited.put(op, true) != null) return

    when (op) {
      is Header -> if (state.header == null) state.header = op
      is NamedVariable -> {
        val varName: String? = op.mVarName
        if (varName != null) {
          state.namedVariables.add(
            NamedVariableInfo(id = op.mVarId, name = varName, type = op.mVarType),
          )
        }
      }
      is TextData -> {
        val text: String? = op.mText
        if (text != null) {
          state.textsById[op.mTextId] = text
        }
      }
      is RootContentDescription -> {
        state.rootContentDescId = op.contentDescriptionId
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
    if (op is ImpulseOperation) {
      visitOperation(op.process, state)
    }
    if (op is LayoutComponent) {
      visitOperation(op.componentModifiers, state)
      visitOperation(op.layoutContent, state)
      visitOperation(op.canvasOperations, state)
      visitAll(op.childrenComponents, state)
    }
    if (op is ComponentModifiers) {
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
    if (isNonWireWrapper(op)) return UNKNOWN_OPCODE
    val fastPath = fastPathOpcode(op)
    if (fastPath != UNKNOWN_OPCODE) return fastPath

    val opClass = op.javaClass
    val cacheable = !opClass.isAnonymousClass && !opClass.isLocalClass
    if (cacheable) {
      opcodeCache[opClass]?.let {
        return it
      }
    }

    val resolved =
      resolveDeclaredStaticId(opClass).takeIf { it != UNKNOWN_OPCODE }
        ?: extractOpcodeFromWrite(op, scratchBuffer)
    if (cacheable && resolved != UNKNOWN_OPCODE) {
      opcodeCache.putIfAbsent(opClass, resolved)
    }
    return resolved
  }

  private fun buildCollectedDocument(
    document: CoreDocument,
    state: TraversalState,
  ): CollectedDocument {
    val header = state.header
    val headerMeta = probeHeader(header)
    val declaredProfiles =
      if (document.profileMask != 0) document.profileMask else header?.profiles ?: 0
    val rawHeaderDesc = header?.get(Header.DOC_CONTENT_DESCRIPTION)
    val headerDesc =
      when (rawHeaderDesc) {
        is String -> rawHeaderDesc
        is Number -> state.textsById[rawHeaderDesc.toInt()]
        else -> null
      }
    val rootDesc = state.rootContentDescId?.let { state.textsById[it] }
    val sortedVariables =
      state.namedVariables
        .distinct()
        .sortedWith(
          compareBy<NamedVariableInfo> { it.id }.thenBy { it.type }.thenBy { it.name },
        )

    return CollectedDocument(
      apiLevel = headerMeta.apiLevel,
      declaredProfiles = declaredProfiles,
      width = if (document.width > 0) document.width else headerMeta.width,
      height = if (document.height > 0) document.height else headerMeta.height,
      contentDescription = document.contentDescription ?: rootDesc ?: headerDesc,
      totalOperations = state.totalOperations,
      opcodeCounts = state.opcodeCounts,
      namedVariables = sortedVariables,
    )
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

private data class HeaderMetadata(val apiLevel: Int, val width: Int, val height: Int)

private class HeaderProbeDocument : CoreDocument() {
  var majorVersion: Int = 0
    private set

  var minorVersion: Int = 0
    private set

  override fun setVersion(major: Int, minor: Int, patchLevel: Int) {
    majorVersion = major
    minorVersion = minor
    super.setVersion(major, minor, patchLevel)
  }
}

private fun isNonWireWrapper(op: Operation): Boolean =
  op is ComponentModifiers ||
    op.javaClass == Component::class.java ||
    op.javaClass == LayoutComponent::class.java

private fun fastPathOpcode(op: Operation): Int =
  when (op) {
    is Header -> Operations.HEADER
    is DrawContentOperation -> Operations.MODIFIER_DRAW_CONTENT
    is ColorExpression -> Operations.COLOR_EXPRESSIONS
    is CollapsibleColumnLayout -> Operations.LAYOUT_COLLAPSIBLE_COLUMN
    is CollapsibleRowLayout -> Operations.LAYOUT_COLLAPSIBLE_ROW
    is TextInputLayout -> Operations.LAYOUT_TEXT_INPUT
    is BitmapData -> Operations.DATA_BITMAP
    is FontData -> Operations.DATA_FONT
    else -> UNKNOWN_OPCODE
  }

private fun resolveDeclaredStaticId(opClass: Class<out Operation>): Int {
  if (!Modifier.isPublic(opClass.modifiers)) return UNKNOWN_OPCODE
  val method =
    opClass.declaredMethods.firstOrNull { candidate ->
      candidate.name == "id" &&
        candidate.parameterCount == 0 &&
        Modifier.isPublic(candidate.modifiers) &&
        Modifier.isStatic(candidate.modifiers) &&
        candidate.returnType == Int::class.javaPrimitiveType
    } ?: return UNKNOWN_OPCODE
  val invokeResult = runCatching { method.invoke(null) as? Int }
  val failure = invokeResult.exceptionOrNull()
  if (failure is Error) throw failure
  val id = invokeResult.getOrNull() ?: return UNKNOWN_OPCODE
  return if (id in 0..OPCODE_BYTE_MASK) id else UNKNOWN_OPCODE
}

private fun extractOpcodeFromWrite(op: Operation, scratchBuffer: WireBuffer): Int {
  scratchBuffer.reset(0)
  val writeResult = runCatching { op.write(scratchBuffer) }
  val failure = writeResult.exceptionOrNull()
  if (failure is Error) throw failure
  return if (writeResult.isSuccess && scratchBuffer.size() > 0) {
    scratchBuffer.buffer[0].toInt() and OPCODE_BYTE_MASK
  } else {
    UNKNOWN_OPCODE
  }
}

private fun probeHeader(header: Header?): HeaderMetadata {
  if (header == null) return HeaderMetadata(apiLevel = 0, width = 0, height = 0)
  val probeDoc = HeaderProbeDocument()
  val probeContext = TerminalRemoteContext().apply { setDocument(probeDoc) }
  header.apply(probeContext)
  val apiLevel = DocumentTraversal.resolveApiLevel(probeDoc.majorVersion, probeDoc.minorVersion)
  return HeaderMetadata(apiLevel = apiLevel, width = probeDoc.width, height = probeDoc.height)
}
