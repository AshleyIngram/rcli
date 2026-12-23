package codes.ingram.rcli.core.context

import androidx.compose.remote.core.operations.BitmapData
import com.google.common.truth.Truth.assertThat
import java.awt.image.BufferedImage
import java.awt.image.IndexColorModel
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import javax.imageio.ImageIO
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class DecodedBitmapTest {

  @Test
  fun constructor_invalidDimensionsOrPixelCount_throwsIllegalArgument() {
    assertThrows(IllegalArgumentException::class.java) { DecodedBitmap(0, 1, IntArray(0)) }
    assertThrows(IllegalArgumentException::class.java) { DecodedBitmap(1, 0, IntArray(0)) }
    assertThrows(IllegalArgumentException::class.java) { DecodedBitmap(-2, 2, IntArray(4)) }
    assertThrows(IllegalArgumentException::class.java) {
      DecodedBitmap(Int.MAX_VALUE, 2, IntArray(1))
    }
    assertThrows(IllegalArgumentException::class.java) { DecodedBitmap(2, 2, IntArray(3)) }
  }

  @Test
  fun copyArgbPixels_mutatingInputOrReturnedArray_preservesInternalPixels() {
    val input = intArrayOf(0xFF112233.toInt(), 0xFF445566.toInt())
    val bitmap = DecodedBitmap(2, 1, input)

    input[0] = 0x00000000
    assertThat(bitmap.getPixel(0, 0)).isEqualTo(0xFF112233.toInt())

    val copy = bitmap.copyArgbPixels()
    copy[1] = 0x00000000
    assertThat(bitmap.getPixel(1, 0)).isEqualTo(0xFF445566.toInt())
    assertThat(bitmap.copyArgbPixels())
      .isEqualTo(intArrayOf(0xFF112233.toInt(), 0xFF445566.toInt()))
  }

  @Test
  fun getPixel_validAndOutOfBoundsCoordinates_returnsPixelOrThrows() {
    val bitmap = DecodedBitmap(2, 2, intArrayOf(1, 2, 3, 4))

    assertThat(bitmap.getPixel(0, 0)).isEqualTo(1)
    assertThat(bitmap.getPixel(1, 0)).isEqualTo(2)
    assertThat(bitmap.getPixel(0, 1)).isEqualTo(3)
    assertThat(bitmap.getPixel(1, 1)).isEqualTo(4)

    assertThrows(IndexOutOfBoundsException::class.java) { bitmap.getPixel(-1, 0) }
    assertThrows(IndexOutOfBoundsException::class.java) { bitmap.getPixel(2, 0) }
    assertThrows(IndexOutOfBoundsException::class.java) { bitmap.getPixel(0, -1) }
    assertThrows(IndexOutOfBoundsException::class.java) { bitmap.getPixel(0, 2) }
  }

  @Test
  fun equalsAndHashCode_sameVsDifferentPixels_reflectsValueEquality() {
    val a = DecodedBitmap(2, 1, intArrayOf(0xFF010203.toInt(), 0xFF040506.toInt()))
    val b = DecodedBitmap(2, 1, intArrayOf(0xFF010203.toInt(), 0xFF040506.toInt()))
    val differentPixel = DecodedBitmap(2, 1, intArrayOf(0xFF010203.toInt(), 0xFF040507.toInt()))
    val differentShape = DecodedBitmap(1, 2, intArrayOf(0xFF010203.toInt(), 0xFF040506.toInt()))

    assertThat(a).isEqualTo(b)
    assertThat(a.hashCode()).isEqualTo(b.hashCode())
    assertThat(a).isNotEqualTo(differentPixel)
    assertThat(a).isNotEqualTo(differentShape)
  }

  @Test
  fun decode_inlinePngAndPng8888_decodesExactArgbPixels() {
    val expected =
      intArrayOf(
        0xFFFF0000.toInt(),
        0x8000FF00.toInt(),
        0xFF0000FF.toInt(),
        0x00FFFFFF,
      )
    val pngBytes = encodeArgbPng(2, 2, expected)

    val fromPng =
      DefaultBitmapLoader.decode(
        BitmapData.ENCODING_INLINE,
        BitmapData.TYPE_PNG,
        2,
        2,
        pngBytes,
      )
    val fromPng8888 =
      DefaultBitmapLoader.decode(
        BitmapData.ENCODING_INLINE,
        BitmapData.TYPE_PNG_8888,
        2,
        2,
        pngBytes,
      )

    assertThat(fromPng).isNotNull()
    assertThat(fromPng!!.width).isEqualTo(2)
    assertThat(fromPng.height).isEqualTo(2)
    assertThat(fromPng.getPixel(0, 0)).isEqualTo(0xFFFF0000.toInt())
    assertThat(fromPng.getPixel(1, 0)).isEqualTo(0x8000FF00.toInt())
    assertThat(fromPng.getPixel(0, 1)).isEqualTo(0xFF0000FF.toInt())
    // Transparent pixel has alpha == 0
    assertThat((fromPng.getPixel(1, 1) ushr 24) and 0xFF).isEqualTo(0)
    assertThat(fromPng8888).isEqualTo(fromPng)
  }

  @Test
  fun decode_inlinePngAlpha8_extractsAlphaMaskFromRgbaAndGrayscale() {
    val rgbaPng = encodeArgbPng(2, 1, intArrayOf(0x20112233, 0xE0445566.toInt()))
    val fromRgba =
      DefaultBitmapLoader.decode(
        BitmapData.ENCODING_INLINE,
        BitmapData.TYPE_PNG_ALPHA_8,
        2,
        1,
        rgbaPng,
      )

    assertThat(fromRgba).isNotNull()
    assertThat(fromRgba!!.getPixel(0, 0)).isEqualTo(0x20FFFFFF)
    assertThat(fromRgba.getPixel(1, 0)).isEqualTo(0xE0FFFFFF.toInt())

    val grayImage = BufferedImage(2, 1, BufferedImage.TYPE_BYTE_GRAY)
    grayImage.raster.setSample(0, 0, 0, 0x00)
    grayImage.raster.setSample(1, 0, 0, 0xB4)
    val grayOut = ByteArrayOutputStream()
    ImageIO.write(grayImage, "png", grayOut)
    val fromGray =
      DefaultBitmapLoader.decode(
        BitmapData.ENCODING_INLINE,
        BitmapData.TYPE_PNG_ALPHA_8,
        2,
        1,
        grayOut.toByteArray(),
      )

    assertThat(fromGray).isNotNull()
    assertThat(fromGray!!.getPixel(0, 0)).isEqualTo(0x00FFFFFF)
    assertThat(fromGray.getPixel(1, 0)).isEqualTo(0xB4FFFFFF.toInt())
  }

  @Test
  fun decode_inlinePngAlpha8IndexedPalette_resolvesPaletteColorsInsteadOfIndices() {
    val levels = byteArrayOf(0x00, 0xFF.toByte(), 0x80.toByte(), 0x40)
    val colorModel = IndexColorModel(8, 4, levels, levels, levels)
    val indexed = BufferedImage(4, 1, BufferedImage.TYPE_BYTE_INDEXED, colorModel)
    for (x in 0 until 4) {
      indexed.raster.setSample(x, 0, 0, x)
    }
    val out = ByteArrayOutputStream()
    ImageIO.write(indexed, "png", out)

    val decoded =
      DefaultBitmapLoader.decode(
        BitmapData.ENCODING_INLINE,
        BitmapData.TYPE_PNG_ALPHA_8,
        4,
        1,
        out.toByteArray(),
      )

    assertThat(decoded).isNotNull()
    assertThat(decoded!!.copyArgbPixels())
      .isEqualTo(
        intArrayOf(
          0x00FFFFFF,
          0xFFFFFFFF.toInt(),
          0x80FFFFFF.toInt(),
          0x40FFFFFF,
        ),
      )
  }

  @Test
  fun decode_inlinePngAlpha8SixteenBitGray_extractsHighByteWithoutGammaShift() {
    val gray16 = BufferedImage(4, 1, BufferedImage.TYPE_USHORT_GRAY)
    gray16.raster.setSample(0, 0, 0, 0x0000)
    gray16.raster.setSample(1, 0, 0, 0x8000)
    gray16.raster.setSample(2, 0, 0, 0xFF00)
    gray16.raster.setSample(3, 0, 0, 0xFFFF)
    val out = ByteArrayOutputStream()
    ImageIO.write(gray16, "png", out)

    val decoded =
      DefaultBitmapLoader.decode(
        BitmapData.ENCODING_INLINE,
        BitmapData.TYPE_PNG_ALPHA_8,
        4,
        1,
        out.toByteArray(),
      )

    assertThat(decoded).isNotNull()
    assertThat(decoded!!.copyArgbPixels())
      .isEqualTo(
        intArrayOf(
          0x00FFFFFF,
          0x80FFFFFF.toInt(),
          0xFFFFFFFF.toInt(),
          0xFFFFFFFF.toInt(),
        ),
      )
  }

  @Test
  fun decode_inlinePngAlpha8BinaryAndSubByteGray_scalesSamplesToFullAlphaRange() {
    val binary = BufferedImage(2, 1, BufferedImage.TYPE_BYTE_BINARY)
    binary.raster.setSample(0, 0, 0, 0)
    binary.raster.setSample(1, 0, 0, 1)
    val binaryOut = ByteArrayOutputStream()
    ImageIO.write(binary, "png", binaryOut)

    val fromBinary =
      DefaultBitmapLoader.decode(
        BitmapData.ENCODING_INLINE,
        BitmapData.TYPE_PNG_ALPHA_8,
        2,
        1,
        binaryOut.toByteArray(),
      )

    assertThat(fromBinary).isNotNull()
    assertThat(fromBinary!!.copyArgbPixels()).isEqualTo(intArrayOf(0x00FFFFFF, 0xFFFFFFFF.toInt()))

    // 2-bit grayscale PNG (colorType=0, bitDepth=2) with 4 pixels [0, 1, 2, 3] packed in 1 byte
    val twoBitGrayPng =
      encodeSubByteGrayscalePng(width = 4, height = 1, bitDepth = 2, byteArrayOf(0x1B))
    val fromTwoBit =
      DefaultBitmapLoader.decode(
        BitmapData.ENCODING_INLINE,
        BitmapData.TYPE_PNG_ALPHA_8,
        4,
        1,
        twoBitGrayPng,
      )

    assertThat(fromTwoBit).isNotNull()
    assertThat(fromTwoBit!!.copyArgbPixels())
      .isEqualTo(
        intArrayOf(
          0x00FFFFFF,
          0x55FFFFFF,
          0xAAFFFFFF.toInt(),
          0xFFFFFFFF.toInt(),
        ),
      )
  }

  @Test
  fun decode_inlineRaw8888_decodesBigEndianArgbAndRejectsWrongLength() {
    val raw =
      byteArrayOf(
        0xFF.toByte(),
        0x80.toByte(),
        0x40.toByte(),
        0xFE.toByte(),
        0x81.toByte(),
        0x00.toByte(),
        0x9A.toByte(),
        0xBC.toByte(),
      )

    val decoded =
      DefaultBitmapLoader.decode(
        BitmapData.ENCODING_INLINE,
        BitmapData.TYPE_RAW8888,
        2,
        1,
        raw,
      )

    assertThat(decoded).isNotNull()
    assertThat(decoded!!.getPixel(0, 0)).isEqualTo(0xFF8040FE.toInt())
    assertThat(decoded.getPixel(1, 0)).isEqualTo(0x81009ABC.toInt())

    // Negative control: wrong byte count returns null cleanly
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_RAW8888,
          2,
          1,
          raw.copyOf(7),
        ),
      )
      .isNull()
  }

  @Test
  fun decode_inlineRaw8_expandsGrayscaleBytesAndRejectsWrongLength() {
    val raw = byteArrayOf(0x00, 0x80.toByte(), 0xFF.toByte())

    val decoded =
      DefaultBitmapLoader.decode(
        BitmapData.ENCODING_INLINE,
        BitmapData.TYPE_RAW8,
        3,
        1,
        raw,
      )

    assertThat(decoded).isNotNull()
    assertThat(decoded!!.getPixel(0, 0)).isEqualTo(0xFF000000.toInt())
    assertThat(decoded.getPixel(1, 0)).isEqualTo(0xFF808080.toInt())
    assertThat(decoded.getPixel(2, 0)).isEqualTo(0xFFFFFFFF.toInt())

    // Negative control: mismatched length
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_RAW8,
          3,
          1,
          byteArrayOf(0x00, 0x80.toByte()),
        ),
      )
      .isNull()
  }

  @Test
  fun decode_nonInlineEncodings_returnsNullCleanly() {
    val validPng = encodeArgbPng(1, 1, intArrayOf(0xFF000000.toInt()))
    val nonInlineEncodings =
      listOf(
        BitmapData.ENCODING_URL,
        BitmapData.ENCODING_FILE,
        BitmapData.ENCODING_EMPTY,
        BitmapData.ENCODING_COMPONENT_OFFSCREEN_BUFFER,
        99.toShort(),
      )

    for (encoding in nonInlineEncodings) {
      assertThat(DefaultBitmapLoader.decode(encoding, BitmapData.TYPE_PNG, 1, 1, validPng)).isNull()
    }
  }

  @Test
  fun decode_corruptEmptyOversizedOrUnknownType_returnsNullCleanly() {
    val valid2x2Png = encodeArgbPng(2, 2, IntArray(4) { 0xFF112233.toInt() })

    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_PNG,
          1,
          1,
          ByteArray(0),
        ),
      )
      .isNull()
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_PNG,
          1,
          1,
          byteArrayOf(1, 2, 3, 4, 5),
        ),
      )
      .isNull()
    // Truncated PNG payload
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_PNG,
          2,
          2,
          valid2x2Png.copyOf(16),
        ),
      )
      .isNull()
    // PNG dimensions exceeding declared header dimensions
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_PNG,
          1,
          1,
          valid2x2Png,
        ),
      )
      .isNull()
    // Invalid / overflowing dimensions
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_PNG,
          0,
          2,
          valid2x2Png,
        ),
      )
      .isNull()
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_RAW8,
          Int.MAX_VALUE,
          2,
          byteArrayOf(1),
        ),
      )
      .isNull()
    // Unknown bitmap type
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          99.toShort(),
          2,
          2,
          valid2x2Png,
        ),
      )
      .isNull()
  }

  @Test
  fun decode_oversizedBmpAndPngHeaders_rejectsBeforeRasterAllocation() {
    // 64-byte crafted 10_000x10_000 24-bit BMP header would OOM if rasterized before bounds check
    val oversizedBmp = buildMinimalBmp(width = 10_000, height = 10_000)
    assertThat(oversizedBmp.size).isEqualTo(64)
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_PNG,
          4,
          4,
          oversizedBmp,
        ),
      )
      .isNull()
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_PNG_ALPHA_8,
          4,
          4,
          oversizedBmp,
        ),
      )
      .isNull()

    // Non-PNG format (valid 1x1 BMP) is also rejected cleanly for TYPE_PNG
    val validSmallBmp =
      ByteArrayOutputStream().also { out ->
        ImageIO.write(BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "bmp", out)
      }
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_PNG,
          4,
          4,
          validSmallBmp.toByteArray(),
        ),
      )
      .isNull()

    // Crafted 9_000x9_000 RGBA PNG header rejected via ImageReader header pre-check before read(0)
    val oversizedPngHeader = encodePngHeaderOnly(width = 9_000, height = 9_000)
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_PNG,
          4,
          4,
          oversizedPngHeader,
        ),
      )
      .isNull()
    assertThat(
        DefaultBitmapLoader.decode(
          BitmapData.ENCODING_INLINE,
          BitmapData.TYPE_PNG_8888,
          4,
          4,
          oversizedPngHeader,
        ),
      )
      .isNull()
  }

  private fun encodeArgbPng(width: Int, height: Int, argb: IntArray): ByteArray {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    image.setRGB(0, 0, width, height, argb, 0, width)
    val out = ByteArrayOutputStream()
    ImageIO.write(image, "png", out)
    return out.toByteArray()
  }

  private fun buildMinimalBmp(width: Int, height: Int): ByteArray {
    val bytes = ByteArray(64)
    bytes[0] = 'B'.code.toByte()
    bytes[1] = 'M'.code.toByte()
    writeLittleEndianInt(bytes, 2, bytes.size)
    writeLittleEndianInt(bytes, 10, 54)
    writeLittleEndianInt(bytes, 14, 40)
    writeLittleEndianInt(bytes, 18, width)
    writeLittleEndianInt(bytes, 22, height)
    bytes[26] = 1 // planes
    bytes[28] = 24 // bits per pixel
    return bytes
  }

  private fun writeLittleEndianInt(target: ByteArray, offset: Int, value: Int) {
    target[offset] = (value and 0xFF).toByte()
    target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    target[offset + 2] = ((value ushr 16) and 0xFF).toByte()
    target[offset + 3] = ((value ushr 24) and 0xFF).toByte()
  }

  private fun encodePngHeaderOnly(width: Int, height: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val data = DataOutputStream(out)
    data.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    val ihdr = ByteArrayOutputStream()
    DataOutputStream(ihdr).apply {
      writeInt(width)
      writeInt(height)
      writeByte(8) // bit depth
      writeByte(6) // RGBA
      writeByte(0)
      writeByte(0)
      writeByte(0)
    }
    writePngChunk(data, "IHDR", ihdr.toByteArray())
    writePngChunk(data, "IEND", ByteArray(0))
    data.flush()
    return out.toByteArray()
  }

  private fun encodeSubByteGrayscalePng(
    width: Int,
    height: Int,
    bitDepth: Int,
    packedScanline: ByteArray,
  ): ByteArray {
    val out = ByteArrayOutputStream()
    val data = DataOutputStream(out)
    // PNG signature
    data.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

    val ihdr = ByteArrayOutputStream()
    DataOutputStream(ihdr).apply {
      writeInt(width)
      writeInt(height)
      writeByte(bitDepth)
      writeByte(0) // grayscale
      writeByte(0)
      writeByte(0)
      writeByte(0)
    }
    writePngChunk(data, "IHDR", ihdr.toByteArray())

    val idat = ByteArrayOutputStream()
    DeflaterOutputStream(idat).use { deflater ->
      deflater.write(0) // filter type 0
      deflater.write(packedScanline)
    }
    writePngChunk(data, "IDAT", idat.toByteArray())
    writePngChunk(data, "IEND", ByteArray(0))
    data.flush()
    return out.toByteArray()
  }

  private fun writePngChunk(out: DataOutputStream, type: String, payload: ByteArray) {
    val typeBytes = type.toByteArray(Charsets.US_ASCII)
    val crc =
      CRC32().apply {
        update(typeBytes)
        update(payload)
      }
    out.writeInt(payload.size)
    out.write(typeBytes)
    out.write(payload)
    out.writeInt(crc.value.toInt())
  }
}
