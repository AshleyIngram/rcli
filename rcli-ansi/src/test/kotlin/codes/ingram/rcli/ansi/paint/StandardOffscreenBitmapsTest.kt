package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.DrawToBitmap
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class StandardOffscreenBitmapsTest {
  @Test
  fun drawToBitmap_clearModeAndDrawBitmap_isolatesMainGridAndRendersOffscreenContent() {
    val red = 0xFFFF0000.toInt()
    val blue = 0xFF0000FF.toInt()
    val context = TerminalRemoteContext()
    loadSolidBitmap(context, id = 10, width = 32, height = 32, argb = 0x00000000)
    val (grid, paint) = newContext(context, columns = 8, rows = 4)

    // Redirect to offscreen bitmap 10, clear to blue, and draw a red top half.
    paint.drawToBitmap(10, 0, blue)
    paint.applySolid(red)
    paint.drawRect(0f, 0f, 32f, 16f)

    // Negative control: offscreen draws must NOT leak onto the main grid.
    assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(grid[2, 1]).isEqualTo(Cell.EMPTY)

    // Return to main canvas and draw bitmap 10 onto (0, 0, 32, 32) = cols 0..3, rows 0..1.
    paint.drawToBitmap(0, 0, 0)
    paint.drawBitmap(10, 0, 0, 32, 32, 0, 0, 32, 32, -1)

    // Top row (row 0, y=0..15) is red; bottom row (row 1, y=16..31) is blue.
    assertThat(grid[1, 0].bg).isEqualTo(TerminalColor.Rgb(red))
    assertThat(grid[1, 1].bg).isEqualTo(TerminalColor.Rgb(blue))
    assertThat(grid[6, 0]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawToBitmap_modeNoInitialize_preservesPreviousOffscreenPixelsAcrossSessions() {
    val green = 0xFF00FF00.toInt()
    val yellow = 0xFFFFFF00.toInt()
    val context = TerminalRemoteContext()
    loadSolidBitmap(context, id = 11, width = 32, height = 32, argb = 0x00000000)
    val (grid, paint) = newContext(context, columns = 8, rows = 4)

    // Session 1: clear to transparent, draw green on left half.
    paint.drawToBitmap(11, 0, 0x00000000)
    paint.applySolid(green)
    paint.drawRect(0f, 0f, 16f, 32f)
    paint.drawToBitmap(0, 0, 0)

    // Session 2: MODE_NO_INITIALIZE preserves green left half while adding yellow right half.
    paint.drawToBitmap(11, DrawToBitmap.MODE_NO_INITIALIZE, 0xFF000000.toInt())
    paint.applySolid(yellow)
    paint.drawRect(16f, 0f, 32f, 32f)
    paint.drawToBitmap(0, 0, 0)

    paint.drawBitmap(11, 0, 0, 32, 32, 0, 0, 32, 32, -1)
    assertThat(grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(green))
    assertThat(grid[3, 0].bg).isEqualTo(TerminalColor.Rgb(yellow))
  }

  @Test
  fun drawToBitmap_textureShaderSampling_samplesOffscreenSnapshotOnMainCanvas() {
    val cyan = 0xFF00FFFF.toInt()
    val magenta = 0xFFFF00FF.toInt()
    val context = TerminalRemoteContext()
    loadSolidBitmap(context, id = 12, width = 16, height = 16, argb = 0x00000000)
    val (grid, paint) = newContext(context, columns = 6, rows = 2)

    paint.drawToBitmap(12, 0, magenta)
    paint.applySolid(cyan)
    paint.drawRect(0f, 0f, 16f, 8f)
    paint.drawToBitmap(0, 0, 0)

    // Use offscreen bitmap 12 as a REPEAT textureShader on a main-canvas rect.
    val bundle = PaintBundle()
    bundle.setStyle(PaintBundle.STYLE_FILL)
    bundle.setTextureShader(12, 1, 1, 0, 1)
    paint.applyPaint(bundle)
    paint.drawRect(0f, 0f, 32f, 16f)

    assertThat(grid[0, 0].grapheme).isEqualTo("▀")
    assertThat(grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(cyan))
    assertThat(grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(magenta))
    assertThat(grid[3, 0].grapheme).isEqualTo("▀")
  }

  @Test
  fun drawToBitmap_unbalancedClipsUnknownIdAndRelease_protectsMainCanvasState() {
    val red = 0xFFFF0000.toInt()
    val context = TerminalRemoteContext()
    loadSolidBitmap(context, id = 13, width = 16, height = 16, argb = 0x00000000)
    val (grid, paint) = newContext(context, columns = 8, rows = 4)

    // Push a transform and clip on the main canvas before going offscreen.
    paint.save()
    paint.translate(8f, 16f)
    paint.clipRect(0f, 0f, 32f, 32f)
    val mainClipBefore = grid.currentClip

    // Offscreen session leaves an unbalanced save + clipRect.
    paint.drawToBitmap(13, 0, red)
    paint.save()
    paint.clipRect(0f, 0f, 4f, 4f)
    paint.drawToBitmap(0, 0, 0)

    // Main canvas clip and matrix must be completely untouched.
    assertThat(grid.currentClip).isEqualTo(mainClipBefore)
    assertThat(paint.matrixStack.current.m02).isWithin(1e-5f).of(8f)
    assertThat(paint.matrixStack.current.m12).isWithin(1e-5f).of(16f)
    paint.restore()
    assertThat(grid.currentClip).isEqualTo(CellRect(0, 0, 8, 4))

    // Unknown bitmap ID is a safe no-op that keeps main canvas active.
    paint.drawToBitmap(999, 0, red)
    assertThat(paint.surface.grid).isSameInstanceAs(grid)

    // releaseOffscreenBitmaps clears snapshots so resolveBitmap falls back to original transparent.
    assertThat(paint.resolveBitmap(13)!!.getPixel(0, 0)).isEqualTo(red)
    paint.releaseOffscreenBitmaps()
    assertThat(paint.resolveBitmap(13)!!.getPixel(0, 0)).isEqualTo(0x00000000)
  }

  @Test
  fun drawToBitmap_firstSessionNoInitialize_seedsFromInitialBitmapWithTransparency() {
    val blue = 0xFF0000FF.toInt()
    val yellow = 0xFFFFFF00.toInt()
    val context = TerminalRemoteContext()
    // 16x16 initial bitmap: top half transparent, bottom half opaque blue.
    val pixels = IntArray(16 * 16) { idx -> if (idx / 16 < 8) 0x00000000 else blue }
    loadRawBitmap(context, id = 14, width = 16, height = 16, pixels = pixels)
    val (_, paint) = newContext(context, columns = 4, rows = 2)

    // First session on id=14 uses MODE_NO_INITIALIZE, seeding from the initial bitmap and drawing
    // yellow only on the right half (x=8..16).
    paint.drawToBitmap(14, DrawToBitmap.MODE_NO_INITIALIZE, 0xFF000000.toInt())
    paint.applySolid(yellow)
    paint.drawRect(8f, 0f, 16f, 16f)
    paint.drawToBitmap(0, 0, 0)

    val snapshot = paint.resolveBitmap(14)!!
    // Left half preserves seeded transparent top and opaque blue bottom.
    assertThat(snapshot.getPixel(2, 2)).isEqualTo(0x00000000)
    assertThat(snapshot.getPixel(2, 12)).isEqualTo(blue)
    // Right half has the newly drawn yellow.
    assertThat(snapshot.getPixel(12, 2)).isEqualTo(yellow)
  }

  @Test
  fun drawToBitmap_directSwitchBetweenTargetsAndReset_finalizesAndRestoresMainCanvas() {
    val red = 0xFFFF0000.toInt()
    val green = 0xFF00FF00.toInt()
    val context = TerminalRemoteContext()
    loadSolidBitmap(context, id = 15, width = 16, height = 16, argb = 0x00000000)
    loadSolidBitmap(context, id = 16, width = 16, height = 16, argb = 0x00000000)
    val (grid, paint) = newContext(context, columns = 6, rows = 4)

    // Direct switch A (15) -> B (16) -> main (0) without intervening 0.
    paint.drawToBitmap(15, 0, red)
    paint.drawToBitmap(16, 0, green)
    assertThat(paint.resolveBitmap(15)!!.getPixel(0, 0)).isEqualTo(red)
    paint.drawToBitmap(0, 0, 0)
    assertThat(paint.surface.grid).isSameInstanceAs(grid)
    assertThat(paint.resolveBitmap(16)!!.getPixel(0, 0)).isEqualTo(green)

    // Switching from an active target to an unknown ID finalizes active target and restores main.
    paint.drawToBitmap(15, 0, green)
    paint.drawToBitmap(999, 0, red)
    assertThat(paint.surface.grid).isSameInstanceAs(grid)
    assertThat(paint.resolveBitmap(15)!!.getPixel(0, 0)).isEqualTo(green)

    // Unclosed offscreen target across reset() finalizes snapshot and restores main canvas.
    paint.drawToBitmap(16, 0, red)
    paint.reset()
    assertThat(paint.surface.grid).isSameInstanceAs(grid)
    assertThat(paint.resolveBitmap(16)!!.getPixel(0, 0)).isEqualTo(red)
  }

  @Test
  fun drawToBitmap_vectorBrailleOffscreen_decodesSetAndUnsetDotsInSnapshot() {
    val red = 0xFFFF0000.toInt()
    val context = TerminalRemoteContext()
    loadSolidBitmap(context, id = 17, width = 32, height = 32, argb = 0x00000000)
    val (_, paint) = newContext(context, columns = 8, rows = 4)

    // Draw a thin horizontal hairline across y=16 into transparent offscreen bitmap 17.
    paint.drawToBitmap(17, 0, 0x00000000)
    val bundle = PaintBundle()
    bundle.setStyle(PaintBundle.STYLE_STROKE)
    bundle.setColor(red)
    bundle.setStrokeWidth(1f)
    paint.applyPaint(bundle)
    paint.drawLine(0f, 16f, 32f, 16f)
    paint.drawToBitmap(0, 0, 0)

    val snapshot = paint.resolveBitmap(17)!!
    var redPixelsOnLine = 0
    for (y in 14..18) {
      if (snapshot.getPixel(16, y) == red) redPixelsOnLine++
    }
    assertThat(redPixelsOnLine).isGreaterThan(0)
    // Negative control: unset region far from the line stays transparent.
    assertThat(snapshot.getPixel(16, 0)).isEqualTo(0x00000000)
    assertThat(snapshot.getPixel(16, 31)).isEqualTo(0x00000000)
  }

  @Test
  fun drawToBitmap_emptyBitmapDataCappedGridAndInvalidDimensions_handlesAllSafely() {
    val blue = 0xFF0000FF.toInt()
    val context = TerminalRemoteContext()
    // Empty BitmapData (real CREATE_BITMAP / ENCODING_EMPTY flow) larger than 128x64 cap.
    context.putObject(18, BitmapData(18, 256, 256, ByteArray(0)))
    // Invalid 0x0 and oversized (> MAX_BITMAP_DIM) BitmapData negative controls.
    context.putObject(19, BitmapData(19, 0, 0, ByteArray(0)))
    context.putObject(20, BitmapData(20, 5000, 5000, ByteArray(0)))
    val (grid, paint) = newContext(context, columns = 8, rows = 4)

    paint.drawToBitmap(18, 0, blue)
    assertThat(paint.surface.grid.columns).isEqualTo(128)
    assertThat(paint.surface.grid.rows).isEqualTo(64)
    paint.drawToBitmap(0, 0, 0)
    val snapshot = paint.resolveBitmap(18)!!
    assertThat(snapshot.width).isEqualTo(256)
    assertThat(snapshot.height).isEqualTo(256)
    assertThat(snapshot.getPixel(255, 255)).isEqualTo(blue)

    // Negative controls: 0x0 and oversized targets are ignored without disturbing main canvas.
    paint.drawToBitmap(19, 0, blue)
    assertThat(paint.surface.grid).isSameInstanceAs(grid)
    assertThat(paint.resolveBitmap(19)).isNull()

    paint.drawToBitmap(20, 0, blue)
    assertThat(paint.surface.grid).isSameInstanceAs(grid)
    assertThat(paint.resolveBitmap(20)).isNull()
  }

  private fun loadRawBitmap(
    context: TerminalRemoteContext,
    id: Int,
    width: Int,
    height: Int,
    pixels: IntArray,
  ) {
    val bytes = ByteArray(pixels.size * 4)
    pixels.forEachIndexed { i, argb ->
      val base = i * 4
      bytes[base] = ((argb ushr 24) and 0xFF).toByte()
      bytes[base + 1] = ((argb ushr 16) and 0xFF).toByte()
      bytes[base + 2] = ((argb ushr 8) and 0xFF).toByte()
      bytes[base + 3] = (argb and 0xFF).toByte()
    }
    context.loadBitmap(
      id,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_RAW8888,
      width,
      height,
      bytes,
    )
  }

  private fun loadSolidBitmap(
    context: TerminalRemoteContext,
    id: Int,
    width: Int,
    height: Int,
    argb: Int,
  ) {
    val bytes = ByteArray(width * height * 4)
    val a = ((argb ushr 24) and 0xFF).toByte()
    val r = ((argb ushr 16) and 0xFF).toByte()
    val g = ((argb ushr 8) and 0xFF).toByte()
    val b = (argb and 0xFF).toByte()
    for (i in 0 until width * height) {
      val base = i * 4
      bytes[base] = a
      bytes[base + 1] = r
      bytes[base + 2] = g
      bytes[base + 3] = b
    }
    context.loadBitmap(
      id,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_RAW8888,
      width,
      height,
      bytes,
    )
  }

  private fun newContext(
    context: TerminalRemoteContext,
    columns: Int,
    rows: Int,
  ): Pair<CellGrid, StandardPaintContext> {
    val grid = CellGrid(columns, rows)
    val surface =
      object : TerminalSurfaceWriter {
        override val grid: CellGrid = grid

        override fun addGraphicsLayer(layer: GraphicsLayer) = Unit

        override fun setCursor(cursor: CursorState?) = Unit

        override fun buildFrame(): TerminalFrame = TerminalFrame(grid.snapshot())
      }
    val metrics =
      TerminalMetrics(columns = columns, rows = rows, cellPixelWidth = 8f, cellPixelHeight = 16f)
    return grid to StandardPaintContext(context, metrics, surface)
  }

  private fun StandardPaintContext.applySolid(argb: Int) {
    val bundle = PaintBundle()
    bundle.setStyle(PaintBundle.STYLE_FILL)
    bundle.setColor(argb)
    applyPaint(bundle)
  }
}
