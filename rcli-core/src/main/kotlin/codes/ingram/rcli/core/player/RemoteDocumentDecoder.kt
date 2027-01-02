package codes.ingram.rcli.core.player

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.SystemClock
import androidx.compose.remote.core.operations.Header
import java.io.ByteArrayInputStream
import java.io.DataInputStream

/**
 * Canonical hardened decoder for untrusted RemoteCompose (`.rc`) byte streams.
 *
 * Validates the header prefix, wraps reads in [BoundsCheckedWireBuffer], installs bounds-checked
 * companion operations, verifies there is no truncated tail read, and enforces a single leading
 * [Header] operation. All non-[Error] decode failures are normalized to [IllegalArgumentException].
 */
public object RemoteDocumentDecoder {
  private const val HEADER_VERSION_PREFIX_BYTES: Int = 13
  private const val HEADER_MAGIC_THRESHOLD: Int = 0x10000
  private const val HEADER_MAJOR_VERSION_MASK: Int = 0xFFFF

  /**
   * Decodes and validates a RemoteCompose document from [bytes] using [clock].
   *
   * Supports both uncompressed and compressed v8 `.rc` streams without mutating [bytes].
   *
   * @throws IllegalArgumentException if [bytes] is empty, truncated, or malformed.
   */
  public fun decode(bytes: ByteArray, clock: RemoteClock = SystemClock()): CoreDocument {
    require(bytes.isNotEmpty()) { "RemoteCompose document bytes must not be empty" }
    val copy = bytes.copyOf()
    val decodeResult = runCatching {
      validateHeaderPrefix(copy)
      val header = Header.readDirect(ByteArrayInputStream(copy))
      val wireBuffer = BoundsCheckedWireBuffer(copy)
      val apiLevel = Header.peekApiLevel(wireBuffer)
      val profiles = if (apiLevel >= REMOTE_COMPOSE_API_LEVEL_V7) header.profiles else 0
      val buffer =
        RemoteComposeBuffer().apply {
          setBuffer(wireBuffer)
          installBoundsCheckedCompanionOperations(apiLevel = apiLevel, profiles = profiles)
        }
      val decoded = CoreDocument(clock).apply { initFromBuffer(buffer) }
      val finalWireBuffer = buffer.buffer
      require(finalWireBuffer.index <= finalWireBuffer.size()) {
        "Truncated RemoteCompose stream: read index ${finalWireBuffer.index} > " +
          "size ${finalWireBuffer.size()}"
      }
      decoded
    }
    val failure = decodeResult.exceptionOrNull()
    if (failure != null) {
      if (failure is Error) throw failure
      throw IllegalArgumentException(
        "Failed to decode RemoteCompose document: ${failure.message}",
        failure,
      )
    }
    val decoded = decodeResult.getOrThrow()
    require(decoded.operations.firstOrNull() is Header) {
      "Invalid RemoteCompose document: missing leading Header operation"
    }
    require(decoded.operations.count { it is Header } == 1) {
      "Invalid RemoteCompose document: unexpected duplicate Header operations"
    }
    return decoded
  }

  private fun validateHeaderPrefix(bytes: ByteArray) {
    require(bytes.size >= HEADER_VERSION_PREFIX_BYTES) {
      "Truncated RemoteCompose header: expected at least $HEADER_VERSION_PREFIX_BYTES bytes, " +
        "got ${bytes.size}"
    }
    val input = DataInputStream(ByteArrayInputStream(bytes))
    val opCode = input.readUnsignedByte()
    require(opCode == Operations.HEADER) {
      "Invalid RemoteCompose header opcode: expected ${Operations.HEADER}, got $opCode"
    }
    val rawMajor = input.readInt()
    val minor = input.readInt()
    val patch = input.readInt()
    val major =
      if (rawMajor < HEADER_MAGIC_THRESHOLD) {
        rawMajor
      } else {
        rawMajor and HEADER_MAJOR_VERSION_MASK
      }
    require(major >= 1 && minor >= 0 && patch >= 0) {
      "Invalid RemoteCompose header version: $major.$minor.$patch"
    }
  }
}
