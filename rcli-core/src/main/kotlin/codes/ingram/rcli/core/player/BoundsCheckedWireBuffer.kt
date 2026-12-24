package codes.ingram.rcli.core.player

import androidx.compose.remote.core.CompanionOperation
import androidx.compose.remote.core.Limits
import androidx.compose.remote.core.Operation
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.loom.PatternDefine

/**
 * Bounds-checked [WireBuffer] subclass for decoding untrusted `.rc` streams.
 *
 * Validates remaining byte availability before primitive reads and validates length-prefixed byte
 * and UTF-8 slices (`readBuffer()`, `readBuffer(maxSize)`, and by delegation `readUTF8()`) against
 * both remaining stream bytes and caller-supplied maximums, throwing [IllegalArgumentException]
 * instead of attempting unbounded allocations or reading past [size].
 */
internal class BoundsCheckedWireBuffer(bytes: ByteArray) : WireBuffer(bytes, bytes.size) {
  override fun readBoolean(): Boolean {
    ensureRemaining(1)
    return super.readBoolean()
  }

  override fun readByte(): Int {
    ensureRemaining(1)
    return super.readByte()
  }

  override fun readShort(): Int {
    ensureRemaining(Short.SIZE_BYTES)
    return super.readShort()
  }

  override fun peekInt(): Int {
    ensureRemaining(Int.SIZE_BYTES)
    return super.peekInt()
  }

  override fun readInt(): Int {
    ensureRemaining(Int.SIZE_BYTES)
    return super.readInt()
  }

  override fun readLong(): Long {
    ensureRemaining(Long.SIZE_BYTES)
    return super.readLong()
  }

  override fun readBuffer(): ByteArray {
    val length = readInt()
    return readCheckedSlice(length, maxSize = Int.MAX_VALUE)
  }

  override fun readBuffer(maxSize: Int): ByteArray {
    val length = readInt()
    return readCheckedSlice(length, maxSize = maxSize)
  }

  private fun ensureRemaining(byteCount: Int) {
    val currentIndex = index
    val totalSize = size()
    require(currentIndex in 0..totalSize && byteCount <= totalSize - currentIndex) {
      "Truncated RemoteCompose stream: need $byteCount bytes at index $currentIndex " +
        "(size=$totalSize)"
    }
  }

  private fun readCheckedSlice(length: Int, maxSize: Int): ByteArray {
    val currentIndex = index
    val totalSize = size()
    require(currentIndex in 0..totalSize) {
      "Invalid RemoteCompose buffer index $currentIndex (size=$totalSize)"
    }
    val remaining = totalSize - currentIndex
    require(length >= 0 && length <= maxSize && length <= remaining) {
      "Invalid RemoteCompose buffer length $length (remaining=$remaining, maxSize=$maxSize)"
    }
    val slice = buffer.copyOfRange(currentIndex, currentIndex + length)
    index = currentIndex + length
    return slice
  }
}

internal const val REMOTE_COMPOSE_API_LEVEL_V7: Int = 7

private const val PARTICLE_COMPARE_FIXED_HEADER_BYTES: Int =
  Int.SIZE_BYTES + Short.SIZE_BYTES + Float.SIZE_BYTES + Float.SIZE_BYTES
private const val PARTICLE_EQUATION_DIM_HEADER_BYTES: Int = 2
private const val MAX_PARTICLE_EQUATION_LENGTH: Int = 46
private const val EQUATION_LENGTH_MASK: Int = 0xFFFF
private const val EQUATION_FLAG_SHIFT: Int = 16
private const val MAX_PATTERN_VALIDATION_DEPTH: Int = 16

/**
 * Installs bounds-checked [CompanionOperation] wrappers on [RemoteComposeBuffer] for upstream
 * operations that can otherwise allocate unbounded arrays before checking remaining wire bytes:
 * - [Operations.PARTICLE_COMPARE]: upstream `ParticlesCompare.read` bounds-checks only the first
 *   equation list count and allocates `new float[count][]` / `new int[count]` for the second list
 *   without an upper-bound check.
 * - [Operations.MACRO_DEFINE]: upstream `ExpansionContext.inflateBody` later inflates macro body
 *   bytes using a fresh unchecked `WireBuffer` and default companion table; pre-validating the body
 *   here enforces the same bounds checks on nested macro payloads.
 */
internal fun RemoteComposeBuffer.installBoundsCheckedCompanionOperations(
  apiLevel: Int,
  profiles: Int,
  patternDepth: Int = 0,
) {
  if (apiLevel == -1) return
  val baseOps = Operations.getOperations(apiLevel, profiles) ?: return
  val particleCompare = baseOps.get(Operations.PARTICLE_COMPARE)
  val patternDefine = baseOps.get(Operations.MACRO_DEFINE)
  if (particleCompare == null && patternDefine == null) return

  val hardenedOps = Operations.UniqueIntMap<CompanionOperation>()
  hardenedOps.putAll(baseOps)
  if (particleCompare != null) {
    hardenedOps.remove(Operations.PARTICLE_COMPARE)
    hardenedOps.put(Operations.PARTICLE_COMPARE, boundsCheckedParticlesCompare(particleCompare))
  }
  if (patternDefine != null) {
    hardenedOps.remove(Operations.MACRO_DEFINE)
    hardenedOps.put(
      Operations.MACRO_DEFINE,
      boundsCheckedPatternDefine(
        delegate = patternDefine,
        apiLevel = apiLevel,
        profiles = profiles,
        depth = patternDepth,
      ),
    )
  }
  setVersion(apiLevel, profiles, hardenedOps)
}

private fun boundsCheckedParticlesCompare(delegate: CompanionOperation): CompanionOperation =
  CompanionOperation { buffer, operations ->
    val savedIndex = buffer.index
    try {
      validateParticlesComparePayload(buffer)
    } finally {
      buffer.index = savedIndex
    }
    delegate.read(buffer, operations)
  }

private fun validateParticlesComparePayload(buffer: WireBuffer) {
  skipCheckedBytes(buffer, PARTICLE_COMPARE_FIXED_HEADER_BYTES)

  val conditionLength = buffer.readInt()
  val remainingAfterCondition = maxOf(0, buffer.size() - buffer.index)
  val maxConditionLength =
    minOf(MAX_PARTICLE_EQUATION_LENGTH, remainingAfterCondition / Float.SIZE_BYTES)
  require(conditionLength in 0..maxConditionLength) {
    "Invalid ParticlesCompare condition length $conditionLength " +
      "(remaining=$remainingAfterCondition)"
  }
  skipCheckedBytes(buffer, conditionLength * Float.SIZE_BYTES)

  validateParticlesCompareEquationList(buffer, listName = "first")
  validateParticlesCompareEquationList(buffer, listName = "second")
}

private fun validateParticlesCompareEquationList(buffer: WireBuffer, listName: String) {
  val count = buffer.readInt()
  val remainingAfterCount = maxOf(0, buffer.size() - buffer.index)
  val maxCount = minOf(Limits.MAX_PARTICLE_FLOAT_ARRAY_SIZE, remainingAfterCount / Int.SIZE_BYTES)
  require(count in 0..maxCount) {
    "Invalid ParticlesCompare $listName equation count $count (remaining=$remainingAfterCount)"
  }
  repeat(count) { validateParticlesCompareEquation(buffer, listName) }
}

private fun validateParticlesCompareEquation(buffer: WireBuffer, listName: String) {
  val packedHeader = buffer.readInt()
  val length = packedHeader and EQUATION_LENGTH_MASK
  val hasDimHeader = (packedHeader ushr EQUATION_FLAG_SHIFT) and EQUATION_LENGTH_MASK
  if (hasDimHeader != 0) {
    skipCheckedBytes(buffer, PARTICLE_EQUATION_DIM_HEADER_BYTES)
  }
  val remainingAfterHeader = maxOf(0, buffer.size() - buffer.index)
  val maxLength = minOf(MAX_PARTICLE_EQUATION_LENGTH, remainingAfterHeader / Float.SIZE_BYTES)
  require(length <= maxLength) {
    "Invalid ParticlesCompare $listName equation length $length (remaining=$remainingAfterHeader)"
  }
  skipCheckedBytes(buffer, length * Float.SIZE_BYTES)
}

private fun skipCheckedBytes(buffer: WireBuffer, byteCount: Int) {
  val currentIndex = buffer.index
  val totalSize = buffer.size()
  require(byteCount >= 0 && currentIndex in 0..totalSize && byteCount <= totalSize - currentIndex) {
    "Truncated ParticlesCompare payload: need $byteCount bytes at index $currentIndex " +
      "(size=$totalSize)"
  }
  buffer.index = currentIndex + byteCount
}

private fun boundsCheckedPatternDefine(
  delegate: CompanionOperation,
  apiLevel: Int,
  profiles: Int,
  depth: Int,
): CompanionOperation = CompanionOperation { buffer, operations ->
  val sizeBefore = operations.size
  delegate.read(buffer, operations)
  if (operations.size > sizeBefore) {
    val defined = operations.last() as? PatternDefine
    val body = defined?.body
    if (body != null && body.isNotEmpty()) {
      require(depth < MAX_PATTERN_VALIDATION_DEPTH) {
        "Maximum PatternDefine nesting depth of $MAX_PATTERN_VALIDATION_DEPTH exceeded"
      }
      val nestedWireBuffer = BoundsCheckedWireBuffer(body.copyOf())
      val nestedBuffer =
        RemoteComposeBuffer().apply {
          setBuffer(nestedWireBuffer)
          installBoundsCheckedCompanionOperations(
            apiLevel = apiLevel,
            profiles = profiles,
            patternDepth = depth + 1,
          )
        }
      nestedBuffer.inflateFromBuffer(ArrayList<Operation>())
    }
  }
}
