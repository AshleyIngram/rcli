package codes.ingram.rcli.core.context

import androidx.compose.remote.core.operations.BitmapData
import java.awt.color.ColorSpace
import java.awt.image.BufferedImage
import java.awt.image.IndexColorModel
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.stream.ImageInputStream

/**
 * Immutable ARGB (`0xAARRGGBB`) pixel buffer representing a decoded RemoteCompose bitmap.
 *
 * Pixel data is defensively copied on construction and on every call to [copyArgbPixels] so callers
 * cannot mutate internal state.
 */
public class DecodedBitmap(
  public val width: Int,
  public val height: Int,
  argbPixels: IntArray,
) {
  private val pixels: IntArray

  init {
    require(width > 0) { "width must be > 0, was $width" }
    require(height > 0) { "height must be > 0, was $height" }
    val pixelCount = width.toLong() * height.toLong()
    require(pixelCount <= Int.MAX_VALUE.toLong()) {
      "bitmap dimensions overflow Int: ${width}x$height"
    }
    require(argbPixels.size == pixelCount.toInt()) {
      "argbPixels size (${argbPixels.size}) must equal width * height (${pixelCount.toInt()})"
    }
    pixels = argbPixels.copyOf()
  }

  /** Returns a defensive copy of the packed row-major `0xAARRGGBB` pixel buffer. */
  public fun copyArgbPixels(): IntArray = pixels.copyOf()

  /**
   * Returns the packed `0xAARRGGBB` pixel at ([x], [y]).
   *
   * @throws IndexOutOfBoundsException if [x] is outside `0 until width` or [y] is outside `0 until
   *   height`.
   */
  public fun getPixel(x: Int, y: Int): Int {
    if (x !in 0 until width || y !in 0 until height) {
      throw IndexOutOfBoundsException("Pixel ($x, $y) out of bounds for ${width}x$height bitmap")
    }
    return pixels[y * width + x]
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is DecodedBitmap) return false
    return width == other.width && height == other.height && pixels.contentEquals(other.pixels)
  }

  override fun hashCode(): Int {
    var result = width
    result = 31 * result + height
    result = 31 * result + pixels.contentHashCode()
    return result
  }

  override fun toString(): String = "DecodedBitmap(width=$width, height=$height)"
}

/** Decodes raw or encoded RemoteCompose [BitmapData] payloads into a [DecodedBitmap]. */
public fun interface BitmapLoader {
  /**
   * Decodes [data] according to [encoding], [type], and declared ([width], [height]). Returns
   * `null` if the encoding or format is unsupported or the payload is invalid.
   */
  public fun decode(
    encoding: Short,
    type: Short,
    width: Int,
    height: Int,
    data: ByteArray,
  ): DecodedBitmap?
}

/**
 * Pure-JVM [BitmapLoader] supporting inline RemoteCompose bitmap payloads without native graphics
 * dependencies.
 *
 * Supported formats under [BitmapData.ENCODING_INLINE]:
 * - [BitmapData.TYPE_PNG] and [BitmapData.TYPE_PNG_8888]: decoded via `javax.imageio.ImageIO`.
 * - [BitmapData.TYPE_PNG_ALPHA_8]: decoded via `ImageIO` into an alpha mask `(alpha shl 24) or
 *   0x00FFFFFF`, using the alpha channel when present or the 8-bit grayscale channel otherwise.
 * - [BitmapData.TYPE_RAW8888]: big-endian ARGB byte layout (`[A, R, G, B]` per pixel, matching
 *   upstream `RemoteBitmapDecoder`), requiring `data.size == width * height * 4`.
 * - [BitmapData.TYPE_RAW8]: 8-bit grayscale bytes expanded to opaque `0xFF_VV_VV_VV` ARGB pixels
 *   (matching upstream `RemoteBitmapDecoder`), requiring `data.size == width * height`.
 *
 * Non-inline encodings ([BitmapData.ENCODING_URL], [BitmapData.ENCODING_FILE],
 * [BitmapData.ENCODING_EMPTY], [BitmapData.ENCODING_COMPONENT_OFFSCREEN_BUFFER]), invalid
 * dimensions, mismatched byte counts, and malformed/corrupt streams cleanly return `null`.
 */
public object DefaultBitmapLoader : BitmapLoader {
  private const val OPAQUE_ALPHA_MASK: Int = 0xFF000000.toInt()
  private const val WHITE_RGB_MASK: Int = 0x00FFFFFF

  override fun decode(
    encoding: Short,
    type: Short,
    width: Int,
    height: Int,
    data: ByteArray,
  ): DecodedBitmap? {
    if (encoding != BitmapData.ENCODING_INLINE) return null
    if (width <= 0 || height <= 0 || data.isEmpty()) return null
    val pixelCountLong = width.toLong() * height.toLong()
    if (pixelCountLong > Int.MAX_VALUE.toLong()) return null

    return when (type) {
      BitmapData.TYPE_PNG,
      BitmapData.TYPE_PNG_8888 -> decodePng(data, maxWidth = width, maxHeight = height, false)
      BitmapData.TYPE_PNG_ALPHA_8 -> decodePng(data, maxWidth = width, maxHeight = height, true)
      BitmapData.TYPE_RAW8888 -> decodeRaw8888(width, height, pixelCountLong, data)
      BitmapData.TYPE_RAW8 -> decodeRaw8(width, height, pixelCountLong, data)
      else -> null
    }
  }

  private fun decodeRaw8888(
    width: Int,
    height: Int,
    pixelCountLong: Long,
    data: ByteArray,
  ): DecodedBitmap? {
    val expectedBytes = pixelCountLong * 4L
    if (data.size.toLong() != expectedBytes) return null
    val pixels =
      IntArray(pixelCountLong.toInt()) { i ->
        val p = i * 4
        val a = data[p].toInt() and 0xFF
        val r = data[p + 1].toInt() and 0xFF
        val g = data[p + 2].toInt() and 0xFF
        val b = data[p + 3].toInt() and 0xFF
        (a shl 24) or (r shl 16) or (g shl 8) or b
      }
    return DecodedBitmap(width, height, pixels)
  }

  private fun decodeRaw8(
    width: Int,
    height: Int,
    pixelCountLong: Long,
    data: ByteArray,
  ): DecodedBitmap? {
    if (data.size.toLong() != pixelCountLong) return null
    val pixels =
      IntArray(pixelCountLong.toInt()) { i ->
        val v = data[i].toInt() and 0xFF
        OPAQUE_ALPHA_MASK or (v shl 16) or (v shl 8) or v
      }
    return DecodedBitmap(width, height, pixels)
  }

  private fun decodePng(
    data: ByteArray,
    maxWidth: Int,
    maxHeight: Int,
    alphaMask: Boolean,
  ): DecodedBitmap? {
    val image = readBufferedImage(data, maxWidth, maxHeight) ?: return null
    val w = image.width
    val h = image.height
    if (w !in 1..maxWidth || h !in 1..maxHeight) return null
    if (w.toLong() * h.toLong() > Int.MAX_VALUE.toLong()) return null

    val pixels =
      if (alphaMask) {
        extractAlphaMaskPixels(image)
      } else {
        IntArray(w * h).also { image.getRGB(0, 0, w, h, it, 0, w) }
      }
    return DecodedBitmap(w, h, pixels)
  }

  private fun extractAlphaMaskPixels(image: BufferedImage): IntArray {
    val w = image.width
    val h = image.height
    val pixels = IntArray(w * h)
    val grayBitDepth = linearGrayBitDepthOrNull(image)
    if (grayBitDepth != null) {
      extractLinearGrayAlphaMask(image, pixels, grayBitDepth)
      return pixels
    }

    image.getRGB(0, 0, w, h, pixels, 0, w)
    val hasAlpha = image.colorModel.hasAlpha()
    for (i in pixels.indices) {
      val argb = pixels[i]
      val alpha = if (hasAlpha) (argb ushr 24) and 0xFF else argb and 0xFF
      pixels[i] = (alpha shl 24) or WHITE_RGB_MASK
    }
    return pixels
  }

  private fun linearGrayBitDepthOrNull(image: BufferedImage): Int? =
    when (image.type) {
      BufferedImage.TYPE_BYTE_GRAY -> 8
      BufferedImage.TYPE_USHORT_GRAY -> 16
      else -> {
        val colorModel = image.colorModel
        val isDirectOpaqueGray =
          colorModel !is IndexColorModel &&
            !colorModel.hasAlpha() &&
            colorModel.colorSpace.type == ColorSpace.TYPE_GRAY
        if (isDirectOpaqueGray && image.raster.numBands == 1) {
          colorModel.getComponentSize(0).takeIf { it in 1..16 }
        } else {
          null
        }
      }
    }

  private fun extractLinearGrayAlphaMask(image: BufferedImage, pixels: IntArray, bitDepth: Int) {
    val w = image.width
    val h = image.height
    val raster = image.raster
    val maxSubByteSample = if (bitDepth < 8) (1 shl bitDepth) - 1 else 0
    val shiftBits = if (bitDepth > 8) bitDepth - 8 else 0
    for (y in 0 until h) {
      val rowOffset = y * w
      for (x in 0 until w) {
        val sample = raster.getSample(x, y, 0)
        val alpha =
          when {
            bitDepth == 8 -> sample and 0xFF
            bitDepth > 8 -> (sample ushr shiftBits) and 0xFF
            else -> ((sample * 255) / maxSubByteSample) and 0xFF
          }
        pixels[rowOffset + x] = (alpha shl 24) or WHITE_RGB_MASK
      }
    }
  }

  private fun readBufferedImage(
    data: ByteArray,
    maxWidth: Int,
    maxHeight: Int,
  ): BufferedImage? =
    try {
      readValidatedPngImage(data, maxWidth, maxHeight)
    } catch (_: IOException) {
      null
    } catch (_: IllegalArgumentException) {
      null
    } catch (_: IllegalStateException) {
      null
    } catch (_: IndexOutOfBoundsException) {
      null
    } catch (_: NegativeArraySizeException) {
      null
    }

  private fun readValidatedPngImage(
    data: ByteArray,
    maxWidth: Int,
    maxHeight: Int,
  ): BufferedImage? {
    val imageInputStream = ImageIO.createImageInputStream(ByteArrayInputStream(data)) ?: return null
    return imageInputStream.use { stream ->
      val reader = findPngReader(stream) ?: return@use null
      try {
        reader.setInput(stream, /* seekForwardOnly= */ true, /* ignoreMetadata= */ true)
        val w = reader.getWidth(0)
        val h = reader.getHeight(0)
        val validBounds =
          w in 1..maxWidth && h in 1..maxHeight && w.toLong() * h.toLong() <= Int.MAX_VALUE.toLong()
        if (!validBounds) return@use null
        reader.read(0)
      } finally {
        reader.dispose()
      }
    }
  }

  private fun findPngReader(stream: ImageInputStream): ImageReader? {
    val readers = ImageIO.getImageReaders(stream)
    while (readers.hasNext()) {
      val candidate = readers.next()
      if (candidate.formatName.equals("png", ignoreCase = true)) {
        return candidate
      }
      candidate.dispose()
    }
    return null
  }
}
