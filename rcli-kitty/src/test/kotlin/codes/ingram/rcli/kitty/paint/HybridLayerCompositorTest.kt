package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.operations.ClipPath
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.kitty.protocol.KittyGraphicsEncoder
import codes.ingram.rcli.kitty.raster.FloatRect
import codes.ingram.rcli.kitty.raster.drawArc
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

  @Test
  fun recordClip_pathMutatedBeforeLazyAllocation_replaysSnapshotIdenticallyToEager() {
    val paint = PaintState(color = 0xFFFF0000.toInt())
    val smallClip = rectPathData(0f, 0f, 40f, 40f)
    val largePath = rectPathData(0f, 0f, 160f, 160f)

    val lazySurface = MutableTerminalSurface(metrics.columns, metrics.rows)
    HybridLayerCompositor(metrics).use { lazy ->
      assertTrue(lazy.paths.put(1, smallClip))
      lazy.recordClip(RecordedClip.Path(1, ClipPath.INTERSECT), Matrix2D.IDENTITY, isNonRect = true)
      assertTrue(lazy.paths.put(1, largePath))
      lazy.draw(CellRect(0, 0, 20, 10), Matrix2D.IDENTITY) {
        it.drawRect(0f, 0f, 160f, 160f, paint)
      }
      lazy.flushTo(lazySurface)
    }

    val eagerSurface = MutableTerminalSurface(metrics.columns, metrics.rows)
    HybridLayerCompositor(metrics).use { eager ->
      eager.draw(CellRect(19, 9, 20, 10), Matrix2D.IDENTITY) {
        it.drawRect(152f, 144f, 160f, 160f, PaintState(color = 0xFF0000FF.toInt()))
      }
      assertTrue(eager.paths.put(1, smallClip))
      eager.recordClip(
        RecordedClip.Path(1, ClipPath.INTERSECT),
        Matrix2D.IDENTITY,
        isNonRect = true,
      )
      assertTrue(eager.paths.put(1, largePath))
      eager.draw(CellRect(0, 0, 20, 10), Matrix2D.IDENTITY) {
        it.drawRect(0f, 0f, 160f, 160f, paint)
      }
      eager.flushTo(eagerSurface)
    }

    val lazyLayer = lazySurface.buildFrame().graphicsLayers.single()
    val eagerLayer = eagerSurface.buildFrame().graphicsLayers.single()
    assertEquals(0xFF, alphaAtDevicePx(lazyLayer, 20, 20))
    assertEquals(0xFF, alphaAtDevicePx(eagerLayer, 20, 20))
    assertEquals(0, alphaAtDevicePx(lazyLayer, 100, 100))
    assertEquals(0, alphaAtDevicePx(eagerLayer, 100, 100))
  }

  @Test
  fun draw_noOpOverTextMask_doesNotPolluteForegroundMaskOrAllocateBackend() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val paint = PaintState(color = 0xFFFF0000.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.markTextCells(CellRect(0, 0, 4, 1))
      compositor.draw(CellRect(0, 0, 4, 1), Matrix2D.IDENTITY) { backend ->
        backend.drawArc(FloatRect(0f, 0f, 32f, 16f), 0f, 0f, false, paint)
      }
      assertFalse(compositor.hasForegroundBackend)
      assertFalse(compositor.overlapsForeground(CellRect(0, 0, 4, 1)))

      // Real foreground draw at [0..2, 0..1), followed by no-op over text at [10..14, 5..6)
      compositor.draw(CellRect(0, 0, 2, 1), Matrix2D.IDENTITY) { backend ->
        backend.drawRect(0f, 0f, 16f, 16f, paint)
      }
      compositor.markTextCells(CellRect(10, 5, 14, 6))
      compositor.draw(CellRect(10, 5, 14, 6), Matrix2D.IDENTITY) { backend ->
        backend.drawArc(FloatRect(80f, 80f, 112f, 96f), 0f, 0f, false, paint)
      }
      assertTrue(compositor.overlapsForeground(CellRect(0, 0, 2, 1)))
      assertFalse(compositor.overlapsForeground(CellRect(10, 5, 14, 6)))
      compositor.flushTo(surface)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(HybridLayerCompositor.FOREGROUND_LAYER_ID, layer.id)
  }

  @Test
  fun endGraphicsLayer_translatedOverNativeText_routesToForegroundAndMarksTranslatedMask() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val red = PaintState(color = 0xFFFF0000.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.markTextCells(CellRect(10, 0, 16, 1))
      compositor.startGraphicsLayer(48, 16, Matrix2D.IDENTITY)
      compositor.setGraphicsLayer(mapOf(GraphicsLayerModifierOperation.TRANSLATION_X to 80f))
      compositor.draw(CellRect(0, 0, 6, 1), Matrix2D.IDENTITY) {
        it.drawRect(0f, 0f, 48f, 16f, red)
      }
      compositor.endGraphicsLayer(Matrix2D.IDENTITY)

      assertFalse(compositor.hasBackgroundBackend)
      assertTrue(compositor.hasForegroundBackend)
      assertTrue(compositor.overlapsForeground(CellRect(10, 0, 16, 1)))
      assertFalse(compositor.overlapsForeground(CellRect(0, 0, 6, 1)))
      compositor.flushTo(surface)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(HybridLayerCompositor.FOREGROUND_LAYER_ID, layer.id)
    assertEquals(HybridLayerCompositor.FOREGROUND_Z_INDEX, layer.zIndex)
    assertEquals(0xFF, alphaAtDevicePx(layer, 100, 8))
  }

  @Test
  fun endGraphicsLayer_blurredIntoNativeText_routesToForeground() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val red = PaintState(color = 0xFFFF0000.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      // Text at cols 7..9 (px 56..72); layer is [0..40, 0..16) but blurX=8 extends +25px to x=65.
      compositor.markTextCells(CellRect(7, 0, 9, 1))
      compositor.startGraphicsLayer(40, 16, Matrix2D.IDENTITY)
      compositor.setGraphicsLayer(
        mapOf(
          GraphicsLayerModifierOperation.HAS_BLUR to true,
          GraphicsLayerModifierOperation.BLUR_RADIUS_X to 8f,
          GraphicsLayerModifierOperation.BLUR_RADIUS_Y to 0f,
        ),
      )
      compositor.draw(CellRect(0, 0, 5, 1), Matrix2D.IDENTITY) {
        it.drawRect(0f, 0f, 40f, 16f, red)
      }
      compositor.endGraphicsLayer(Matrix2D.IDENTITY)

      assertFalse(compositor.hasBackgroundBackend)
      assertTrue(compositor.hasForegroundBackend)
      compositor.flushTo(surface)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(HybridLayerCompositor.FOREGROUND_LAYER_ID, layer.id)
    assertEquals(HybridLayerCompositor.FOREGROUND_Z_INDEX, layer.zIndex)
  }

  @Test
  fun endGraphicsLayer_untranslatedDisjointFromText_remainsOnBackground() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val green = PaintState(color = 0xFF00AA00.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.markTextCells(CellRect(10, 0, 16, 1))
      compositor.startGraphicsLayer(48, 16, Matrix2D.IDENTITY)
      compositor.draw(CellRect(0, 0, 6, 1), Matrix2D.IDENTITY) {
        it.drawRect(0f, 0f, 48f, 16f, green)
      }
      compositor.endGraphicsLayer(Matrix2D.IDENTITY)

      assertTrue(compositor.hasBackgroundBackend)
      assertFalse(compositor.hasForegroundBackend)
      assertFalse(compositor.overlapsForeground(CellRect(0, 0, 6, 1)))
      compositor.flushTo(surface)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(HybridLayerCompositor.BACKGROUND_LAYER_ID, layer.id)
    assertEquals(HybridLayerCompositor.BACKGROUND_Z_INDEX, layer.zIndex)
  }

  @Test
  fun endGraphicsLayer_nestedLayersWithParentTransform_compositesOntoCorrectPlane() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val blue = PaintState(color = 0xFF0000FF.toInt())
    val outerMatrix = Matrix2D.IDENTITY.translate(64f, 32f)
    val innerMatrix = Matrix2D.IDENTITY.translate(8f, 8f)
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.markTextCells(CellRect(8, 2, 12, 4))
      compositor.startGraphicsLayer(48, 32, outerMatrix)
      compositor.startGraphicsLayer(32, 16, innerMatrix)
      compositor.draw(CellRect(0, 0, 4, 1), Matrix2D.IDENTITY) {
        it.drawRect(0f, 0f, 32f, 16f, blue)
      }
      compositor.endGraphicsLayer(outerMatrix)
      compositor.endGraphicsLayer(Matrix2D.IDENTITY)
      compositor.flushTo(surface)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(HybridLayerCompositor.FOREGROUND_LAYER_ID, layer.id)
    assertEquals(0xFF, alphaAtDevicePx(layer, 80, 44))
  }

  @Test
  fun draw_transparentAndClippedOutOverText_doesNotAllocateForegroundOrPolluteMask() {
    val transparent = PaintState(color = 0x00FF0000)
    val red = PaintState(color = 0xFFFF0000.toInt())

    // Transparent draw over text on fresh compositor
    HybridLayerCompositor(metrics).use { compositor ->
      val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
      compositor.markTextCells(CellRect(0, 0, 4, 1))
      compositor.draw(CellRect(0, 0, 4, 1), Matrix2D.IDENTITY) {
        it.drawRect(0f, 0f, 32f, 16f, transparent)
      }
      assertFalse(compositor.hasForegroundBackend)
      assertFalse(compositor.overlapsForeground(CellRect(0, 0, 4, 1)))
      compositor.flushTo(surface)
      assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
    }

    // Clipped-out draw over text on fresh and already-allocated foreground backends
    HybridLayerCompositor(metrics).use { compositor ->
      val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
      compositor.recordClip(RecordedClip.Rect(0f, 0f, 16f, 16f), Matrix2D.IDENTITY, false)
      compositor.markTextCells(CellRect(10, 5, 14, 7))
      compositor.draw(CellRect(10, 5, 14, 7), Matrix2D.IDENTITY) {
        it.drawRect(80f, 80f, 112f, 112f, red)
      }
      assertFalse(compositor.hasForegroundBackend)
      assertFalse(compositor.overlapsForeground(CellRect(10, 5, 14, 7)))

      // Now allocate foreground at (0, 0) inside clip, then attempt clipped-out draw at (10..14)
      compositor.markTextCells(CellRect(0, 0, 1, 1))
      compositor.draw(CellRect(0, 0, 1, 1), Matrix2D.IDENTITY) { it.drawRect(0f, 0f, 8f, 16f, red) }
      assertTrue(compositor.hasForegroundBackend)
      assertTrue(compositor.overlapsForeground(CellRect(0, 0, 1, 1)))
      compositor.draw(CellRect(10, 5, 14, 7), Matrix2D.IDENTITY) {
        it.drawRect(80f, 80f, 112f, 112f, red)
      }
      assertFalse(compositor.overlapsForeground(CellRect(10, 5, 14, 7)))
      compositor.flushTo(surface)
      assertEquals(1, surface.buildFrame().graphicsLayers.size)
    }
  }

  @Test
  fun draw_noOpOverlappingExistingForegroundCorner_doesNotPolluteAdjacentEmptyCells() {
    val red = PaintState(color = 0xFFFF0000.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.markTextCells(CellRect(0, 0, 1, 1))
      compositor.draw(CellRect(0, 0, 1, 1), Matrix2D.IDENTITY) { it.drawRect(0f, 0f, 8f, 16f, red) }
      assertTrue(compositor.overlapsForeground(CellRect(0, 0, 1, 1)))

      // No-op draw whose cellBounds overlaps (0, 0) in one corner must not pollute empty cells.
      compositor.draw(CellRect(0, 0, 10, 5), Matrix2D.IDENTITY) {
        it.drawArc(FloatRect(0f, 0f, 80f, 80f), 0f, 0f, false, red)
      }
      assertTrue(compositor.overlapsForeground(CellRect(0, 0, 1, 1)))
      assertFalse(compositor.overlapsForeground(CellRect(1, 0, 2, 1)))
      assertFalse(compositor.overlapsForeground(CellRect(5, 3, 6, 4)))

      // Real draw strictly inside existing dirtyBounds still marks only the newly painted cell.
      compositor.draw(CellRect(8, 4, 9, 5), Matrix2D.IDENTITY, forcePlane = LayerPlane.FOREGROUND) {
        it.drawRect(64f, 64f, 72f, 80f, red)
      }
      compositor.draw(CellRect(4, 2, 5, 3), Matrix2D.IDENTITY, forcePlane = LayerPlane.FOREGROUND) {
        it.drawRect(32f, 32f, 40f, 48f, red)
      }
      assertTrue(compositor.overlapsForeground(CellRect(4, 2, 5, 3)))
      assertFalse(compositor.overlapsForeground(CellRect(3, 2, 4, 3)))
    }
  }

  @Test
  fun endGraphicsLayer_clippedByRootRectOrDifferencePath_respectsClipAndSelectsTruePlane() {
    val red = PaintState(color = 0xFFFF0000.toInt())

    // Clipped completely out by root clipRect
    HybridLayerCompositor(metrics).use { compositor ->
      val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
      compositor.recordClip(RecordedClip.Rect(0f, 0f, 16f, 16f), Matrix2D.IDENTITY, false)
      compositor.markTextCells(CellRect(10, 0, 16, 1))
      compositor.startGraphicsLayer(48, 16, Matrix2D.IDENTITY)
      compositor.setGraphicsLayer(mapOf(GraphicsLayerModifierOperation.TRANSLATION_X to 80f))
      compositor.draw(CellRect(0, 0, 6, 1), Matrix2D.IDENTITY) {
        it.drawRect(0f, 0f, 48f, 16f, red)
      }
      compositor.endGraphicsLayer(Matrix2D.IDENTITY)
      assertFalse(compositor.hasForegroundBackend)
      assertFalse(compositor.overlapsForeground(CellRect(10, 0, 16, 1)))
      compositor.flushTo(surface)
      assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
    }

    // Clipped away from adjacent text at col 4..8 and 10..16 -> must route to BACKGROUND
    HybridLayerCompositor(metrics).use { compositor ->
      val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
      compositor.recordClip(RecordedClip.Rect(0f, 0f, 32f, 16f), Matrix2D.IDENTITY, false)
      compositor.markTextCells(CellRect(4, 0, 8, 1))
      compositor.markTextCells(CellRect(10, 0, 16, 1))
      compositor.startGraphicsLayer(128, 16, Matrix2D.IDENTITY)
      compositor.draw(CellRect(0, 0, 16, 1), Matrix2D.IDENTITY) {
        it.drawRect(0f, 0f, 128f, 16f, red)
      }
      compositor.endGraphicsLayer(Matrix2D.IDENTITY)
      assertTrue(compositor.hasBackgroundBackend)
      assertFalse(compositor.hasForegroundBackend)
      assertFalse(compositor.overlapsForeground(CellRect(10, 0, 16, 1)))
      compositor.flushTo(surface)
      val layer = surface.buildFrame().graphicsLayers.single()
      assertEquals(HybridLayerCompositor.BACKGROUND_LAYER_ID, layer.id)
      assertEquals(0xFF, alphaAtDevicePx(layer, 16, 8))
    }

    // Clipped completely out by root clipPath(DIFFERENCE) punching out [80..128, 0..16)
    HybridLayerCompositor(metrics).use { compositor ->
      val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
      assertTrue(compositor.paths.put(7, rectPathData(80f, 0f, 128f, 16f)))
      compositor.recordClip(RecordedClip.Path(7, ClipPath.DIFFERENCE), Matrix2D.IDENTITY, true)
      compositor.markTextCells(CellRect(10, 0, 16, 1))
      compositor.startGraphicsLayer(48, 16, Matrix2D.IDENTITY)
      compositor.setGraphicsLayer(mapOf(GraphicsLayerModifierOperation.TRANSLATION_X to 80f))
      compositor.draw(CellRect(0, 0, 6, 1), Matrix2D.IDENTITY) {
        it.drawRect(0f, 0f, 48f, 16f, red)
      }
      compositor.endGraphicsLayer(Matrix2D.IDENTITY)
      assertFalse(compositor.hasForegroundBackend)
      assertFalse(compositor.overlapsForeground(CellRect(10, 0, 16, 1)))
      compositor.flushTo(surface)
      assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
    }
  }

  @Test
  fun endGraphicsLayer_zeroScaleOverText_doesNotAllocateForegroundOrPolluteMask() {
    val red = PaintState(color = 0xFFFF0000.toInt())
    for (attrs in
      listOf(
        mapOf(
          GraphicsLayerModifierOperation.SCALE_X to 0f,
          GraphicsLayerModifierOperation.SCALE_Y to 1f,
        ),
        mapOf(
          GraphicsLayerModifierOperation.SCALE_X to 1f,
          GraphicsLayerModifierOperation.SCALE_Y to 0f,
        ),
      )) {
      HybridLayerCompositor(metrics).use { compositor ->
        val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
        compositor.markTextCells(CellRect(0, 0, 6, 2))
        compositor.startGraphicsLayer(48, 32, Matrix2D.IDENTITY)
        compositor.setGraphicsLayer(attrs)
        compositor.draw(CellRect(0, 0, 6, 2), Matrix2D.IDENTITY) {
          it.drawRect(0f, 0f, 48f, 32f, red)
        }
        compositor.endGraphicsLayer(Matrix2D.IDENTITY)
        assertFalse(compositor.hasForegroundBackend)
        assertFalse(compositor.overlapsForeground(CellRect(0, 0, 6, 2)))
        compositor.flushTo(surface)
        assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
      }
    }
  }

  @Test
  fun recordClip_withMatrixWithoutPriorSetMatrix_matchesBetweenEagerAndLazyBackends() {
    val red = PaintState(color = 0xFFFF0000.toInt())
    val translated = Matrix2D.IDENTITY.translate(32f, 32f)

    val lazySurface = MutableTerminalSurface(metrics.columns, metrics.rows)
    HybridLayerCompositor(metrics).use { lazy ->
      lazy.recordClip(RecordedClip.Rect(0f, 0f, 16f, 16f), translated, isNonRect = false)
      lazy.draw(CellRect(0, 0, 20, 10), Matrix2D.IDENTITY) {
        it.setMatrix(Matrix2D.IDENTITY)
        it.drawRect(0f, 0f, 160f, 160f, red)
      }
      lazy.flushTo(lazySurface)
    }

    val eagerSurface = MutableTerminalSurface(metrics.columns, metrics.rows)
    HybridLayerCompositor(metrics).use { eager ->
      eager.draw(CellRect(19, 9, 20, 10), Matrix2D.IDENTITY) {
        it.drawRect(152f, 144f, 160f, 160f, PaintState(color = 0xFF0000FF.toInt()))
      }
      eager.recordClip(RecordedClip.Rect(0f, 0f, 16f, 16f), translated, isNonRect = false)
      eager.draw(CellRect(0, 0, 20, 10), Matrix2D.IDENTITY) {
        it.setMatrix(Matrix2D.IDENTITY)
        it.drawRect(0f, 0f, 160f, 160f, red)
      }
      eager.flushTo(eagerSurface)
    }

    val lazyLayer = lazySurface.buildFrame().graphicsLayers.single()
    val eagerLayer = eagerSurface.buildFrame().graphicsLayers.single()
    assertEquals(0xFF, alphaAtDevicePx(lazyLayer, 40, 40))
    assertEquals(0xFF, alphaAtDevicePx(eagerLayer, 40, 40))
    assertEquals(0, alphaAtDevicePx(lazyLayer, 8, 8))
    assertEquals(0, alphaAtDevicePx(eagerLayer, 8, 8))
  }

  private fun alphaAtDevicePx(layer: GraphicsLayer, devX: Int, devY: Int): Int =
    alphaAtDevicePx(layer, metrics, devX, devY)
}

class HybridLayerCompositorRegressionTest {
  private val metrics =
    TerminalMetrics(columns = 20, rows = 10, cellPixelWidth = 8f, cellPixelHeight = 16f)

  @Test
  fun recordClip_drawWithoutSetMatrix_preservesCurrentMatrixOnEagerAndOffscreen() {
    val m1 = Matrix2D.IDENTITY.translate(16f, 0f)
    val m2 = Matrix2D.IDENTITY.translate(64f, 0f)

    // Eager root backend: recordClip(m2) must not clobber draw(m1); positive control with m2 hits.
    assertEquals(0, runEagerClipDrawAlpha(metrics, m1, m2, drawMatrix = m1))
    assertEquals(0xFF, runEagerClipDrawAlpha(metrics, m1, m2, drawMatrix = m2))

    // Offscreen layer: recordClip(m2) must not clobber draw(m1); positive control with m2 hits.
    assertEquals(0, runOffscreenClipDrawAlpha(metrics, m1, m2, drawMatrix = m1))
    assertEquals(0xFF, runOffscreenClipDrawAlpha(metrics, m1, m2, drawMatrix = m2))
  }

  @Test
  fun draw_foregroundPixelsSpillingOutsideCellBounds_marksSpilledCellsInForegroundMask() {
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val red = PaintState(color = 0xFFFF0000.toInt())
    val blue = PaintState(color = 0xFF0000FF.toInt())
    HybridLayerCompositor(metrics).use { compositor ->
      compositor.markTextCells(CellRect(2, 2, 3, 3))
      // Caller declares cellBounds (2, 2, 3, 3) but pixels spill into adjacent cell (3, 2).
      compositor.draw(CellRect(2, 2, 3, 3), Matrix2D.IDENTITY) {
        it.drawRect(16f, 32f, 32f, 48f, red)
      }
      assertTrue(compositor.overlapsForeground(CellRect(2, 2, 3, 3)))
      assertTrue(compositor.overlapsForeground(CellRect(3, 2, 4, 3)))
      assertFalse(compositor.overlapsForeground(CellRect(4, 2, 5, 3)))

      // Subsequent draw at spilled cell (3, 2) must route to FOREGROUND to preserve painter's order
      compositor.draw(CellRect(3, 2, 4, 3), Matrix2D.IDENTITY) {
        it.drawRect(24f, 32f, 32f, 48f, blue)
      }
      assertFalse(compositor.hasBackgroundBackend)
      assertTrue(compositor.hasForegroundBackend)
      compositor.flushTo(surface)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(HybridLayerCompositor.FOREGROUND_LAYER_ID, layer.id)
    assertEquals(0xFF, alphaAtDevicePx(layer, metrics, 28, 40))
    val lx = 28 - layer.bounds.left * metrics.cellPixelWidth.toInt()
    val ly = 40 - layer.bounds.top * metrics.cellPixelHeight.toInt()
    val pixels = layer.copyRgbaPixels()
    val off = (ly * layer.pixelWidth + lx) * 4
    assertEquals(0x00, pixels[off].toInt() and 0xFF)
    assertEquals(0x00, pixels[off + 1].toInt() and 0xFF)
    assertEquals(0xFF, pixels[off + 2].toInt() and 0xFF)
  }

  @Test
  fun flushTo_fractionalMetricsRightmostPixelColumn_doesNotCropOutEdgePixel() {
    val fractional =
      TerminalMetrics(columns = 15, rows = 9, cellPixelWidth = 10.7f, cellPixelHeight = 19.2f)
    val red = PaintState(color = 0xFFFF0000.toInt())
    val surface = MutableTerminalSurface(fractional.columns, fractional.rows)
    HybridLayerCompositor(fractional).use { compositor ->
      assertEquals(161, compositor.surfaceWidth)
      compositor.draw(CellRect(14, 0, 15, 1), Matrix2D.IDENTITY) {
        it.drawRect(160f, 0f, 161f, 16f, red)
      }
      compositor.flushTo(surface)
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertEquals(CellRect(14, 0, 15, 1), layer.bounds)
    assertEquals(12, layer.pixelWidth)
    val pixels = layer.copyRgbaPixels()
    val rightEdgeOff = (8 * layer.pixelWidth + (layer.pixelWidth - 1)) * 4
    assertEquals(0xFF, pixels[rightEdgeOff].toInt() and 0xFF)
    assertEquals(0x00, pixels[rightEdgeOff + 1].toInt() and 0xFF)
    assertEquals(0x00, pixels[rightEdgeOff + 2].toInt() and 0xFF)
    assertEquals(0xFF, pixels[rightEdgeOff + 3].toInt() and 0xFF)
    // Negative control: unpainted pixel at the left side of the same cell crop remains transparent,
    // and drawing strictly beyond surfaceWidth emits zero layers.
    val leftEdgeOff = (8 * layer.pixelWidth) * 4
    assertEquals(0, pixels[leftEdgeOff + 3].toInt() and 0xFF)

    val outOfBoundsSurface = MutableTerminalSurface(fractional.columns, fractional.rows)
    HybridLayerCompositor(fractional).use { compositor ->
      compositor.draw(CellRect(14, 0, 15, 1), Matrix2D.IDENTITY) {
        it.drawRect(161f, 0f, 165f, 16f, red)
      }
      compositor.flushTo(outOfBoundsSurface)
    }
    assertTrue(outOfBoundsSurface.buildFrame().graphicsLayers.isEmpty())
  }

  @Test
  fun draw_fractionalMetricsCellBoundaryPixel_marksForegroundMaskMatchingPxToCol() {
    val fractional =
      TerminalMetrics(columns = 20, rows = 10, cellPixelWidth = 8.4f, cellPixelHeight = 16.3f)
    assertEquals(2, fractional.pxToCol(25f))
    val red = PaintState(color = 0xFFFF0000.toInt())
    val blue = PaintState(color = 0xFF0000FF.toInt())
    HybridLayerCompositor(fractional).use { compositor ->
      compositor.markTextCells(CellRect(3, 0, 4, 1))
      compositor.draw(CellRect(2, 0, 4, 1), Matrix2D.IDENTITY) {
        it.drawRect(25f, 0f, 26f, 16f, red)
      }
      assertTrue(compositor.overlapsForeground(CellRect(2, 0, 3, 1)))
      assertTrue(compositor.overlapsForeground(CellRect(3, 0, 4, 1)))
      // Negative controls: adjacent empty cells remain unmarked.
      assertFalse(compositor.overlapsForeground(CellRect(1, 0, 2, 1)))
      assertFalse(compositor.overlapsForeground(CellRect(4, 0, 5, 1)))

      // Subsequent draw in cell col=2 must route to FOREGROUND to preserve painter's order.
      compositor.draw(CellRect(2, 0, 3, 1), Matrix2D.IDENTITY) {
        it.drawRect(20f, 0f, 26f, 16f, blue)
      }
      assertFalse(compositor.hasBackgroundBackend)
      assertTrue(compositor.hasForegroundBackend)
    }
  }
}

private fun runEagerClipDrawAlpha(
  metrics: TerminalMetrics,
  m1: Matrix2D,
  m2: Matrix2D,
  drawMatrix: Matrix2D,
): Int {
  val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
  HybridLayerCompositor(metrics).use { eager ->
    eager.draw(CellRect(19, 9, 20, 10), Matrix2D.IDENTITY) {
      it.drawRect(152f, 144f, 160f, 160f, PaintState(color = 0xFF0000FF.toInt()))
    }
    eager.setMatrix(m1)
    eager.recordClip(RecordedClip.Rect(0f, 0f, 32f, 32f), m2, isNonRect = false)
    eager.draw(CellRect(0, 0, 20, 10), drawMatrix) {
      it.drawRect(0f, 0f, 16f, 16f, PaintState(color = 0xFFFF0000.toInt()))
    }
    eager.flushTo(surface)
  }
  return alphaAtDevicePx(surface.buildFrame().graphicsLayers.single(), metrics, 72, 8)
}

private fun runOffscreenClipDrawAlpha(
  metrics: TerminalMetrics,
  m1: Matrix2D,
  m2: Matrix2D,
  drawMatrix: Matrix2D,
): Int {
  val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
  HybridLayerCompositor(metrics).use { compositor ->
    compositor.startGraphicsLayer(128, 32, Matrix2D.IDENTITY)
    compositor.setMatrix(m1)
    compositor.recordClip(RecordedClip.Rect(0f, 0f, 32f, 32f), m2, isNonRect = false)
    compositor.draw(CellRect(0, 0, 16, 2), drawMatrix) {
      it.drawRect(0f, 0f, 16f, 16f, PaintState(color = 0xFFFF0000.toInt()))
    }
    compositor.endGraphicsLayer(Matrix2D.IDENTITY)
    compositor.flushTo(surface)
  }
  val layer = surface.buildFrame().graphicsLayers.singleOrNull() ?: return 0
  return alphaAtDevicePx(layer, metrics, 72, 8)
}

private fun alphaAtDevicePx(
  layer: GraphicsLayer,
  metrics: TerminalMetrics,
  devX: Int,
  devY: Int,
): Int {
  val lx = devX - layer.bounds.left * metrics.cellPixelWidth.toInt()
  val ly = devY - layer.bounds.top * metrics.cellPixelHeight.toInt()
  if (lx !in 0 until layer.pixelWidth || ly !in 0 until layer.pixelHeight) return 0
  val pixels = layer.copyRgbaPixels()
  return pixels[(ly * layer.pixelWidth + lx) * 4 + 3].toInt() and 0xFF
}

private fun rectPathData(l: Float, t: Float, r: Float, b: Float): FloatArray =
  floatArrayOf(
    Utils.asNan(PathData.MOVE),
    l,
    t,
    Utils.asNan(PathData.LINE),
    l,
    t,
    r,
    t,
    Utils.asNan(PathData.LINE),
    r,
    t,
    r,
    b,
    Utils.asNan(PathData.LINE),
    r,
    b,
    l,
    b,
    Utils.asNan(PathData.CLOSE),
    Utils.asNan(PathData.DONE),
  )
