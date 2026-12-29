package codes.ingram.rcli.conformance.tier3

import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
import codes.ingram.rcli.conformance.screenshot.AnsiToPngRenderer
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TextScale
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Collections
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import javax.imageio.ImageIO
import kotlin.math.ceil

/**
 * In-process Kitty Hybrid virtual terminal and RGBA compositor for Tier 3 conformance verification.
 *
 * Parses raw Kitty wire streams combining standard VT100/ANSI cells (delegated to
 * [AnsiVirtualTerminal]), Kitty Text Sizing Protocol (`OSC 66`) spans, and Kitty Graphics Protocol
 * (`APC G`) base64/zlib/chunked transmissions, placements, deletions, and `z`-index layering.
 * Reconstructs a [TerminalFrame] and composites layers in exact `z`-index order (`z < 0` behind
 * native/OSC-66 text, `z >= 0` above text) via [AnsiToPngRenderer].
 */
class KittyVirtualTerminalCompositor(val columns: Int, val rows: Int) {
  /** Underlying VT100/ANSI screen buffer emulator for standard cell/cursor/SGR state. */
  val terminal: AnsiVirtualTerminal = AnsiVirtualTerminal(columns, rows)

  private val storedImages = LinkedHashMap<Int, StoredKittyImage>()
  private val placements = ArrayList<KittyPlacement>()
  private val osc66Scales = HashMap<Long, TextScale>()
  private val compositorErrors = ArrayList<String>()

  private var pendingApcCtrl: Map<String, String>? = null
  private val pendingApcPayload = StringBuilder()
  private var nextAutoId = 1_000_000

  /** Number of decoded RGBA images currently stored in virtual terminal memory. */
  val storedImageCount: Int
    get() = storedImages.size

  /** Number of active visible image placements currently on screen. */
  val activePlacementCount: Int
    get() = placements.size

  /** All malformed escape, OSC 66, or Kitty Graphics (`APC G`) sequences recorded. */
  val malformedSequences: List<String>
    get() = Collections.unmodifiableList(terminal.malformedSequences + compositorErrors)

  /** Feeds UTF-8 encoded Kitty wire [bytes] into the compositor. */
  fun feed(bytes: ByteArray) = feed(bytes.toString(Charsets.UTF_8))

  /** Feeds raw Kitty wire [wire] text (ANSI + OSC 66 + APC G) into the compositor. */
  fun feed(wire: String) {
    var cursor = 0
    while (cursor < wire.length) {
      val nextEsc = wire.indexOf('\u001B', cursor)
      if (nextEsc < 0) {
        terminal.feed(wire.substring(cursor), endOfStream = false)
        break
      }
      if (nextEsc > cursor) terminal.feed(wire.substring(cursor, nextEsc), endOfStream = false)
      cursor =
        when {
          wire.startsWith(APC_G_PREFIX, nextEsc) -> consumeApcG(wire, nextEsc)
          wire.startsWith(OSC_66_PREFIX, nextEsc) -> consumeOsc66(wire, nextEsc)
          else -> {
            terminal.feed("\u001B", endOfStream = false)
            nextEsc + 1
          }
        }
    }
    terminal.finish()
    if (pendingApcCtrl != null) {
      compositorErrors.add("Unterminated chunked APC G transmission (m=1 without final m=0)")
      pendingApcCtrl = null
      pendingApcPayload.setLength(0)
    }
  }

  /** Reconstructs the composited [TerminalFrame] (cells + OSC 66 scales + z-ordered layers). */
  fun toTerminalFrame(): TerminalFrame {
    val viewport = CellRect(0, 0, columns, rows)
    val layers = placements.mapNotNull { p ->
      val img = storedImages[p.imageId] ?: return@mapNotNull null
      val clipped = p.bounds.intersect(viewport)
      if (clipped.isEmpty) return@mapNotNull null
      GraphicsLayer(
        id = p.placementId,
        zIndex = p.zIndex,
        bounds = clipped,
        pixelWidth = img.width,
        pixelHeight = img.height,
        contentHash = img.rgba.contentHashCode().toLong(),
        rgbaPixels = img.rgba,
      )
    }
    return TerminalFrame(buildScaledGrid(), layers)
  }

  private fun buildScaledGrid(): CellGridSnapshot {
    val grid = CellGrid(columns, rows)
    val base = terminal.snapshot()
    for (row in 0 until rows) {
      for (col in 0 until columns) {
        val cell = base[col, row]
        if (cell.isContinuation) continue
        val scale = osc66Scales[cellKey(col, row)]
        grid[col, row] = if (scale != null) cell.copy(textScale = scale) else cell
      }
    }
    return grid.snapshot()
  }

  /** Composites the parsed Kitty virtual terminal state to deterministic PNG bytes. */
  fun renderToPng(
    theme: TerminalTheme = TerminalTheme.DARK,
    cellWidthPx: Int = DEFAULT_CELL_W,
    cellHeightPx: Int = DEFAULT_CELL_H,
  ): ByteArray = AnsiToPngRenderer.renderToPng(toTerminalFrame(), theme, cellWidthPx, cellHeightPx)

  /** Composites the parsed Kitty virtual terminal state to an RGBA [BufferedImage]. */
  fun renderToBufferedImage(
    theme: TerminalTheme = TerminalTheme.DARK,
    cellWidthPx: Int = DEFAULT_CELL_W,
    cellHeightPx: Int = DEFAULT_CELL_H,
  ): BufferedImage =
    checkNotNull(ImageIO.read(ByteArrayInputStream(renderToPng(theme, cellWidthPx, cellHeightPx))))

  private fun consumeApcG(wire: String, start: Int): Int {
    val end = wire.indexOf(ST, start + APC_G_PREFIX.length)
    if (end < 0) {
      compositorErrors.add("Unterminated APC G sequence at offset $start")
      return wire.length
    }
    handleApcGBody(wire.substring(start + APC_G_PREFIX.length, end))
    return end + ST.length
  }

  private fun consumeOsc66(wire: String, start: Int): Int {
    val stIdx = wire.indexOf(ST, start + OSC_66_PREFIX.length)
    val belIdx = wire.indexOf('\u0007', start + OSC_66_PREFIX.length)
    val (end, termLen) =
      when {
        stIdx >= 0 && (belIdx < 0 || stIdx < belIdx) -> stIdx to ST.length
        belIdx >= 0 -> belIdx to 1
        else -> {
          compositorErrors.add("Unterminated OSC 66 sequence at offset $start")
          return wire.length
        }
      }
    handleOsc66Body(wire.substring(start + OSC_66_PREFIX.length, end))
    return end + termLen
  }

  private fun handleOsc66Body(body: String) {
    val sep = body.indexOf(';')
    if (sep < 0) {
      compositorErrors.add("Malformed OSC 66 payload missing ';': $body")
      return
    }
    val params = parseKeyValues(body.substring(0, sep), ':')
    val scale = params["s"]?.toIntOrNull() ?: 1
    val num = params["n"]?.toIntOrNull() ?: 0
    val den = params["d"]?.toIntOrNull() ?: 0
    val effective =
      if (num > 0 && den > num) scale.toFloat() * num / den else scale.toFloat().coerceAtLeast(1f)
    val textScale = TextScale(effective)
    val spanCols = ceil(effective.toDouble()).toInt().coerceAtLeast(1)
    val text = body.substring(sep + 1)
    for (cluster in UnicodeTextMeasurer.graphemes(text)) {
      if (cluster.displayWidth <= 0) continue
      val col = terminal.cursorCol
      val row = terminal.cursorRow
      osc66Scales[cellKey(col, row)] = textScale
      terminal.feed(cluster.text, endOfStream = false)
      val extraCols = spanCols * cluster.displayWidth - cluster.displayWidth
      if (extraCols > 0 && terminal.cursorCol + extraCols < columns) {
        terminal.feed("\u001B[${extraCols}C", endOfStream = false)
      }
    }
  }

  private fun handleApcGBody(body: String) {
    val sep = body.indexOf(';')
    val ctrlStr = if (sep >= 0) body.substring(0, sep) else body
    val payload = if (sep >= 0) body.substring(sep + 1) else ""
    val ctrl = parseKeyValues(ctrlStr, ',')
    val more = ctrl["m"] == "1"

    val activeCtrl =
      if (pendingApcCtrl != null) {
        pendingApcPayload.append(payload)
        if (more) return
        val merged = pendingApcCtrl!!
        pendingApcCtrl = null
        merged
      } else if (more) {
        pendingApcCtrl = ctrl
        pendingApcPayload.setLength(0)
        pendingApcPayload.append(payload)
        return
      } else {
        pendingApcPayload.setLength(0)
        pendingApcPayload.append(payload)
        ctrl
      }

    val fullBase64 = pendingApcPayload.toString()
    pendingApcPayload.setLength(0)
    dispatchApcCommand(activeCtrl, fullBase64)
  }

  private fun dispatchApcCommand(ctrl: Map<String, String>, base64Payload: String) {
    when (ctrl["a"] ?: "t") {
      "t" -> storeTransmittedImage(ctrl, base64Payload)
      "T" -> storeTransmittedImage(ctrl, base64Payload)?.let { placeImage(it, ctrl) }
      "p" ->
        ctrl["i"]?.toIntOrNull()?.let { placeImage(it, ctrl) }
          ?: compositorErrors.add("APC G a=p missing image id")
      "d" -> handleDelete(ctrl)
      else -> compositorErrors.add("Unsupported APC G action: ${ctrl["a"]}")
    }
  }

  private fun storeTransmittedImage(ctrl: Map<String, String>, base64Payload: String): Int? {
    val rawBytes =
      try {
        Base64.getDecoder().decode(base64Payload)
      } catch (_: IllegalArgumentException) {
        compositorErrors.add("Invalid Base64 in APC G payload")
        return null
      }
    val decoded = if (ctrl["o"] == "z") inflateZlib(rawBytes) ?: return null else rawBytes
    val format = ctrl["f"]?.toIntOrNull() ?: 32
    val image = decodePixelFormat(format, ctrl, decoded) ?: return null
    val imageId = ctrl["i"]?.toIntOrNull() ?: nextAutoId++
    storedImages[imageId] = image
    return imageId
  }

  private fun decodePixelFormat(
    format: Int,
    ctrl: Map<String, String>,
    bytes: ByteArray,
  ): StoredKittyImage? =
    when (format) {
      32,
      24 -> {
        val w = ctrl["s"]?.toIntOrNull() ?: 0
        val h = ctrl["v"]?.toIntOrNull() ?: 0
        val bpp = if (format == 32) 4 else 3
        val expectedBytes = w.toLong() * h.toLong() * bpp
        if (w <= 0 || h <= 0 || bytes.size.toLong() != expectedBytes) {
          compositorErrors.add("APC G f=$format size mismatch: ${bytes.size} bytes for ${w}x$h")
          null
        } else {
          StoredKittyImage(w, h, if (format == 32) bytes else rgbToRgba(bytes, w * h))
        }
      }
      100 -> decodePngToRgba(bytes)
      else -> {
        compositorErrors.add("Unsupported APC G format f=$format")
        null
      }
    }

  private fun decodePngToRgba(pngBytes: ByteArray): StoredKittyImage? {
    val img = ImageIO.read(ByteArrayInputStream(pngBytes))
    if (img == null) {
      compositorErrors.add("Invalid PNG payload in APC G f=100")
      return null
    }
    val rgba = ByteArray(img.width * img.height * 4)
    var out = 0
    for (y in 0 until img.height) {
      for (x in 0 until img.width) {
        val argb = img.getRGB(x, y)
        rgba[out++] = ((argb ushr 16) and 0xFF).toByte()
        rgba[out++] = ((argb ushr 8) and 0xFF).toByte()
        rgba[out++] = (argb and 0xFF).toByte()
        rgba[out++] = ((argb ushr 24) and 0xFF).toByte()
      }
    }
    return StoredKittyImage(img.width, img.height, rgba)
  }

  private fun placeImage(imageId: Int, ctrl: Map<String, String>) {
    if (imageId !in storedImages) {
      compositorErrors.add("APC G placement references unknown image id=$imageId")
      return
    }
    val placementId = ctrl["p"]?.toIntOrNull() ?: nextAutoId++
    val cols = (ctrl["c"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
    val rowSpan = (ctrl["r"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
    val z = ctrl["z"]?.toIntOrNull() ?: 0
    val bounds =
      CellRect(
        terminal.cursorCol,
        terminal.cursorRow,
        terminal.cursorCol + cols,
        terminal.cursorRow + rowSpan,
      )
    placements.removeAll { it.imageId == imageId && it.placementId == placementId }
    placements.add(KittyPlacement(imageId, placementId, bounds, z))
  }

  private fun handleDelete(ctrl: Map<String, String>) {
    val selector = ctrl["d"] ?: "a"
    val imgId = ctrl["i"]?.toIntOrNull()
    val pid = ctrl["p"]?.toIntOrNull()
    when (selector) {
      "a" -> placements.clear()
      "A" -> {
        placements.clear()
        storedImages.clear()
      }
      "i",
      "I" -> {
        if (imgId != null) {
          placements.removeAll { it.imageId == imgId && (pid == null || it.placementId == pid) }
          if (selector == "I" && (pid == null || placements.none { it.imageId == imgId })) {
            storedImages.remove(imgId)
          }
        }
      }
      else -> compositorErrors.add("Unsupported APC G delete selector d=$selector")
    }
  }

  private fun inflateZlib(compressed: ByteArray): ByteArray? {
    val inflater = Inflater()
    return try {
      inflater.setInput(compressed)
      val out = ByteArrayOutputStream(compressed.size * 2)
      val buf = ByteArray(4096)
      while (!inflater.finished()) {
        val count = inflater.inflate(buf)
        when {
          count == 0 && inflater.needsDictionary() -> {
            compositorErrors.add("Unsupported preset dictionary (FDICT) in APC G o=z stream")
            return null
          }
          count == 0 && inflater.needsInput() -> break
          else -> out.write(buf, 0, count)
        }
      }
      out.toByteArray()
    } catch (e: DataFormatException) {
      compositorErrors.add("Invalid zlib stream in APC G o=z: ${e.message}")
      null
    } finally {
      inflater.end()
    }
  }
}

private const val APC_G_PREFIX = "\u001B_G"
private const val OSC_66_PREFIX = "\u001B]66;"
private const val ST = "\u001B\\"
private const val DEFAULT_CELL_W = 10
private const val DEFAULT_CELL_H = 20

private class StoredKittyImage(val width: Int, val height: Int, val rgba: ByteArray)

private data class KittyPlacement(
  val imageId: Int,
  val placementId: Int,
  val bounds: CellRect,
  val zIndex: Int,
)

private fun cellKey(col: Int, row: Int): Long =
  (row.toLong() shl 32) or (col.toLong() and 0xFFFFFFFFL)

private fun parseKeyValues(raw: String, sep: Char): Map<String, String> {
  if (raw.isEmpty()) return emptyMap()
  val map = LinkedHashMap<String, String>()
  for (part in raw.split(sep)) {
    val eq = part.indexOf('=')
    if (eq > 0) map[part.substring(0, eq)] = part.substring(eq + 1)
  }
  return map
}

private fun rgbToRgba(rgb: ByteArray, pixelCount: Int): ByteArray {
  val rgba = ByteArray(pixelCount * 4)
  for (i in 0 until pixelCount) {
    rgba[i * 4] = rgb[i * 3]
    rgba[i * 4 + 1] = rgb[i * 3 + 1]
    rgba[i * 4 + 2] = rgb[i * 3 + 2]
    rgba[i * 4 + 3] = 0xFF.toByte()
  }
  return rgba
}
