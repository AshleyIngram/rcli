package codes.ingram.rcli.kitty.paint

import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.kitty.protocol.KittyGraphicsEncoder
import codes.ingram.rcli.kitty.raster.drawRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HybridLayerCompositorTest {
  private val metrics =
    TerminalMetrics(columns = 20, rows = 10, cellPixelWidth = 8f, cellPixelHeight = 16f)

  @Test
  fun flushTo_noDraws_emitsZeroLayers() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.flushTo(surface)
      assertFalse(compositor.hasBackgroundBackend)
      assertFalse(compositor.hasForegroundBackend)
    }
    assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
  }

  @Test
  fun flushTo_backgroundShapeOnly_emitsNegativeZIndexLayerWithExactRgbaPixels() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val paint = PaintState(color = 0xFF112233.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.draw(CellRect(1, 1, 3, 2), Matrix2D.IDENTITY) { backend ->
        backend.drawRect(8f, 16f, 24f, 32f, paint)
      }
      compositor.flushTo(surface)
      assertTrue(compositor.hasBackgroundBackend)
      assertFalse(compositor.hasForegroundBackend)
    }
    val layers = surface.buildFrame().graphicsLayers
    assertEquals(1, layers.size)
    val layer = layers.single()
    assertEquals(HybridLayerCompositor.BACKGROUND_LAYER_ID, layer.id)
    assertEquals(HybridLayerCompositor.BACKGROUND_Z_INDEX, layer.zIndex)
    assertTrue(layer.zIndex < 0)
    val pixels = layer.copyRgbaPixels()
    val center = ((layer.pixelHeight / 2) * layer.pixelWidth + (layer.pixelWidth / 2)) * 4
    assertEquals(0x11, pixels[center].toInt() and 0xFF)
    assertEquals(0x22, pixels[center + 1].toInt() and 0xFF)
    assertEquals(0x33, pixels[center + 2].toInt() and 0xFF)
    assertEquals(0xFF, pixels[center + 3].toInt() and 0xFF)
  }

  @Test
  fun flushTo_shapeOverlappingTextMask_routesToPositiveZIndexForegroundLayer() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val paint = PaintState(color = 0xFFFF0000.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.markTextCells(CellRect(2, 2, 6, 3))
      compositor.draw(CellRect(3, 2, 5, 3), Matrix2D.IDENTITY) { backend ->
        backend.drawRect(24f, 32f, 40f, 48f, paint)
      }
      compositor.flushTo(surface)
      assertFalse(compositor.hasBackgroundBackend)
      assertTrue(compositor.hasForegroundBackend)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(HybridLayerCompositor.FOREGROUND_LAYER_ID, layer.id)
    assertEquals(HybridLayerCompositor.FOREGROUND_Z_INDEX, layer.zIndex)
    assertTrue(layer.zIndex > 0)
  }

  @Test
  fun flushTo_shapeDisjointFromTextMask_remainsOnBackgroundLayer() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val paint = PaintState(color = 0xFF00AA00.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.markTextCells(CellRect(0, 0, 5, 1))
      compositor.draw(CellRect(0, 3, 6, 5), Matrix2D.IDENTITY) { backend ->
        backend.drawRect(0f, 48f, 48f, 80f, paint)
      }
      compositor.flushTo(surface)
      assertTrue(compositor.hasBackgroundBackend)
      assertFalse(compositor.hasForegroundBackend)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(HybridLayerCompositor.BACKGROUND_LAYER_ID, layer.id)
    assertEquals(HybridLayerCompositor.BACKGROUND_Z_INDEX, layer.zIndex)
  }

  @Test
  fun flushTo_shapeOverlappingForegroundMask_routesToForegroundLayer() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val red = PaintState(color = 0xFFFF0000.toInt())
    val blue = PaintState(color = 0xFF0000FF.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.markTextCells(CellRect(2, 2, 4, 3))
      // Badge overlaps text -> goes to FOREGROUND and marks foregroundMask [2..8, 2..4)
      compositor.draw(CellRect(2, 2, 8, 4), Matrix2D.IDENTITY) { backend ->
        backend.drawRect(16f, 32f, 64f, 64f, red)
      }
      // Icon overlaps badge at [6..8, 3..4) (disjoint from textMask!) -> must still go to
      // FOREGROUND
      compositor.draw(CellRect(6, 3, 8, 4), Matrix2D.IDENTITY) { backend ->
        backend.drawRect(48f, 48f, 64f, 64f, blue)
      }
      compositor.flushTo(surface)
      assertFalse(compositor.hasBackgroundBackend)
      assertTrue(compositor.hasForegroundBackend)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(HybridLayerCompositor.FOREGROUND_LAYER_ID, layer.id)
  }

  @Test
  fun flushTo_smallVectorDraw_cropsTightlyToCellAlignedBounds() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val paint = PaintState(color = 0xFF336699.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      // Draw strictly inside cells [4..6) x [2..4) = px [32..48) x [32..64), inset by 2px so AA
      // stays inside
      compositor.draw(CellRect(4, 2, 6, 4), Matrix2D.IDENTITY) { backend ->
        backend.drawRect(34f, 34f, 46f, 62f, paint)
      }
      compositor.flushTo(surface)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(CellRect(4, 2, 6, 4), layer.bounds)
    assertEquals(16, layer.pixelWidth)
    assertEquals(32, layer.pixelHeight)
    assertEquals(16 * 32 * 4, layer.pixelByteSize)
    assertTrue(layer.copyRgbaPixels().any { it.toInt() != 0 })
  }

  @Test
  fun flushTo_completelyClippedOutDraw_emitsZeroLayers() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val paint = PaintState(color = 0xFFFF0000.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.recordClip(
        RecordedClip.Rect(0f, 0f, 16f, 16f),
        Matrix2D.IDENTITY,
        isNonRect = false,
      )
      compositor.draw(CellRect(5, 5, 8, 7), Matrix2D.IDENTITY) { backend ->
        backend.drawRect(40f, 80f, 64f, 112f, paint)
      }
      compositor.flushTo(surface)
    }
    assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
  }

  @Test
  fun flushTo_identicalFrames_producesDeterministicContentHashAndStableIds() {
    val paint = PaintState(color = 0xFF4488CC.toInt())
    val encoder = KittyGraphicsEncoder()
    val surface1 = MutableTerminalSurface(metrics.columns, metrics.rows)
    val surface2 = MutableTerminalSurface(metrics.columns, metrics.rows)
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.draw(CellRect(1, 1, 4, 3), Matrix2D.IDENTITY) {
        it.drawRect(10f, 18f, 30f, 44f, paint)
      }
      compositor.flushTo(surface1)
      compositor.reset()
      compositor.draw(CellRect(1, 1, 4, 3), Matrix2D.IDENTITY) {
        it.drawRect(10f, 18f, 30f, 44f, paint)
      }
      compositor.flushTo(surface2)
    }
    val f1 = surface1.buildFrame().graphicsLayers
    val f2 = surface2.buildFrame().graphicsLayers
    assertEquals(1, f1.size)
    assertEquals(1, f2.size)
    assertEquals(f1.single().id, f2.single().id)
    assertEquals(f1.single().contentHash, f2.single().contentHash)
    val firstWire = encoder.encodeLayerDiff(f1)
    assertTrue(firstWire.isNotEmpty())
    val secondWire = encoder.encodeLayerDiff(f2)
    assertEquals("", secondWire)
  }

  @Test
  fun flushTo_calledTwiceWithoutDraws_isIdempotent() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val paint = PaintState(color = 0xFF00FF00.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.draw(CellRect(0, 0, 2, 2), Matrix2D.IDENTITY) {
        it.drawRect(2f, 2f, 14f, 30f, paint)
      }
      compositor.flushTo(surface)
      compositor.flushTo(surface)
    }
    assertEquals(1, surface.buildFrame().graphicsLayers.size)
  }

  @Test
  fun lazyForeground_allocatedAfterMidFrameClipAndTransform_replaysExactState() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val paint = PaintState(color = 0xFFFF00FF.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.save()
      val translated = Matrix2D.IDENTITY.translate(16f, 16f)
      compositor.setMatrix(translated)
      // Clip in translated space to [0..16, 0..16] => device [16..32, 16..32]
      compositor.recordClip(RecordedClip.Rect(0f, 0f, 16f, 16f), translated, isNonRect = false)
      compositor.markTextCells(CellRect(2, 1, 4, 2))
      // Lazily allocates FOREGROUND now; draws wide rect [0..48, 0..32] which must be clipped to
      // [16..32, 16..32]
      compositor.draw(CellRect(2, 1, 8, 3), translated) { it.drawRect(0f, 0f, 48f, 32f, paint) }
      compositor.restore(Matrix2D.IDENTITY)
      compositor.flushTo(surface)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(HybridLayerCompositor.FOREGROUND_LAYER_ID, layer.id)
    val pixels = layer.copyRgbaPixels()
    // Pixel at device (20, 20) must be opaque magenta
    val insideX = 20 - (layer.bounds.left * 8)
    val insideY = 20 - (layer.bounds.top * 16)
    val insideOff = (insideY * layer.pixelWidth + insideX) * 4
    assertEquals(0xFF, pixels[insideOff + 3].toInt() and 0xFF)
    // Pixel at device (40, 20) (outside clip) must be transparent if within crop bounds
    val outsideX = 40 - (layer.bounds.left * 8)
    if (outsideX in 0 until layer.pixelWidth) {
      val outsideOff = (insideY * layer.pixelWidth + outsideX) * 4
      assertEquals(0, pixels[outsideOff + 3].toInt() and 0xFF)
    }
  }

  @Test
  fun reset_afterFrameDraws_clearsPixelsMasksAndClipState() {
    val surface1 = MutableTerminalSurface(metrics.columns, metrics.rows)
    val surface2 = MutableTerminalSurface(metrics.columns, metrics.rows)
    val paint = PaintState(color = 0xFF00FFFF.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.markTextCells(CellRect(0, 0, 4, 2))
      compositor.recordClip(RecordedClip.Rect(0f, 0f, 8f, 8f), Matrix2D.IDENTITY, isNonRect = true)
      compositor.draw(CellRect(0, 0, 4, 2), Matrix2D.IDENTITY) {
        it.drawRect(0f, 0f, 8f, 8f, paint)
      }
      compositor.flushTo(surface1)
      assertTrue(compositor.hasNonRectClip)

      compositor.reset()
      assertFalse(compositor.hasNonRectClip)
      assertFalse(compositor.overlapsText(CellRect(0, 0, 4, 2)))
      assertFalse(compositor.overlapsForeground(CellRect(0, 0, 4, 2)))
      compositor.flushTo(surface2)
    }
    assertEquals(1, surface1.buildFrame().graphicsLayers.size)
    assertTrue(surface2.buildFrame().graphicsLayers.isEmpty())
  }

  @Test
  fun close_invokedTwice_isIdempotentAndRejectsSubsequentDraws() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val compositor = HybridLayerCompositor(metrics)
    compositor.close()
    compositor.close()
    assertTrue(compositor.isClosed)
    assertFailsWith<IllegalStateException> {
      compositor.draw(CellRect(0, 0, 2, 2), Matrix2D.IDENTITY) {}
    }
    assertFailsWith<IllegalStateException> { compositor.flushTo(surface) }
    assertFailsWith<IllegalStateException> { compositor.reset() }
  }
}
