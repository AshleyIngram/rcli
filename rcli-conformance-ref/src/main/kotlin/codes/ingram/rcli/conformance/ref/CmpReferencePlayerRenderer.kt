package codes.ingram.rcli.conformance.ref

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import ee.schimke.composeai.rcplayer.compose.LocalRcAnimationClock
import ee.schimke.composeai.rcplayer.compose.LocalRcTimeSource
import ee.schimke.composeai.rcplayer.compose.RcAnimationClock
import ee.schimke.composeai.rcplayer.compose.RcBundledTypefaceLoader
import ee.schimke.composeai.rcplayer.compose.RcComposePlayer
import ee.schimke.composeai.rcplayer.compose.RcFontFace
import ee.schimke.composeai.rcplayer.compose.RcFontFaces
import ee.schimke.composeai.rcplayer.compose.RcPlayerTheme
import ee.schimke.composeai.rcplayer.compose.RcTypefaceLoader
import ee.schimke.composeai.rcplayer.protocol.RcDocumentCodec
import ee.schimke.composeai.rcplayer.runtime.RcTimeSnapshot
import ee.schimke.composeai.rcplayer.runtime.RcTimeSource
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.roundToInt
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

/**
 * Headless JVM reference renderer backed by `yschimke/rc-players` (`rc-player-compose`) over
 * Compose Desktop's [ImageComposeScene].
 *
 * Isolated in `:rcli-conformance-ref` so Compose Multiplatform's Skiko runtime (`0.150.2`) never
 * collides with `:rcli-kitty`'s Skiko runtime (`0.158.0`). Composites the rendered document over
 * the same opaque dark/light backdrop RGB as `AnsiToPngRenderer` after `scene.render()` and
 * defaults generic font families to the same bundled `DejaVuSansMono` font so SSIM comparisons
 * avoid cross-OS and monospace-vs-proportional font mismatch false negatives.
 */
object CmpReferencePlayerRenderer {
  const val DEFAULT_EPOCH_MILLIS: Long = 1_700_000_000_000L
  const val MAX_DIMENSION_PX: Int = 8_192
  const val MAX_ELAPSED_SECONDS: Float = 300f
  internal const val DARK_BG_ARGB: Long = 0xFF181A1FL
  internal const val LIGHT_BG_ARGB: Long = 0xFFFAFAFAL
  private const val FRAMES_PER_SECOND = 60
  private const val FRAME_NANOS = 16_666_667L
  private val TSV_UNSAFE_WHITESPACE: Regex = Regex("[\\r\\n\\t]+")

  /**
   * Default [RcTypefaceLoader] mapping generic font families (`default`, `sans-serif`, `serif`,
   * `monospace`) to the same bundled `DejaVuSansMono` regular/bold faces used by
   * `AnsiToPngRenderer`, while preserving embedded document fonts.
   */
  val bundledMonoTypefaces: RcTypefaceLoader by lazy { loadBundledMonoTypefaces() }

  /** Options controlling theme, clock, density, and typeface resolution for [renderToPng]. */
  data class RenderOptions(
    val density: Float = 1f,
    val darkTheme: Boolean = true,
    val initialEpochMillis: Long = DEFAULT_EPOCH_MILLIS,
    val elapsedSeconds: Float = 0f,
    val typefaces: RcTypefaceLoader = bundledMonoTypefaces,
  )

  /** Renders [bytes] at [widthPx] × [heightPx] to deterministic PNG bytes. */
  fun renderToPng(
    bytes: ByteArray,
    widthPx: Int,
    heightPx: Int,
    density: Float = 1f,
    darkTheme: Boolean = true,
    initialEpochMillis: Long = DEFAULT_EPOCH_MILLIS,
    elapsedSeconds: Float = 0f,
  ): ByteArray =
    renderToPng(
      bytes = bytes,
      widthPx = widthPx,
      heightPx = heightPx,
      options =
        RenderOptions(
          density = density,
          darkTheme = darkTheme,
          initialEpochMillis = initialEpochMillis,
          elapsedSeconds = elapsedSeconds,
        ),
    )

  /** Renders [bytes] at [widthPx] × [heightPx] using [options] to deterministic PNG bytes. */
  fun renderToPng(
    bytes: ByteArray,
    widthPx: Int,
    heightPx: Int,
    options: RenderOptions,
  ): ByteArray {
    require(bytes.isNotEmpty()) { "Document bytes must not be empty" }
    require(widthPx in 1..MAX_DIMENSION_PX) {
      "widthPx must be in 1..$MAX_DIMENSION_PX, was $widthPx"
    }
    require(heightPx in 1..MAX_DIMENSION_PX) {
      "heightPx must be in 1..$MAX_DIMENSION_PX, was $heightPx"
    }
    require(options.density.isFinite() && options.density > 0f) {
      "density must be finite and > 0, was ${options.density}"
    }
    require(
      options.elapsedSeconds.isFinite() && options.elapsedSeconds in 0f..MAX_ELAPSED_SECONDS,
    ) {
      "elapsedSeconds must be in 0..$MAX_ELAPSED_SECONDS, was ${options.elapsedSeconds}"
    }

    val document = RcDocumentCodec.decode(bytes)
    val playerTheme = if (options.darkTheme) RcPlayerTheme.Dark else RcPlayerTheme.Light
    val backdropArgb = (if (options.darkTheme) DARK_BG_ARGB else LIGHT_BG_ARGB).toInt()
    val elapsed = mutableFloatStateOf(0f)
    val clock = RcAnimationClock { elapsed.floatValue }
    val timeSource = utcTimeSource(options.initialEpochMillis)

    val fixedSizeModifier = Modifier.layout { measurable, _ ->
      val placeable = measurable.measure(Constraints.fixed(widthPx, heightPx))
      layout(widthPx, heightPx) { placeable.place(0, 0) }
    }

    val scene =
      ImageComposeScene(width = widthPx, height = heightPx, density = Density(options.density)) {
        CompositionLocalProvider(
          LocalRcAnimationClock provides clock,
          LocalRcTimeSource provides timeSource,
        ) {
          RcComposePlayer(
            document = document,
            modifier = fixedSizeModifier,
            theme = playerTheme,
            typefaces = options.typefaces,
          )
        }
      }
    return try {
      scene.render(0L).close()
      val frames = (options.elapsedSeconds * FRAMES_PER_SECOND).roundToInt().coerceAtLeast(1)
      for (frame in 1 until frames) {
        elapsed.floatValue = frame.toFloat() / FRAMES_PER_SECOND
        Snapshot.sendApplyNotifications()
        scene.render(frame * FRAME_NANOS).close()
      }
      elapsed.floatValue = options.elapsedSeconds
      Snapshot.sendApplyNotifications()
      scene.render(frames * FRAME_NANOS).use { image ->
        compositeOverOpaqueBackdrop(image, widthPx, heightPx, backdropArgb)
      }
    } finally {
      scene.close()
    }
  }

  internal fun utcTimeSource(initialEpochMillis: Long): RcTimeSource =
    object : RcTimeSource {
      override fun currentTimeMillis(): Long = initialEpochMillis

      override fun snapshot(epochMillis: Long): RcTimeSnapshot {
        val utc = Instant.ofEpochMilli(epochMillis).atOffset(ZoneOffset.UTC)
        return RcTimeSnapshot(
          epochMillis = epochMillis,
          year = utc.year,
          month = utc.monthValue,
          dayOfMonth = utc.dayOfMonth,
          dayOfYear = utc.dayOfYear,
          hour = utc.hour,
          minute = utc.minute,
          second = utc.second,
          isoDayOfWeek = utc.dayOfWeek.value,
          offsetSeconds = 0,
        )
      }
    }

  private fun compositeOverOpaqueBackdrop(
    foreground: Image,
    widthPx: Int,
    heightPx: Int,
    backdropArgb: Int,
  ): ByteArray =
    Surface.makeRasterN32Premul(widthPx, heightPx).use { surface ->
      surface.canvas.clear(backdropArgb)
      surface.canvas.drawImage(foreground, 0f, 0f)
      surface.makeImageSnapshot().use { composited ->
        val data =
          requireNotNull(composited.encodeToData(EncodedImageFormat.PNG)) { "PNG encoding failed" }
        data.use { it.bytes }
      }
    }

  /**
   * Executes a TSV batch manifest (rendered at `density = 1f`) where each non-blank line has 8
   * tab-separated fields: `id`, `inRcPath`, `outPngPath`, `widthPx`, `heightPx`, `theme`
   * (`dark`|`light`), `epochMillis`, and `elapsedSeconds`. Writes per-job status lines (`id\tOK` or
   * `id\tERR\tmessage`) to [resultsFile].
   */
  fun runBatch(jobsFile: Path, resultsFile: Path) {
    require(Files.isRegularFile(jobsFile)) { "Batch jobs file not found: $jobsFile" }
    val lines = Files.readAllLines(jobsFile, Charsets.UTF_8).filter { it.isNotBlank() }
    val outcomes = lines.map { line ->
      val cols = line.split('\t')
      require(cols.size == 8) { "Expected 8 TSV columns in batch manifest, got ${cols.size}" }
      val id = cols[0]
      val outcome = runNonFatal {
        val bytes = Files.readAllBytes(Path.of(cols[1]))
        val outPng = Path.of(cols[2])
        val png =
          renderToPng(
            bytes = bytes,
            widthPx = cols[3].toInt(),
            heightPx = cols[4].toInt(),
            darkTheme = parseDarkTheme(cols[5]),
            initialEpochMillis = cols[6].toLong(),
            elapsedSeconds = cols[7].toFloat(),
          )
        outPng.parent?.let(Files::createDirectories)
        Files.write(outPng, png)
      }
      outcome.fold(
        onSuccess = { "$id\tOK" },
        onFailure = { error ->
          val rawMsg = error.message ?: error::class.simpleName ?: "error"
          val safeMsg = rawMsg.replace(TSV_UNSAFE_WHITESPACE, " ").trim()
          "$id\tERR\t$safeMsg"
        },
      )
    }
    resultsFile.parent?.let(Files::createDirectories)
    val content = if (outcomes.isEmpty()) "" else outcomes.joinToString("\n", postfix = "\n")
    Files.writeString(resultsFile, content, Charsets.UTF_8)
  }
}

private fun loadBundledMonoTypefaces(): RcTypefaceLoader {
  val regularBytes = readFontResource("fonts/DejaVuSansMono.ttf")
  val boldBytes = readFontResource("fonts/DejaVuSansMono-Bold.ttf")
  val monoFaces =
    RcFontFaces(
      listOf(
        RcFontFace(identity = "DejaVuSansMono", data = regularBytes, weight = 400, italic = false),
        RcFontFace(
          identity = "DejaVuSansMono-Bold",
          data = boldBytes,
          weight = 700,
          italic = false,
        ),
      ),
    )
  return RcBundledTypefaceLoader(
    mapOf(
      "default" to monoFaces,
      "sans-serif" to monoFaces,
      "serif" to monoFaces,
      "monospace" to monoFaces,
    ),
  )
}

private fun readFontResource(resourcePath: String): ByteArray {
  val stream =
    checkNotNull(
      CmpReferencePlayerRenderer::class.java.classLoader.getResourceAsStream(resourcePath),
    ) {
      "Bundled font resource not found on classpath: $resourcePath"
    }
  return stream.use { it.readBytes() }
}

private fun parseDarkTheme(raw: String): Boolean =
  when (raw.lowercase()) {
    "dark" -> true
    "light" -> false
    else -> throw IllegalArgumentException("theme must be 'dark' or 'light', was '$raw'")
  }

private inline fun <T> runNonFatal(block: () -> T): Result<T> =
  runCatching(block).onFailure { error -> if (error is Error) throw error }

/**
 * CLI entrypoint invoked by `:rcli-conformance` as an isolated JVM subprocess (renders at `density
 * = 1f`).
 */
fun main(args: Array<String>) {
  require(args.isNotEmpty()) {
    "Usage: single <inRc> <outPng> <widthPx> <heightPx> <dark|light> <epochMillis> [seconds] | " +
      "batch <jobsTsv> <resultsTsv>"
  }
  when (args[0]) {
    "single" -> {
      require(args.size in 7..8) {
        "Usage: single <inRc> <outPng> <widthPx> <heightPx> <dark|light> <epochMillis> [seconds]"
      }
      val bytes = Files.readAllBytes(Path.of(args[1]))
      val outPng = Path.of(args[2])
      val png =
        CmpReferencePlayerRenderer.renderToPng(
          bytes = bytes,
          widthPx = args[3].toInt(),
          heightPx = args[4].toInt(),
          darkTheme = parseDarkTheme(args[5]),
          initialEpochMillis = args[6].toLong(),
          elapsedSeconds = args.getOrNull(7)?.toFloat() ?: 0f,
        )
      outPng.parent?.let(Files::createDirectories)
      Files.write(outPng, png)
    }
    "batch" -> {
      require(args.size == 3) { "Usage: batch <jobsTsv> <resultsTsv>" }
      CmpReferencePlayerRenderer.runBatch(Path.of(args[1]), Path.of(args[2]))
    }
    else -> throw IllegalArgumentException("Unknown command: ${args[0]}")
  }
}
