package codes.ingram.rcli.core.player

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.DrawRect
import androidx.compose.remote.core.operations.Header
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class RemoteDocumentDecoderTest {
  @Test
  fun decode_uncompressedAndCompressedDocuments_returnsCoreDocumentWithoutMutatingInput() {
    val wb = WireBuffer(128)
    writeV8Header(wb, width = 320, height = 240)
    DrawRect.apply(wb, 0f, 0f, 100f, 50f)
    val rawBytes = wb.buffer.copyOf(wb.size)
    val compressedBytes = Header.compressDocument(rawBytes, rawBytes.size)

    for (bytes in listOf(rawBytes, compressedBytes)) {
      val snapshot = bytes.copyOf()
      val document = RemoteDocumentDecoder.decode(bytes)
      assertThat(document.operations.firstOrNull()).isInstanceOf(Header::class.java)
      assertThat(document.operations.any { it is DrawRect }).isTrue()
      assertThat(bytes).isEqualTo(snapshot)
    }
  }

  @Test
  fun decode_malformedOrTruncatedStreams_throwsIllegalArgument() {
    // Empty stream.
    assertFailsWith<IllegalArgumentException> { RemoteDocumentDecoder.decode(ByteArray(0)) }

    // Truncated header (< 13 bytes).
    assertFailsWith<IllegalArgumentException> {
      RemoteDocumentDecoder.decode(byteArrayOf(Operations.HEADER.toByte(), 0, 0, 0, 1))
    }

    // Wrong leading opcode.
    assertFailsWith<IllegalArgumentException> {
      RemoteDocumentDecoder.decode(ByteArray(32) { 42 })
    }

    // Truncated uncompressed body after valid header.
    val wb = WireBuffer(128)
    writeV8Header(wb, width = 100, height = 100)
    DrawRect.apply(wb, 0f, 0f, 50f, 50f)
    val rawBytes = wb.buffer.copyOf(wb.size)
    assertFailsWith<IllegalArgumentException> {
      RemoteDocumentDecoder.decode(rawBytes.copyOf(rawBytes.size - 5))
    }

    // Truncated compressed v8 stream.
    val compressedBytes = Header.compressDocument(rawBytes, rawBytes.size)
    assertFailsWith<IllegalArgumentException> {
      RemoteDocumentDecoder.decode(compressedBytes.copyOf(compressedBytes.size - 4))
    }

    // Duplicate Header operation.
    val dup = WireBuffer(256)
    writeV8Header(dup, width = 100, height = 100)
    writeV8Header(dup, width = 100, height = 100)
    assertFailsWith<IllegalArgumentException> {
      RemoteDocumentDecoder.decode(dup.buffer.copyOf(dup.size))
    }
  }
}
