package codes.ingram.rcli.core.player

import androidx.compose.remote.core.WireBuffer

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
