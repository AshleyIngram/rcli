package codes.ingram.rcli.conformance.tier3

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import codes.ingram.rcli.conformance.screenshot.AnsiToPngRenderer
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import codes.ingram.rcli.kitty.KittyFrameEmitter
import codes.ingram.rcli.kitty.KittyFrameEmitterConfig
import codes.ingram.rcli.kitty.KittyTerminalProfile
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs

/** Quantitative visual parity metrics comparing a reference and candidate RGBA image. */
data class ImageParityResult(
  val ssim: Double,
  val meanAbsoluteDiff: Double,
  val mismatchedPixelRatio: Double,
  val width: Int,
  val height: Int,
)

/** End-to-end Tier 3 Kitty wire round-trip and visual parity result for a single fixture. */
class KittyTier3Result(
  val fixtureId: String,
  val wireByteCount: Int,
  val malformedSequences: List<String>,
  val activePlacementCount: Int,
  val parity: ImageParityResult,
  referencePng: ByteArray,
  compositedPng: ByteArray,
) {
  private val refPngBytes: ByteArray = referencePng.copyOf()
  private val compPngBytes: ByteArray = compositedPng.copyOf()

  /** Returns a defensive copy of the direct Skiko reference PNG bytes. */
  fun referencePng(): ByteArray = refPngBytes.copyOf()

  /** Returns a defensive copy of the Kitty-composited wire PNG bytes. */
  fun compositedPng(): ByteArray = compPngBytes.copyOf()

  /** `true` when zero malformed sequences occurred and SSIM meets [minSsim]. */
  fun passed(minSsim: Double = DEFAULT_MIN_SSIM): Boolean =
    malformedSequences.isEmpty() && parity.ssim >= minSsim

  companion object {
    const val DEFAULT_MIN_SSIM: Double = 0.99
  }
}

/**
 * Deterministic image parity metrics (windowed 8×8 luminance SSIM, mean absolute pixel diff,
 * mismatched-pixel ratio, and 3-panel side-by-side diff PNG export) plus Kitty Tier 3 round-trip
 * runner.
 */
object ImageParityMetrics {
  private const val BLOCK_SIZE = 8
  private const val SSIM_C1 = 6.5025 // (0.01 * 255)^2
  private const val SSIM_C2 = 58.5225 // (0.03 * 255)^2
  private const val DIFF_GAIN = 4

  /** Computes windowed luminance SSIM and RGB pixel diff metrics between two equal-sized images. */
  fun compare(
    reference: BufferedImage,
    candidate: BufferedImage,
    channelDiffThreshold: Int = 8,
  ): ImageParityResult {
    require(reference.width > 0 && reference.height > 0) { "Images must have positive dimensions" }
    require(reference.width == candidate.width && reference.height == candidate.height) {
      "Dimension mismatch: ref=${reference.width}x${reference.height}, " +
        "cand=${candidate.width}x${candidate.height}"
    }
    require(channelDiffThreshold >= 0) { "channelDiffThreshold must be >= 0" }
    val w = reference.width
    val h = reference.height
    val refPixels = reference.getRGB(0, 0, w, h, null, 0, w)
    val candPixels = candidate.getRGB(0, 0, w, h, null, 0, w)
    val totalPixels = w * h

    val refLum = DoubleArray(totalPixels)
    val candLum = DoubleArray(totalPixels)
    var absSum = 0L
    var mismatched = 0
    for (i in 0 until totalPixels) {
      val r1 = (refPixels[i] ushr 16) and 0xFF
      val g1 = (refPixels[i] ushr 8) and 0xFF
      val b1 = refPixels[i] and 0xFF
      val r2 = (candPixels[i] ushr 16) and 0xFF
      val g2 = (candPixels[i] ushr 8) and 0xFF
      val b2 = candPixels[i] and 0xFF
      refLum[i] = 0.299 * r1 + 0.587 * g1 + 0.114 * b1
      candLum[i] = 0.299 * r2 + 0.587 * g2 + 0.114 * b2
      val dr = abs(r1 - r2)
      val dg = abs(g1 - g2)
      val db = abs(b1 - b2)
      absSum += dr + dg + db
      if (dr > channelDiffThreshold || dg > channelDiffThreshold || db > channelDiffThreshold) {
        mismatched++
      }
    }

    val ssim = computeWindowedSsim(refLum, candLum, w, h)
    val mad = absSum.toDouble() / (totalPixels * 3.0 * 255.0)
    return ImageParityResult(ssim, mad, mismatched.toDouble() / totalPixels, w, h)
  }

  /** Decodes two PNG byte arrays and delegates to [compare]. */
  fun comparePng(
    referencePng: ByteArray,
    candidatePng: ByteArray,
    channelDiffThreshold: Int = 8,
  ): ImageParityResult {
    val ref = checkNotNull(ImageIO.read(ByteArrayInputStream(referencePng))) { "Invalid ref PNG" }
    val cand = checkNotNull(ImageIO.read(ByteArrayInputStream(candidatePng))) { "Invalid cand PNG" }
    return compare(ref, cand, channelDiffThreshold)
  }

  /**
   * Renders a 3-panel side-by-side PNG (`[Reference | Candidate | 4x Amplified Diff]`) for visual
   * inspection of image parity failures.
   */
  fun renderSideBySideDiffPng(reference: BufferedImage, candidate: BufferedImage): ByteArray {
    require(reference.width == candidate.width && reference.height == candidate.height) {
      "Dimension mismatch for side-by-side diff"
    }
    val w = reference.width
    val h = reference.height
    val out = BufferedImage(w * 3, h, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until h) {
      for (x in 0 until w) {
        val p1 = reference.getRGB(x, y)
        val p2 = candidate.getRGB(x, y)
        out.setRGB(x, y, p1)
        out.setRGB(w + x, y, p2)
        val dr =
          (abs(((p1 ushr 16) and 0xFF) - ((p2 ushr 16) and 0xFF)) * DIFF_GAIN).coerceAtMost(255)
        val dg =
          (abs(((p1 ushr 8) and 0xFF) - ((p2 ushr 8) and 0xFF)) * DIFF_GAIN).coerceAtMost(255)
        val db = (abs((p1 and 0xFF) - (p2 and 0xFF)) * DIFF_GAIN).coerceAtMost(255)
        out.setRGB(2 * w + x, y, (0xFF shl 24) or (dr shl 16) or (dg shl 8) or db)
      }
    }
    val baos = ByteArrayOutputStream()
    ImageIO.write(out, "png", baos)
    return baos.toByteArray()
  }

  /**
   * Renders [bytes] through [KittyTerminalProfile] + [KittyFrameEmitter], composites the raw wire
   * stream in [KittyVirtualTerminalCompositor], and computes SSIM parity against the direct
   * [AnsiToPngRenderer] reference render of the produced [TerminalFrame].
   */
  fun runKittyTier3(
    fixtureId: String,
    bytes: ByteArray,
    metrics: TerminalMetrics,
    theme: TerminalTheme = TerminalTheme.DARK,
    profile: KittyTerminalProfile = KittyTerminalProfile(),
    initialEpochMillis: Long = FakeRemoteClock.DEFAULT_EPOCH_MILLIS,
  ): KittyTier3Result {
    require(fixtureId.isNotBlank()) { "fixtureId must not be blank" }
    require(bytes.isNotEmpty()) { "Document bytes must not be empty" }
    val frame = renderKittyFrame(bytes, metrics, theme, profile, initialEpochMillis)
    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(
          ansiLevel = profile.ansiLevel,
          extendedUnderlines = profile.extendedUnderlines,
          synchronizedOutput = profile.synchronizedOutput,
          variableTextSizing = profile.variableTextSizing,
          allowFractionalTextSizing = profile.allowFractionalTextSizing,
        ),
      )
    val wireBytes = emitter.emitFull(frame).toByteArray(Charsets.UTF_8)
    val compositor = KittyVirtualTerminalCompositor(metrics.columns, metrics.rows)
    compositor.feed(wireBytes)
    val refPng = AnsiToPngRenderer.renderToPng(frame, theme)
    val compPng = compositor.renderToPng(theme)
    return KittyTier3Result(
      fixtureId = fixtureId,
      wireByteCount = wireBytes.size,
      malformedSequences = compositor.malformedSequences,
      activePlacementCount = compositor.activePlacementCount,
      parity = comparePng(refPng, compPng),
      referencePng = refPng,
      compositedPng = compPng,
    )
  }

  private fun computeWindowedSsim(
    ref: DoubleArray,
    cand: DoubleArray,
    width: Int,
    height: Int,
  ): Double {
    val blockW = minOf(BLOCK_SIZE, width)
    val blockH = minOf(BLOCK_SIZE, height)
    var totalSsim = 0.0
    var blocks = 0
    var y = 0
    while (y + blockH <= height) {
      var x = 0
      while (x + blockW <= width) {
        totalSsim += blockSsim(ref, cand, width, x, y, blockW, blockH)
        blocks++
        x += blockW
      }
      y += blockH
    }
    return if (blocks == 0) 1.0 else (totalSsim / blocks).coerceIn(-1.0, 1.0)
  }

  private fun blockSsim(
    ref: DoubleArray,
    cand: DoubleArray,
    stride: Int,
    x0: Int,
    y0: Int,
    bw: Int,
    bh: Int,
  ): Double {
    val n = (bw * bh).toDouble()
    var sum1 = 0.0
    var sum2 = 0.0
    for (dy in 0 until bh) {
      val rowOff = (y0 + dy) * stride + x0
      for (dx in 0 until bw) {
        sum1 += ref[rowOff + dx]
        sum2 += cand[rowOff + dx]
      }
    }
    val mu1 = sum1 / n
    val mu2 = sum2 / n
    var var1 = 0.0
    var var2 = 0.0
    var cov = 0.0
    for (dy in 0 until bh) {
      val rowOff = (y0 + dy) * stride + x0
      for (dx in 0 until bw) {
        val d1 = ref[rowOff + dx] - mu1
        val d2 = cand[rowOff + dx] - mu2
        var1 += d1 * d1
        var2 += d2 * d2
        cov += d1 * d2
      }
    }
    val denom = (mu1 * mu1 + mu2 * mu2 + SSIM_C1) * (var1 / n + var2 / n + SSIM_C2)
    return ((2.0 * mu1 * mu2 + SSIM_C1) * (2.0 * (cov / n) + SSIM_C2)) / denom
  }
}

private fun renderKittyFrame(
  bytes: ByteArray,
  metrics: TerminalMetrics,
  theme: TerminalTheme,
  profile: KittyTerminalProfile,
  initialEpochMillis: Long,
): TerminalFrame {
  val closeables = ArrayList<AutoCloseable>()
  val wrapper =
    object : TerminalProfile by profile {
      override fun createPaintContext(
        context: RemoteContext,
        metrics: TerminalMetrics,
        surface: TerminalSurfaceWriter,
      ): PaintContext =
        profile.createPaintContext(context, metrics, surface).also { pc ->
          if (pc is AutoCloseable) closeables.add(pc)
        }
    }
  return try {
    TerminalDocumentPlayer(
        profile = wrapper,
        clock = FakeRemoteClock(initialEpochMillis),
        systemColorPalette = codes.ingram.rcli.core.context.SystemColorPalette.NONE,
      )
      .apply {
        setViewport(metrics)
        setTheme(theme)
        load(bytes)
      }
      .renderFrame()
      .frame
  } finally {
    closeables.asReversed().forEach { runCatching { it.close() } }
  }
}
