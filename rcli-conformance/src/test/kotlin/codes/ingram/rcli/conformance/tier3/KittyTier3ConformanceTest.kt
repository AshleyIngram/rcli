package codes.ingram.rcli.conformance.tier3

import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureCatalog
import codes.ingram.rcli.conformance.tier1.StateTraceRunner
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TextScale
import codes.ingram.rcli.kitty.protocol.KittyGraphicsEncoder
import codes.ingram.rcli.kitty.protocol.KittyTextSizingEncoder
import codes.ingram.rcli.kitty.protocol.TextSizeSpec
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class KittyTier3ConformanceTest {
  @Test
  fun feed_chunkedZlibApcG_decodesAndCompositesExpectedRgbaPixels() {
    // 64x64 solid cyan RGBA image (16384 bytes -> multi-chunk when compressed or uncompressed).
    val w = 64
    val h = 64
    val rgba = solidRgba(w, h, r = 0, g = 220, b = 255, a = 255)
    val encoder = KittyGraphicsEncoder(compress = true)
    val transmit = encoder.encodeTransmit(rgba, w, h, imageId = 7)
    val place = encoder.encodePlace(imageId = 7, placementId = 1, bounds = CellRect(1, 1, 5, 3))

    val compositor = KittyVirtualTerminalCompositor(columns = 8, rows = 4)
    compositor.feed(transmit + place)

    assertThat(compositor.malformedSequences).isEmpty()
    assertThat(compositor.storedImageCount).isEqualTo(1)
    assertThat(compositor.activePlacementCount).isEqualTo(1)

    val img = compositor.renderToBufferedImage(cellWidthPx = 10, cellHeightPx = 20)
    // Inside placement [col 1..5, row 1..3] -> pixels [10..50, 20..60] must be cyan.
    val inside = Color(img.getRGB(25, 35), true)
    assertThat(inside.red).isLessThan(10)
    assertThat(inside.green).isGreaterThan(200)
    assertThat(inside.blue).isGreaterThan(240)
    // Outside placement at (2, 2) must remain default dark background.
    val outside = Color(img.getRGB(2, 2), true)
    assertThat(outside.blue).isLessThan(50)
  }

  @Test
  fun renderToBufferedImage_negativeVsNonNegativeZIndex_compositesBehindAndAboveText() {
    val rgbaRed = solidRgba(20, 20, r = 240, g = 20, b = 20, a = 255)
    val rgbaGreen = solidRgba(20, 20, r = 20, g = 230, b = 20, a = 255)
    val encoder = KittyGraphicsEncoder(compress = false)

    // White '#' text at (0,0) with z=-1 red layer behind it, and white '#' at (4,0) with z=+1
    // opaque green layer above it (which must occlude the white text completely).
    val wire = buildString {
      append("\u001B[1;1H\u001B[38;2;255;255;255m#\u001B[1;5H#")
      append(encoder.encodeTransmit(rgbaRed, 20, 20, imageId = 1))
      append(
        encoder.encodePlace(
          imageId = 1,
          placementId = 1,
          bounds = CellRect(0, 0, 2, 1),
          zIndex = -1,
        ),
      )
      append(encoder.encodeTransmit(rgbaGreen, 20, 20, imageId = 2))
      append(
        encoder.encodePlace(
          imageId = 2,
          placementId = 2,
          bounds = CellRect(4, 0, 6, 1),
          zIndex = 1,
        ),
      )
    }

    val compositor = KittyVirtualTerminalCompositor(columns = 8, rows = 2)
    compositor.feed(wire)
    assertThat(compositor.malformedSequences).isEmpty()

    val img = compositor.renderToBufferedImage(cellWidthPx = 10, cellHeightPx = 20)
    // Cell (0,0) has white '#' drawn ABOVE red z=-1 layer -> must contain bright white pixels.
    val hasWhiteInBehindCell =
      regionHasPixel(img, 0, 0, 10, 20) { r, g, b -> r > 200 && g > 200 && b > 200 }
    assertThat(hasWhiteInBehindCell).isTrue()

    // Cell (4,0) has opaque green z=+1 layer ABOVE white '#' -> zero white pixels, all green.
    val hasWhiteInAboveCell =
      regionHasPixel(img, 40, 0, 10, 20) { r, g, b -> r > 200 && g > 200 && b > 200 }
    assertThat(hasWhiteInAboveCell).isFalse()
    val covered = Color(img.getRGB(45, 10), true)
    assertThat(covered.green).isGreaterThan(210)
    assertThat(covered.red).isLessThan(40)
  }

  @Test
  fun feed_apcGDeleteCommands_removesPlacementsAndFreesStoredImages() {
    val rgba = solidRgba(8, 8, r = 255, g = 180, b = 0, a = 255)
    val encoder = KittyGraphicsEncoder(compress = false)
    val compositor = KittyVirtualTerminalCompositor(columns = 6, rows = 2)

    compositor.feed(
      encoder.encodeTransmit(rgba, 8, 8, imageId = 1) +
        encoder.encodePlace(1, 10, CellRect(0, 0, 2, 1)) +
        encoder.encodeTransmit(rgba, 8, 8, imageId = 2) +
        encoder.encodePlace(2, 20, CellRect(2, 0, 4, 1)),
    )
    assertThat(compositor.storedImageCount).isEqualTo(2)
    assertThat(compositor.activePlacementCount).isEqualTo(2)

    // Delete placement (1, 10) without freeing stored image data (d=i).
    compositor.feed(encoder.encodeDeletePlacement(1, 10, freeData = false))
    assertThat(compositor.activePlacementCount).isEqualTo(1)
    assertThat(compositor.storedImageCount).isEqualTo(2)

    // Delete image 2 with freeData=true (d=I) -> removes placement and frees image 2.
    compositor.feed(encoder.encodeDeleteImage(2, freeData = true))
    assertThat(compositor.activePlacementCount).isEqualTo(0)
    assertThat(compositor.storedImageCount).isEqualTo(1)

    // Delete all with freeData=true (d=A) -> frees remaining image 1.
    compositor.feed(encoder.encodeDeleteAll(freeData = true))
    assertThat(compositor.malformedSequences).isEmpty()
    assertThat(compositor.storedImageCount).isEqualTo(0)
    assertThat(compositor.activePlacementCount).isEqualTo(0)
  }

  @Test
  fun feed_osc66TextSizingSpans_recordsScaleAndRendersLargerGlyphsThanNormalText() {
    val scaledWire =
      "\u001B[1;1H\u001B[38;2;255;255;255m" +
        KittyTextSizingEncoder.encode("A", TextSizeSpec(scale = 2))
    val normalWire = "\u001B[1;1H\u001B[38;2;255;255;255mA"

    val scaledComp =
      KittyVirtualTerminalCompositor(columns = 6, rows = 3).apply { feed(scaledWire) }
    val normalComp =
      KittyVirtualTerminalCompositor(columns = 6, rows = 3).apply { feed(normalWire) }

    assertThat(scaledComp.malformedSequences).isEmpty()
    assertThat(scaledComp.toTerminalFrame().grid[0, 0].textScale).isEqualTo(TextScale(2f))
    assertThat(normalComp.toTerminalFrame().grid[0, 0].textScale).isEqualTo(TextScale.NORMAL)

    val scaledBright = countBrightPixels(scaledComp.renderToBufferedImage())
    val normalBright = countBrightPixels(normalComp.renderToBufferedImage())
    assertThat(scaledBright).isGreaterThan(normalBright * 2)
  }

  @Test
  fun feed_malformedApcGAndOsc66_recordsErrorsWithoutCrashing() {
    val compositor = KittyVirtualTerminalCompositor(columns = 8, rows = 2)
    // Bad base64, bad zlib, FDICT zlib (0x78 0xBB -> "eLs="), Int-overflow s*v*4, unknown image,
    // malformed OSC 66 missing ';', and unterminated APC chunk.
    compositor.feed(
      "\u001B_Ga=t,f=32,s=1,v=1,i=1;!!!not-base64!!!\u001B\\" +
        "\u001B_Ga=t,f=32,s=1,v=1,i=2,o=z;AAAA\u001B\\" +
        "\u001B_Ga=t,f=32,s=1,v=1,i=3,o=z;eLsAAAA=\u001B\\" +
        "\u001B_Ga=t,f=32,s=65536,v=65536,i=4;\u001B\\" +
        "\u001B_Ga=p,i=999,p=1,c=1,r=1\u001B\\" +
        "\u001B]66;s=2\u001B\\" +
        "\u001B_Ga=t,m=1;AAAA",
    )

    assertThat(compositor.malformedSequences).hasSize(7)
    assertThat(compositor.storedImageCount).isEqualTo(0)
    assertThat(compositor.activePlacementCount).isEqualTo(0)
  }

  @Test
  fun compare_identicalVsInvertedImages_returnsOneForIdenticalAndFailsThresholdForInverted() {
    val ref = BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB)
    val inverted = BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until 32) {
      for (x in 0 until 32) {
        val v = ((x * 7 + y * 5) % 256)
        ref.setRGB(x, y, (0xFF shl 24) or (v shl 16) or (v shl 8) or v)
        val inv = 255 - v
        inverted.setRGB(x, y, (0xFF shl 24) or (inv shl 16) or (inv shl 8) or inv)
      }
    }

    val identical = ImageParityMetrics.compare(ref, ref)
    assertThat(identical.ssim).isWithin(1e-6).of(1.0)
    assertThat(identical.meanAbsoluteDiff).isEqualTo(0.0)
    assertThat(identical.mismatchedPixelRatio).isEqualTo(0.0)

    val corrupted = ImageParityMetrics.compare(ref, inverted)
    assertThat(corrupted.ssim).isLessThan(0.2)
    assertThat(corrupted.meanAbsoluteDiff).isGreaterThan(0.3)
    assertThat(corrupted.mismatchedPixelRatio).isGreaterThan(0.8)

    val diffPng = ImageParityMetrics.renderSideBySideDiffPng(ref, inverted)
    val diffImg = checkNotNull(ImageIO.read(ByteArrayInputStream(diffPng)))
    assertThat(diffImg.width).isEqualTo(96)
    assertThat(diffImg.height).isEqualTo(32)
  }

  @Test
  fun runKittyTier3_representativeCorpus_passesWithZeroMalformedAndHighSsim() {
    val curatedSpecs =
      listOf(
        "pie_chart" to TerminalMetrics(columns = 60, rows = 20),
        "c_modifier_border" to TerminalMetrics(columns = 24, rows = 16),
        "c_text" to TerminalMetrics(columns = 32, rows = 8),
        "c_modifier_background" to TerminalMetrics(columns = 40, rows = 16),
        "c_column" to TerminalMetrics(columns = 40, rows = 16),
        "c_row" to TerminalMetrics(columns = 40, rows = 16),
      )
    for ((id, metrics) in curatedSpecs) {
      val fixture = CuratedCorpusLoader.loadById(id)
      val result =
        ImageParityMetrics.runKittyTier3(id, fixture.bytes(), metrics, TerminalTheme.DARK)
      assertWithMessage(
          "Kitty Tier 3 failed for curated '$id': ssim=${result.parity.ssim}, " +
            "malformed=${result.malformedSequences}",
        )
        .that(result.passed())
        .isTrue()
      assertThat(result.wireByteCount).isGreaterThan(0)
      assertThat(result.compositedPng()).isNotEmpty()
    }

    val syntheticIds =
      listOf(
        "canvas_shapes_primitives",
        "canvas_path_triangle_closed",
        "layout_box_centered",
        "modifier_visibility_gone",
        "text_align_center",
      )
    for (id in syntheticIds) {
      val fixture = SyntheticFixtureCatalog.byId(id)
      val metrics = StateTraceRunner.metricsForViewport(fixture.width, fixture.height)
      val result = ImageParityMetrics.runKittyTier3(id, fixture.buildBytes(), metrics)
      assertWithMessage(
          "Kitty Tier 3 failed for synthetic '$id': ssim=${result.parity.ssim}, " +
            "malformed=${result.malformedSequences}",
        )
        .that(result.passed())
        .isTrue()
    }
  }

  @Test
  fun compareAndRunKittyTier3_invalidArguments_throwsIllegalArgument() {
    val imgA = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
    val imgB = BufferedImage(16, 8, BufferedImage.TYPE_INT_ARGB)
    assertFailsWith<IllegalArgumentException> { ImageParityMetrics.compare(imgA, imgB) }
    assertFailsWith<IllegalArgumentException> {
      ImageParityMetrics.renderSideBySideDiffPng(imgA, imgB)
    }
    assertFailsWith<IllegalArgumentException> {
      ImageParityMetrics.runKittyTier3(" ", byteArrayOf(1), TerminalMetrics(10, 10))
    }
    assertFailsWith<IllegalArgumentException> {
      ImageParityMetrics.runKittyTier3("empty", ByteArray(0), TerminalMetrics(10, 10))
    }
  }
}

private fun solidRgba(w: Int, h: Int, r: Int, g: Int, b: Int, a: Int): ByteArray {
  val out = ByteArray(w * h * 4)
  for (i in 0 until w * h) {
    out[i * 4] = r.toByte()
    out[i * 4 + 1] = g.toByte()
    out[i * 4 + 2] = b.toByte()
    out[i * 4 + 3] = a.toByte()
  }
  return out
}

private fun regionHasPixel(
  img: BufferedImage,
  x0: Int,
  y0: Int,
  w: Int,
  h: Int,
  predicate: (r: Int, g: Int, b: Int) -> Boolean,
): Boolean {
  for (y in y0 until y0 + h) {
    for (x in x0 until x0 + w) {
      val c = Color(img.getRGB(x, y), true)
      if (predicate(c.red, c.green, c.blue)) return true
    }
  }
  return false
}

private fun countBrightPixels(img: BufferedImage): Int {
  var count = 0
  for (y in 0 until img.height) {
    for (x in 0 until img.width) {
      val c = Color(img.getRGB(x, y), true)
      if (c.red > 150 && c.green > 150 && c.blue > 150) count++
    }
  }
  return count
}
