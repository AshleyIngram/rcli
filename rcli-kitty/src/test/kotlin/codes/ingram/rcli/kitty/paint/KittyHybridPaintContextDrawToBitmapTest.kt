package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.DrawToBitmap
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class KittyHybridPaintContextDrawToBitmapTest {
  private val metrics =
    TerminalMetrics(columns = 20, rows = 10, cellPixelWidth = 8f, cellPixelHeight = 16f)

  @Test
  fun drawToBitmap_clearModeAndBlit_rendersOffscreenPixelsOntoMainCanvas() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    remote.putObject(47, BitmapData(47, 32, 32, ByteArray(0)))

    KittyHybridPaintContext(remote, metrics, surface).use { ctx ->
      ctx.matrixTranslate(16f, 16f)
      ctx.drawToBitmap(bitmapId = 47, mode = 0, color = 0xFFFF0000.toInt())
      ctx.applyPaint(PaintBundle().apply { setColor(0xFF00FF00.toInt()) })
      ctx.drawRect(0f, 0f, 16f, 32f)
      ctx.drawToBitmap(bitmapId = 0, mode = 0, color = 0)

      // Snapshot exists and parent translate(16, 16) was restored on main canvas.
      val snap = ctx.compositor.offscreenBitmaps.resolveSnapshot(47)
      assertThat(snap).isNotNull()
      assertThat(snap!!.width).isEqualTo(32)
      assertThat(snap.height).isEqualTo(32)
      // Left half is green, right half is cleared red.
      assertThat(snap.getPixel(4, 4)).isEqualTo(0xFF00FF00.toInt())
      assertThat(snap.getPixel(24, 4)).isEqualTo(0xFFFF0000.toInt())

      // Blitting bitmap 47 at (0, 0, 32, 32) places it at (16, 16) due to restored parent matrix.
      ctx.applyPaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
      ctx.drawBitmap(47, 0f, 0f, 32f, 32f)
      ctx.endFrame()
    }

    val layers = surface.buildFrame().graphicsLayers
    assertThat(layers).hasSize(1)
    val layer = layers.first()
    val originX = layer.bounds.left * 8
    val originY = layer.bounds.top * 16
    val rgba = layer.copyRgbaPixels()
    fun rgbaAt(canvasX: Int, canvasY: Int): List<Int> {
      val idx = ((canvasY - originY) * layer.pixelWidth + (canvasX - originX)) * 4
      return (0..3).map { rgba[idx + it].toInt() and 0xFF }
    }
    // Blit landed at (16..48, 16..48): (20, 20) is green, (40, 20) is red.
    assertThat(rgbaAt(20, 20)).containsExactly(0, 255, 0, 255).inOrder()
    assertThat(rgbaAt(40, 20)).containsExactly(255, 0, 0, 255).inOrder()
  }

  @Test
  fun drawToBitmap_noInitializeMode_preservesPriorPixelsAcrossCallsAndFrames() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    remote.putObject(48, BitmapData(48, 16, 16, ByteArray(0)))

    KittyHybridPaintContext(remote, metrics, surface).use { ctx ->
      // Frame 1: clear to blue and draw a red square in top-left.
      ctx.drawToBitmap(bitmapId = 48, mode = 0, color = 0xFF0000FF.toInt())
      ctx.applyPaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
      ctx.drawRect(0f, 0f, 8f, 8f)
      ctx.drawToBitmap(bitmapId = 0, mode = 0, color = 0)
      ctx.endFrame()

      // Frame 2: reset() preserves persistent offscreen surface when MODE_NO_INITIALIZE is set.
      ctx.reset()
      ctx.drawToBitmap(
        bitmapId = 48,
        mode = DrawToBitmap.MODE_NO_INITIALIZE,
        color = 0xFF000000.toInt(),
      )
      ctx.applyPaint(PaintBundle().apply { setColor(0xFF00FF00.toInt()) })
      ctx.drawRect(8f, 8f, 16f, 16f)
      ctx.drawToBitmap(bitmapId = 0, mode = 0, color = 0)

      val snap = ctx.compositor.offscreenBitmaps.resolveSnapshot(48)!!
      assertThat(snap.getPixel(2, 2)).isEqualTo(0xFFFF0000.toInt())
      assertThat(snap.getPixel(12, 12)).isEqualTo(0xFF00FF00.toInt())
      assertThat(snap.getPixel(12, 2)).isEqualTo(0xFF0000FF.toInt())

      // Negative control: releaseOffscreenBitmaps() clears cached snapshots and surfaces.
      ctx.releaseOffscreenBitmaps()
      assertThat(ctx.compositor.offscreenBitmaps.resolveSnapshot(48)).isNull()
    }
  }

  @Test
  fun drawToBitmap_unknownIdZeroDimensionsDirectSwitchAndUnmatchedSave_handlesSafely() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    remote.putObject(50, BitmapData(50, 0, 0, ByteArray(0)))
    remote.putObject(51, BitmapData(51, 16, 16, ByteArray(0)))
    remote.putObject(52, BitmapData(52, 16, 16, ByteArray(0)))

    KittyHybridPaintContext(remote, metrics, surface).use { ctx ->
      // Negative controls: unknown ID and 0x0 BitmapData do not activate an offscreen target.
      ctx.drawToBitmap(bitmapId = 999, mode = 0, color = 0xFFFFFFFF.toInt())
      assertThat(ctx.compositor.offscreenBitmaps.isActive).isFalse()
      ctx.drawToBitmap(bitmapId = 50, mode = 0, color = 0xFFFFFFFF.toInt())
      assertThat(ctx.compositor.offscreenBitmaps.isActive).isFalse()

      // Direct switch 51 -> 52 -> 0 with unmatched matrixSave inside 51 unwinds cleanly.
      ctx.drawToBitmap(bitmapId = 51, mode = 0, color = 0xFF112233.toInt())
      ctx.matrixSave()
      ctx.matrixTranslate(4f, 4f)
      ctx.drawToBitmap(bitmapId = 52, mode = 0, color = 0xFF445566.toInt())
      ctx.drawToBitmap(bitmapId = 0, mode = 0, color = 0)

      assertThat(ctx.compositor.offscreenBitmaps.isActive).isFalse()
      assertThat(ctx.compositor.offscreenBitmaps.resolveSnapshot(51)!!.getPixel(0, 0))
        .isEqualTo(0xFF112233.toInt())
      assertThat(ctx.compositor.offscreenBitmaps.resolveSnapshot(52)!!.getPixel(0, 0))
        .isEqualTo(0xFF445566.toInt())
    }
  }

  @Test
  fun drawToBitmap_nestedGraphicsLayer_compositesIntoOffscreenBitmapAndNotMainCanvas() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    remote.putObject(60, BitmapData(60, 24, 24, ByteArray(0)))

    KittyHybridPaintContext(remote, metrics, surface).use { ctx ->
      ctx.drawToBitmap(bitmapId = 60, mode = 0, color = 0xFF0000FF.toInt())
      ctx.startGraphicsLayer(12, 12)
      ctx.applyPaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
      ctx.drawRect(0f, 0f, 12f, 12f)
      ctx.endGraphicsLayer()
      ctx.drawToBitmap(bitmapId = 0, mode = 0, color = 0)
      ctx.endFrame()

      // Nested GraphicsLayer composited into bitmap 60, emitting zero root layers on main canvas.
      assertThat(surface.buildFrame().graphicsLayers).isEmpty()
      val snap = ctx.compositor.offscreenBitmaps.resolveSnapshot(60)!!
      assertThat(snap.getPixel(4, 4)).isEqualTo(0xFFFF0000.toInt())
      assertThat(snap.getPixel(18, 18)).isEqualTo(0xFF0000FF.toInt())
    }
  }

  @Test
  fun drawToBitmap_directRetargetSameIdWithSaveAndResize_isolatesClipAndMatrix() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    remote.putObject(61, BitmapData(61, 16, 16, ByteArray(0)))

    KittyHybridPaintContext(remote, metrics, surface).use { ctx ->
      // Session 1: clip to top-left 8x8, push unmatched save + translate, draw red.
      ctx.drawToBitmap(bitmapId = 61, mode = 0, color = 0xFF0000FF.toInt())
      ctx.clipRect(0f, 0f, 8f, 8f)
      ctx.matrixSave()
      ctx.matrixTranslate(4f, 4f)
      ctx.applyPaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
      ctx.drawRect(0f, 0f, 8f, 8f)

      // Direct re-target 61 -> 61 with MODE_NO_INITIALIZE: prior clip/translate must not leak.
      ctx.drawToBitmap(bitmapId = 61, mode = DrawToBitmap.MODE_NO_INITIALIZE, color = 0)
      ctx.applyPaint(PaintBundle().apply { setColor(0xFF00FF00.toInt()) })
      ctx.drawRect(10f, 10f, 16f, 16f)

      // Direct re-target 61 -> 61 after dimension change (16x16 -> 24x24) with unmatched save
      // must dispose old backend cleanly without throwing on stale restore.
      ctx.matrixSave()
      remote.putObject(61, BitmapData(61, 24, 24, ByteArray(0)))
      ctx.drawToBitmap(bitmapId = 61, mode = 0, color = 0xFF123456.toInt())
      ctx.drawToBitmap(bitmapId = 0, mode = 0, color = 0)

      val snap = ctx.compositor.offscreenBitmaps.resolveSnapshot(61)!!
      assertThat(snap.width).isEqualTo(24)
      assertThat(snap.height).isEqualTo(24)
      assertThat(snap.getPixel(20, 20)).isEqualTo(0xFF123456.toInt())
    }
  }

  @Test
  fun drawToBitmap_unclosedAcrossEndFrameAndReset_finalizesSnapshotRestoresParentAndClearsClips() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    remote.putObject(62, BitmapData(62, 16, 16, ByteArray(0)))

    KittyHybridPaintContext(remote, metrics, surface).use { ctx ->
      ctx.matrixTranslate(8f, 8f)
      ctx.drawToBitmap(bitmapId = 62, mode = 0, color = 0xFF0000FF.toInt())
      ctx.clipRect(0f, 0f, 4f, 4f)
      ctx.matrixSave()
      ctx.applyPaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
      ctx.drawRect(0f, 0f, 16f, 16f)
      // Intentionally omit drawToBitmap(0, ...) before endFrame().
      ctx.endFrame()

      assertThat(ctx.compositor.offscreenBitmaps.isActive).isFalse()
      assertThat(ctx.matrixSaved).isEmpty()
      assertThat(ctx.currentMatrix.m02).isEqualTo(8f)
      val snap1 = ctx.compositor.offscreenBitmaps.resolveSnapshot(62)!!
      assertThat(snap1.getPixel(2, 2)).isEqualTo(0xFFFF0000.toInt())
      assertThat(snap1.getPixel(12, 12)).isEqualTo(0xFF0000FF.toInt())

      // Next frame after reset(): MODE_NO_INITIALIZE is unclipped and preserves prior pixels.
      ctx.reset()
      ctx.drawToBitmap(bitmapId = 62, mode = DrawToBitmap.MODE_NO_INITIALIZE, color = 0)
      ctx.applyPaint(PaintBundle().apply { setColor(0xFF00FF00.toInt()) })
      ctx.drawRect(8f, 8f, 16f, 16f)
      ctx.drawToBitmap(bitmapId = 0, mode = 0, color = 0)

      val snap2 = ctx.compositor.offscreenBitmaps.resolveSnapshot(62)!!
      assertThat(snap2.getPixel(2, 2)).isEqualTo(0xFFFF0000.toInt())
      assertThat(snap2.getPixel(12, 12)).isEqualTo(0xFF00FF00.toInt())
    }
  }
}
