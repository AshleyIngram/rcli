package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.ClipPath
import androidx.compose.remote.core.operations.DrawMesh2D
import androidx.compose.remote.core.operations.DrawRect
import androidx.compose.remote.core.operations.DrawText
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.PaintData
import androidx.compose.remote.core.operations.PathCombine
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TextScale
import java.io.ByteArrayInputStream
import java.util.HashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KittyHybridPaintContextTest {
  private val metrics =
    TerminalMetrics(columns = 30, rows = 15, cellPixelWidth = 8f, cellPixelHeight = 16f)

  @Test
  fun drawTextRun_largeAxisAlignedFont_emitsNativeOsc66ScaledCellsAndZeroLayers() {
    val ctx = TerminalRemoteContext().apply { loadText(1, "Hi") }
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { paintCtx ->
      paintCtx.applyPaint(
        PaintBundle().apply {
          setColor(0xFFFFFFFF.toInt())
          setTextSize(32f) // 2x of 16px cell height
        },
      )
      paintCtx.drawTextRun(1, 0, -1, 0, -1, 0f, 32f, false)
      paintCtx.endFrame()
      assertFalse(paintCtx.compositor.hasBackgroundBackend)
      assertFalse(paintCtx.compositor.hasForegroundBackend)
    }
    val frame = surface.buildFrame()
    assertTrue(frame.graphicsLayers.isEmpty())
    assertEquals("H", frame.grid[0, 0].grapheme)
    assertEquals(TextScale(2f), frame.grid[0, 0].textScale)
    assertEquals(TerminalColor.Default, frame.grid[0, 0].bg)
    assertEquals("i", frame.grid[2, 0].grapheme)
    assertEquals(TextScale(2f), frame.grid[2, 0].textScale)
  }

  @Test
  fun drawTextRun_fractionalFontSize_quantizesFractionalScaleAndRespectsFlag() {
    val ctx = TerminalRemoteContext().apply { loadText(1, "A") }
    val surfaceFrac = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surfaceFrac, allowFractionalTextSizing = true).use { pc ->
      pc.applyPaint(
        PaintBundle().apply {
          setColor(0xFFFFFFFF.toInt())
          setTextSize(24f) // 1.5x -> s=2, n=3, d=4
        },
      )
      pc.drawTextRun(1, 0, -1, 0, -1, 0f, 32f, false)
      pc.endFrame()
    }
    assertEquals(1.5f, surfaceFrac.buildFrame().grid[0, 0].textScale.factor, 0.01f)

    val surfaceInt = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surfaceInt, allowFractionalTextSizing = false).use { pc ->
      pc.applyPaint(
        PaintBundle().apply {
          setColor(0xFFFFFFFF.toInt())
          setTextSize(24f) // rounds to integer 2x when fractional disabled
        },
      )
      pc.drawTextRun(1, 0, -1, 0, -1, 0f, 32f, false)
      pc.endFrame()
    }
    assertEquals(2f, surfaceInt.buildFrame().grid[0, 0].textScale.factor, 0.01f)
  }

  @Test
  fun drawTextRun_variableTextSizingDisabledOrOversized_handlesScalingAndFallback() {
    val ctx = TerminalRemoteContext().apply { loadText(1, "X") }
    val surfaceDisabled = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surfaceDisabled, variableTextSizing = false).use { pc ->
      pc.applyPaint(
        PaintBundle().apply {
          setColor(0xFFFFFFFF.toInt())
          setTextSize(48f)
        },
      )
      pc.drawTextRun(1, 0, -1, 0, -1, 0f, 16f, false)
      pc.endFrame()
    }
    assertEquals(TextScale.NORMAL, surfaceDisabled.buildFrame().grid[0, 0].textScale)
    assertTrue(surfaceDisabled.buildFrame().graphicsLayers.isEmpty())

    // Oversized > 7.5x (16px * 8 = 128px) must fall back to Skiko
    val surfaceHuge = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surfaceHuge, variableTextSizing = true).use { pc ->
      pc.applyPaint(
        PaintBundle().apply {
          setColor(0xFFFFFFFF.toInt())
          setTextSize(128f)
        },
      )
      pc.drawTextRun(1, 0, -1, 0, -1, 8f, 140f, false)
      pc.endFrame()
    }
    val hugeFrame = surfaceHuge.buildFrame()
    assertEquals(" ", hugeFrame.grid[1, 0].grapheme)
    assertEquals(1, hugeFrame.graphicsLayers.size)
  }

  @Test
  fun drawTextRun_edgeClippedScaledText_fallsBackToSkikoLayer() {
    val ctx = TerminalRemoteContext().apply { loadText(1, "BIG") }
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      pc.applyPaint(
        PaintBundle().apply {
          setColor(0xFFFFFFFF.toInt())
          setTextSize(32f) // 2x span -> 2 rows tall (rows 0..2), 6 cols wide
        },
      )
      // Clip to only 1 row tall (0..16px) so 2x scaled text cannot fit cleanly in native cells
      pc.clipRect(0f, 0f, 80f, 16f)
      pc.drawTextRun(1, 0, -1, 0, -1, 0f, 32f, false)
      pc.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals(" ", frame.grid[0, 0].grapheme)
    assertEquals(1, frame.graphicsLayers.size)
  }

  @Test
  fun drawTextRun_rotatedOrSkewedOrScaledMatrix_fallsBackToSkikoLayer() {
    val ctx = TerminalRemoteContext().apply { loadText(1, "Tilt") }
    for (transform in listOf("rotate", "skew", "scale")) {
      val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
      KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
        pc.applyPaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
        when (transform) {
          "rotate" -> pc.matrixRotate(15f, 40f, 40f)
          "skew" -> pc.matrixSkew(0.3f, 0f)
          "scale" -> pc.scale(1.5f, 1.5f)
        }
        pc.drawTextRun(1, 0, -1, 0, -1, 16f, 48f, false)
        pc.endFrame()
      }
      val frame = surface.buildFrame()
      assertEquals(1, frame.graphicsLayers.size, "Expected Skiko fallback for $transform")
    }
  }

  @Test
  fun drawTextRun_gradientStrokeOrCustomFont_fallsBackToSkikoLayer() {
    val ctx =
      TerminalRemoteContext().apply {
        loadText(1, "Styled")
        loadFont(99, byteArrayOf(0, 1, 2, 3))
      }
    val cases =
      listOf(
        PaintBundle().apply {
          setLinearGradient(
            intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
            0,
            null,
            0f,
            0f,
            60f,
            0f,
            0,
          )
        },
        PaintBundle().apply {
          setColor(0xFFFFFFFF.toInt())
          setStyle(PaintBundle.STYLE_STROKE)
          setStrokeWidth(2f)
        },
        PaintBundle().apply {
          setColor(0xFFFFFFFF.toInt())
          setTextStyle(99, 400, false, true)
        },
      )
    for (bundle in cases) {
      val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
      KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
        pc.applyPaint(bundle)
        pc.drawTextRun(1, 0, -1, 0, -1, 8f, 32f, false)
        pc.endFrame()
      }
      val frame = surface.buildFrame()
      assertEquals(" ", frame.grid[1, 1].grapheme)
      assertEquals(1, frame.graphicsLayers.size)
    }
  }

  @Test
  fun drawTextRun_roundedClipAndClipPath_fallsBackToSkikoWhileRectClipStaysNative() {
    val ctx =
      TerminalRemoteContext().apply {
        loadText(1, "Clip")
        loadPathData(10, 0, rectPathData(0f, 0f, 80f, 40f))
      }
    // Positive control: axis-aligned rect clip keeps text native
    val rectSurface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, rectSurface).use { pc ->
      pc.applyPaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
      pc.clipRect(0f, 0f, 80f, 40f)
      pc.drawTextRun(1, 0, -1, 0, -1, 0f, 16f, false)
      pc.endFrame()
    }
    assertEquals("C", rectSurface.buildFrame().grid[0, 0].grapheme)
    assertTrue(rectSurface.buildFrame().graphicsLayers.isEmpty())

    // Negative controls: rounded clip and clipPath force Skiko fallback
    val roundSurface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, roundSurface).use { pc ->
      pc.applyPaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
      pc.roundedClipRect(80f, 40f, 8f, 8f, 8f, 8f)
      pc.drawTextRun(1, 0, -1, 0, -1, 8f, 24f, false)
      pc.endFrame()
    }
    assertEquals(1, roundSurface.buildFrame().graphicsLayers.size)

    val pathSurface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, pathSurface).use { pc ->
      pc.applyPaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
      pc.clipPath(10, ClipPath.INTERSECT)
      pc.drawTextRun(1, 0, -1, 0, -1, 8f, 24f, false)
      pc.endFrame()
    }
    assertEquals(1, pathSurface.buildFrame().graphicsLayers.size)
  }

  @Test
  fun drawTextRun_overlappingForegroundGraphic_fallsBackToForegroundSkikoLayer() {
    val ctx =
      TerminalRemoteContext().apply {
        loadText(1, "Base")
        loadText(2, "Top")
      }
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      pc.applyPaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
      pc.drawTextRun(1, 0, -1, 0, -1, 0f, 16f, false)
      // Badge over "Base" -> goes to FOREGROUND
      pc.applyPaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
      pc.drawRect(0f, 0f, 48f, 16f)
      // Text "Top" drawn over the foreground badge -> must fall back to Skiko FOREGROUND
      pc.applyPaint(PaintBundle().apply { setColor(0xFF00FF00.toInt()) })
      pc.drawTextRun(2, 0, -1, 0, -1, 0f, 16f, false)
      pc.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals("B", frame.grid[0, 0].grapheme) // Native cell was NOT overwritten by "Top"
    val layer = frame.graphicsLayers.single()
    assertEquals(HybridLayerCompositor.FOREGROUND_LAYER_ID, layer.id)
    assertEquals(HybridLayerCompositor.FOREGROUND_Z_INDEX, layer.zIndex)
  }

  @Test
  fun drawTextOnPath_validPath_rendersOnSkikoLayer() {
    val ctx =
      TerminalRemoteContext().apply {
        loadText(1, "Curve")
        loadPathData(1, 0, rectPathData(8f, 16f, 120f, 80f))
      }
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      pc.applyPaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
      pc.drawTextOnPath(1, 1, 0f, 0f)
      pc.endFrame()
    }
    assertEquals(1, surface.buildFrame().graphicsLayers.size)
  }

  @Test
  fun drawTextOnCircle_validCircle_rendersOnSkikoLayer() {
    val ctx = TerminalRemoteContext().apply { loadText(1, "Ring") }
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      pc.applyPaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
      pc.drawTextOnCircle(1, 80f, 80f, 40f, 0f, 0f, 0, 0)
      pc.endFrame()
    }
    assertEquals(1, surface.buildFrame().graphicsLayers.size)
  }

  @Test
  fun layoutComplexText_scaledFont_measuresScaledBoundsAndWrapsCorrectly() {
    val ctx = TerminalRemoteContext().apply { loadText(1, "Hello World") }
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      pc.applyPaint(
        PaintBundle().apply {
          setColor(0xFFFFFFFF.toInt())
          setTextSize(32f) // 2x -> 16px wide per col, 32px tall per line
        },
      )
      val layout =
        pc.layoutComplexText(
          textId = 1,
          start = 0,
          end = -1,
          alignment = CoreText.TEXT_ALIGN_START,
          overflow = CoreText.OVERFLOW_CLIP,
          maxLines = 4,
          maxWidth = 96f, // 6 scaled cols -> "Hello" (5) wraps before "World" (5)
          maxHeight = Float.POSITIVE_INFINITY,
          letterSpacing = 0f,
          lineHeightAdd = 0f,
          lineHeightMultiplier = 1f,
          lineBreakStrategy = 0,
          hyphenationFrequency = 0,
          justificationMode = 0,
          underline = false,
          strikethrough = false,
          flags = 0,
        )
      assertNotNull(layout)
      assertTrue(layout is KittyTextLayout)
      assertEquals(2, layout.cellSpan)
      assertEquals(2, layout.getVisibleLineCount())
      assertEquals(80f, layout.getWidth(), 0.01f)
      assertEquals(64f, layout.getHeight(), 0.01f)
    }
  }

  @Test
  fun drawComplexText_siblingCardsAndOverlayBadge_splitsZLayersCorrectly() {
    val ctx =
      TerminalRemoteContext().apply {
        loadText(1, "Card1")
        loadText(2, "Card2")
      }
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      val bgPaint = PaintBundle().apply { setColor(0xFF222244.toInt()) }
      val txtPaint = PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) }
      val badgePaint = PaintBundle().apply { setColor(0xFFFF3333.toInt()) }

      // Card 1 at rows 0..2
      pc.applyPaint(bgPaint)
      pc.drawRect(0f, 0f, 80f, 32f)
      pc.applyPaint(txtPaint)
      val l1 =
        pc.layoutComplexText(1, 0, -1, 0, 0, 1, 80f, 32f, 0f, 0f, 1f, 0, 0, 0, false, false, 0)
      pc.drawComplexText(l1)

      // Card 2 at rows 4..6 (disjoint from Card 1 text -> must stay on BACKGROUND)
      pc.matrixSave()
      pc.translate(0f, 64f)
      pc.applyPaint(bgPaint)
      pc.drawRect(0f, 0f, 80f, 32f)
      pc.applyPaint(txtPaint)
      val l2 =
        pc.layoutComplexText(2, 0, -1, 0, 0, 1, 80f, 32f, 0f, 0f, 1f, 0, 0, 0, false, false, 0)
      pc.drawComplexText(l2)
      pc.matrixRestore()

      // Overlay badge over Card 1 text -> must switch to FOREGROUND
      pc.applyPaint(badgePaint)
      pc.drawRect(8f, 0f, 32f, 16f)
      pc.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals(2, frame.graphicsLayers.size)
    assertEquals(HybridLayerCompositor.BACKGROUND_LAYER_ID, frame.graphicsLayers[0].id)
    assertEquals(HybridLayerCompositor.BACKGROUND_Z_INDEX, frame.graphicsLayers[0].zIndex)
    assertEquals(HybridLayerCompositor.FOREGROUND_LAYER_ID, frame.graphicsLayers[1].id)
    assertEquals(HybridLayerCompositor.FOREGROUND_Z_INDEX, frame.graphicsLayers[1].zIndex)
    assertEquals("C", frame.grid[0, 0].grapheme)
    assertEquals(TerminalColor.Default, frame.grid[0, 0].bg)
    assertEquals("C", frame.grid[0, 4].grapheme)
    assertEquals(TerminalColor.Default, frame.grid[0, 4].bg)
  }

  @Test
  fun startGraphicsLayer_translatedParentWithChildText_compositesWithoutDoubleTranslation() {
    val ctx = TerminalRemoteContext().apply { loadText(1, "GL") }
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      pc.translate(32f, 32f) // (col 4, row 2)
      pc.startGraphicsLayer(48, 32)
      pc.setGraphicsLayer(
        HashMap<Int, Any>().apply {
          put(GraphicsLayerModifierOperation.ALPHA, 0.5f)
        },
      )
      pc.applyPaint(PaintBundle().apply { setColor(0xFF00FF00.toInt()) })
      pc.drawRect(0f, 0f, 48f, 32f)
      pc.applyPaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
      // Text inside GraphicsLayer must go to Skiko on the same offscreen surface, not native grid
      pc.drawTextRun(1, 0, -1, 0, -1, 4f, 20f, false)
      pc.endGraphicsLayer()
      pc.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals(" ", frame.grid[4, 2].grapheme)
    val layer = frame.graphicsLayers.single()
    // Must cover col 4..10, row 2..4 (with up to 1 cell AA margin), NOT double-translated to col 8!
    assertTrue(layer.bounds.left in 3..4, "Expected left in 3..4, was ${layer.bounds.left}")
    assertTrue(layer.bounds.top in 1..2, "Expected top in 1..2, was ${layer.bounds.top}")
    val pixels = layer.copyRgbaPixels()
    val sampleX = 36 - layer.bounds.left * 8
    val sampleY = 36 - layer.bounds.top * 16
    val alpha = pixels[(sampleY * layer.pixelWidth + sampleX) * 4 + 3].toInt() and 0xFF
    assertTrue(alpha in 115..140, "Expected ~0.5 alpha (128) at (36,36), was $alpha")
  }

  @Test
  fun roundedClipRect_asymmetricCornerRadii_clipsBottomCornersWithoutTransposition() {
    val ctx = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      // Only bottomStart has large radius (24f); bottomEnd is sharp (0f)
      pc.roundedClipRect(64f, 64f, topStart = 0f, topEnd = 0f, bottomStart = 24f, bottomEnd = 0f)
      pc.applyPaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
      pc.drawRect(0f, 0f, 64f, 64f)
      pc.endFrame()
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    val pixels = layer.copyRgbaPixels()
    // Bottom-left (2, 61) must be clipped out (alpha == 0)
    val blAlpha = pixels[(61 * layer.pixelWidth + 2) * 4 + 3].toInt() and 0xFF
    // Bottom-right (61, 61) must be opaque (alpha == 255)
    val brAlpha = pixels[(61 * layer.pixelWidth + 61) * 4 + 3].toInt() and 0xFF
    assertEquals(0, blAlpha)
    assertEquals(255, brAlpha)
  }

  @Test
  fun drawPathCombineTweenAndMesh_validAssets_rendersToSkikoLayer() {
    val ctx =
      TerminalRemoteContext().apply {
        loadPathData(1, 0, rectPathData(8f, 8f, 40f, 40f))
        loadPathData(2, 0, rectPathData(24f, 8f, 56f, 40f))
      }
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      pc.applyPaint(PaintBundle().apply { setColor(0xFF00AAFF.toInt()) })
      pc.combinePath(3, 1, 2, PathCombine.OP_UNION)
      pc.drawPath(3, 0f, 1f)
      pc.tweenPath(4, 1, 2, 0.5f)
      pc.drawPath(4, 0f, 1f)
      // Mutate path 1 in RemoteContext to verify lazy re-sync
      ctx.loadPathData(1, 0, rectPathData(80f, 16f, 104f, 48f))
      pc.drawPath(1, 0f, 1f)
      // Mesh2D triangle
      pc.setMesh(
        meshId = 7,
        layout = 0,
        uCount = 0,
        vCount = 0,
        verts = floatArrayOf(120f, 16f, 150f, 16f, 135f, 48f),
        uv = floatArrayOf(),
        colors = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt()),
        indices = intArrayOf(),
      )
      pc.drawMesh(7, DrawMesh2D.BLEND_COLORS_ONLY, 0)
      pc.endFrame()
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertTrue(layer.bounds.right >= 18) // covers mesh around x=150 (col 18)
  }

  @Test
  fun drawRect_transparentSolidPaint_allocatesNoBackendAndEmitsZeroLayers() {
    val ctx = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      pc.applyPaint(PaintBundle().apply { setColor(0x00FF0000) })
      pc.drawRect(0f, 0f, 80f, 80f)
      pc.endFrame()
      assertFalse(pc.compositor.hasBackgroundBackend)
      assertFalse(pc.compositor.hasForegroundBackend)
    }
    assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
  }

  @Test
  fun endFrame_calledTwiceWithoutReset_isIdempotent() {
    val ctx = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      pc.applyPaint(PaintBundle().apply { setColor(0xFF123456.toInt()) })
      pc.drawRect(8f, 16f, 40f, 48f)
      pc.endFrame()
      pc.endFrame()
    }
    assertEquals(1, surface.buildFrame().graphicsLayers.size)
  }

  @Test
  fun close_calledTwice_isIdempotentAndRejectsSubsequentDraws() {
    val ctx = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val pc = KittyHybridPaintContext(ctx, metrics, surface)
    pc.close()
    pc.close()
    assertFailsWith<IllegalStateException> { pc.drawRect(0f, 0f, 16f, 16f) }
    assertFailsWith<IllegalStateException> { pc.endFrame() }
  }

  @Test
  fun coreDocumentPaint_realDocumentEndToEnd_flushesLayersViaEndFrame() {
    val wb = WireBuffer()
    wb.start(Operations.HEADER)
    wb.writeInt(76283905)
    wb.writeInt(2)
    wb.writeInt(0)
    wb.writeInt(3)
    writeHeaderInt(wb, Header.DOC_WIDTH, 240)
    writeHeaderInt(wb, Header.DOC_HEIGHT, 240)
    writeHeaderInt(wb, Header.DOC_PROFILES, 0)
    TextData.apply(wb, 10, "Live")
    PaintData.apply(wb, PaintBundle().apply { setColor(0xFF1E3A5F.toInt()) })
    DrawRect.apply(wb, 0f, 0f, 80f, 32f)
    PaintData.apply(wb, PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
    DrawText.apply(wb, 10, 0, -1, 0, -1, 8f, 16f, false)

    val bytes = wb.buffer.copyOf(wb.size())
    val doc =
      CoreDocument().apply {
        initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes)))
      }
    val ctx = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(ctx, metrics, surface).use { pc ->
      ctx.setPaintContext(pc)
      doc.initializeContext(ctx)
      doc.paint(ctx, 0)
    }
    val frame = surface.buildFrame()
    assertEquals(1, frame.graphicsLayers.size)
    assertEquals(HybridLayerCompositor.BACKGROUND_LAYER_ID, frame.graphicsLayers.single().id)
    assertEquals("L", frame.grid[1, 0].grapheme)
    assertEquals(TerminalColor.Default, frame.grid[1, 0].bg)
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

  private fun writeHeaderInt(wb: WireBuffer, key: Short, value: Int) {
    wb.writeShort(key.toInt())
    wb.writeShort(0)
    wb.writeInt(value)
  }
}
