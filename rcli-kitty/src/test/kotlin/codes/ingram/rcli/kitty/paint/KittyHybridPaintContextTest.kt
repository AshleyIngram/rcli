package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.operations.ClipPath
import androidx.compose.remote.core.operations.DrawTextOnCircle
import androidx.compose.remote.core.operations.MatrixFromPath
import androidx.compose.remote.core.operations.PathCombine
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.paint.PaintPathEffects
import codes.ingram.rcli.ansi.text.TextLayoutOptions
import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TextScale
import codes.ingram.rcli.core.surface.UnderlineStyle
import java.util.HashMap
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private val TEST_METRICS =
  TerminalMetrics(columns = 20, rows = 10, cellPixelWidth = 8f, cellPixelHeight = 16f)

private fun newFixture(
  variableTextSizing: Boolean = true,
  allowFractionalTextSizing: Boolean = true,
): Triple<TerminalRemoteContext, MutableTerminalSurface, KittyHybridPaintContext> {
  val remote = TerminalRemoteContext()
  val surface = MutableTerminalSurface(TEST_METRICS.columns, TEST_METRICS.rows)
  val ctx =
    KittyHybridPaintContext(
      context = remote,
      metrics = TEST_METRICS,
      surface = surface,
      variableTextSizing = variableTextSizing,
      allowFractionalTextSizing = allowFractionalTextSizing,
    )
  return Triple(remote, surface, ctx)
}

private fun applySolidColor(
  ctx: KittyHybridPaintContext,
  argb: Int,
  textSize: Float = 16f,
  style: Int = PaintBundle.STYLE_FILL,
) {
  val bundle = PaintBundle()
  bundle.setColor(argb)
  bundle.setTextSize(textSize)
  bundle.setStyle(style)
  ctx.replacePaint(bundle)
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

private fun linePathData(x0: Float, y0: Float, x1: Float, y1: Float): FloatArray =
  floatArrayOf(
    Utils.asNan(PathData.MOVE),
    x0,
    y0,
    Utils.asNan(PathData.LINE),
    x0,
    y0,
    x1,
    y1,
    Utils.asNan(PathData.DONE),
  )

private fun hasAnyOpaquePixel(layer: GraphicsLayer): Boolean {
  val px = layer.copyRgbaPixels()
  var i = 3
  while (i < px.size) {
    if ((px[i].toInt() and 0xFF) > 0) return true
    i += 4
  }
  return false
}

private fun pixelAt(layer: GraphicsLayer, localX: Int, localY: Int): IntArray {
  val px = layer.copyRgbaPixels()
  val off = (localY * layer.pixelWidth + localX) * 4
  return intArrayOf(
    px[off].toInt() and 0xFF,
    px[off + 1].toInt() and 0xFF,
    px[off + 2].toInt() and 0xFF,
    px[off + 3].toInt() and 0xFF,
  )
}

class KittyHybridPaintContextTest {
  private val metrics = TEST_METRICS

  @Test
  fun drawTextRun_plainText_writesNativeCellsAndAllocatesZeroSkikoPlanes() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Hello")
    ctx.use {
      applySolidColor(it, 0xFF112233.toInt(), textSize = 16f)
      it.drawTextRun(1, 0, 5, 0, 5, 8f, 32f, false)
      it.endFrame()
      assertFalse(it.compositor.hasBackgroundBackend)
      assertFalse(it.compositor.hasForegroundBackend)
    }
    val frame = surface.buildFrame()
    assertTrue(frame.graphicsLayers.isEmpty())
    assertEquals("H", frame.grid[1, 1].grapheme)
    assertEquals("o", frame.grid[5, 1].grapheme)
    assertEquals(TerminalColor.Rgb(0xFF112233.toInt()), frame.grid[1, 1].fg)
    assertEquals(TextScale.NORMAL, frame.grid[1, 1].textScale)
  }

  @Test
  fun drawTextRun_osc66ScaledText_writesScaledNativeCellsWithoutSkiko() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "AB")
    ctx.use {
      applySolidColor(it, 0xFF44AA88.toInt(), textSize = 32f)
      it.drawTextRun(1, 0, 2, 0, 2, 0f, 32f, false)
      it.endFrame()
      assertFalse(it.compositor.hasBackgroundBackend)
      assertFalse(it.compositor.hasForegroundBackend)
    }
    val frame = surface.buildFrame()
    assertTrue(frame.graphicsLayers.isEmpty())
    assertEquals("A", frame.grid[0, 0].grapheme)
    assertEquals(TextScale(2f), frame.grid[0, 0].textScale)
    assertEquals("B", frame.grid[2, 0].grapheme)
  }

  @Test
  fun drawTextRun_oversizedTextAboveMaxScale_fallsBackToSkiko() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Big")
    ctx.use {
      applySolidColor(it, 0xFFFF2200.toInt(), textSize = 140f)
      it.drawTextRun(1, 0, 3, 0, 3, 0f, 128f, false)
      it.endFrame()
      assertTrue(it.compositor.hasBackgroundBackend)
    }
    val frame = surface.buildFrame()
    assertEquals(" ", frame.grid[0, 0].grapheme)
    assertEquals(1, frame.graphicsLayers.size)
    assertTrue(hasAnyOpaquePixel(frame.graphicsLayers.single()))
  }

  @Test
  fun drawTextRun_rotatedMatrix_fallsBackToSkiko() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Rot")
    ctx.use {
      applySolidColor(it, 0xFF00CCFF.toInt(), textSize = 16f)
      it.matrixRotate(25f, 40f, 40f)
      it.drawTextRun(1, 0, 3, 0, 3, 24f, 48f, false)
      it.endFrame()
      assertTrue(it.compositor.hasBackgroundBackend)
    }
    val frame = surface.buildFrame()
    assertEquals(1, frame.graphicsLayers.size)
    assertTrue(hasAnyOpaquePixel(frame.graphicsLayers.single()))
  }

  @Test
  fun drawTextRun_scaledMatrix_fallsBackToSkiko() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Sc")
    ctx.use {
      applySolidColor(it, 0xFF00FF00.toInt(), textSize = 16f)
      it.scale(1.5f, 1.5f)
      it.drawTextRun(1, 0, 2, 0, 2, 8f, 32f, false)
      it.endFrame()
      assertTrue(it.compositor.hasBackgroundBackend)
    }
    val frame = surface.buildFrame()
    assertEquals(" ", frame.grid[1, 1].grapheme)
    assertEquals(1, frame.graphicsLayers.size)
  }

  @Test
  fun drawTextRun_roundedClipActive_fallsBackToSkiko() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Clip")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.roundedClipRect(120f, 80f, 8f, 8f, 8f, 8f)
      it.drawTextRun(1, 0, 4, 0, 4, 8f, 32f, false)
      it.endFrame()
      assertTrue(it.compositor.hasBackgroundBackend)
    }
    val frame = surface.buildFrame()
    assertEquals(" ", frame.grid[1, 1].grapheme)
    assertEquals(1, frame.graphicsLayers.size)
  }

  @Test
  fun drawTextRun_gradientPaint_fallsBackToSkiko() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Grad")
    ctx.use {
      val bundle = PaintBundle()
      bundle.setTextSize(16f)
      bundle.setLinearGradient(
        intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
        0,
        floatArrayOf(0f, 1f),
        0f,
        0f,
        80f,
        0f,
        0,
      )
      it.replacePaint(bundle)
      it.drawTextRun(1, 0, 4, 0, 4, 8f, 32f, false)
      it.endFrame()
      assertTrue(it.compositor.hasBackgroundBackend)
    }
    val frame = surface.buildFrame()
    assertEquals(" ", frame.grid[1, 1].grapheme)
    assertEquals(1, frame.graphicsLayers.size)
  }

  @Test
  fun drawTextRun_insideGraphicsLayer_fallsBackToSkiko() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "GL")
    ctx.use {
      applySolidColor(it, 0xFFFFFF00.toInt(), textSize = 16f)
      it.startGraphicsLayer(80, 40)
      it.drawTextRun(1, 0, 2, 0, 2, 8f, 24f, false)
      it.endGraphicsLayer()
      it.endFrame()
      assertTrue(it.compositor.hasBackgroundBackend)
    }
    val frame = surface.buildFrame()
    assertEquals(" ", frame.grid[1, 0].grapheme)
    assertEquals(1, frame.graphicsLayers.size)
  }

  @Test
  fun drawTextRun_transparentColor_skipsBothNativeAndSkiko() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Hidden")
    ctx.use {
      applySolidColor(it, 0x00FF0000, textSize = 16f)
      it.drawTextRun(1, 0, 6, 0, 6, 0f, 16f, false)
      it.endFrame()
      assertFalse(it.compositor.hasBackgroundBackend)
      assertFalse(it.compositor.hasForegroundBackend)
    }
    val frame = surface.buildFrame()
    assertTrue(frame.graphicsLayers.isEmpty())
    assertEquals(" ", frame.grid[0, 0].grapheme)
  }

  @Test
  fun drawTextRun_translucentAlpha_fallsBackToSkikoAndBlendsOverBackground() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "500")
    ctx.use {
      // Draw an opaque green background rect first so translucent blue text blends onto it.
      applySolidColor(it, 0xFF00FF00.toInt(), textSize = 16f)
      it.drawRect(0f, 0f, 80f, 32f)

      val bundle = PaintBundle()
      bundle.setColor(0xFF0000FF.toInt())
      bundle.setAlpha(0.3f)
      bundle.setTextSize(16f)
      it.replacePaint(bundle)
      it.drawTextRun(1, 0, 3, 0, 3, 8f, 20f, false)
      it.endFrame()
      assertTrue(it.compositor.hasBackgroundBackend)
    }
    val frame = surface.buildFrame()
    // Text must not be emitted into native cells (where ANSI SGR drops alpha).
    assertEquals(" ", frame.grid[1, 0].grapheme)
    assertEquals(1, frame.graphicsLayers.size)
    val rgba = frame.graphicsLayers.single().copyRgbaPixels()
    var hasBlendedBlueGreen = false
    var hasPureOpaqueBlue = false
    for (i in rgba.indices step 4) {
      val r = rgba[i].toInt() and 0xFF
      val g = rgba[i + 1].toInt() and 0xFF
      val b = rgba[i + 2].toInt() and 0xFF
      val a = rgba[i + 3].toInt() and 0xFF
      if (a == 255 && r == 0) {
        if (g in 100..230 && b in 20..120) {
          hasBlendedBlueGreen = true
        }
        if (g == 0 && b > 200) {
          hasPureOpaqueBlue = true
        }
      }
    }
    assertTrue(hasBlendedBlueGreen)
    assertFalse(hasPureOpaqueBlue)
  }

  @Test
  fun drawComplexText_multiLinePlainText_writesNativeCellsWithDecorations() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Hello World")
    ctx.use {
      applySolidColor(it, 0xFFEEEEEE.toInt(), textSize = 16f)
      val layout =
        it.layoutComplexText(
          textId = 1,
          start = 0,
          end = 11,
          alignment = 0,
          overflow = 0,
          maxLines = 4,
          maxWidth = 48f,
          maxHeight = 64f,
          letterSpacing = 0f,
          lineHeightAdd = 0f,
          lineHeightMultiplier = 1f,
          lineBreakStrategy = 0,
          hyphenationFrequency = 0,
          justificationMode = 0,
          underline = true,
          strikethrough = true,
          flags = 0,
        )
      assertNotNull(layout)
      it.drawComplexText(layout)
      it.endFrame()
      assertFalse(it.compositor.hasBackgroundBackend)
    }
    val frame = surface.buildFrame()
    assertTrue(frame.graphicsLayers.isEmpty())
    assertEquals("H", frame.grid[0, 0].grapheme)
    assertEquals(UnderlineStyle.SINGLE, frame.grid[0, 0].attrs.underlineStyle)
    assertTrue(frame.grid[0, 0].attrs.strikethrough)
    assertEquals("W", frame.grid[0, 1].grapheme)
  }

  @Test
  fun drawComplexText_rotatedTransform_fallsBackToSkiko() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Tilt")
    ctx.use {
      applySolidColor(it, 0xFFAAFF00.toInt(), textSize = 16f)
      val layout =
        it.layoutComplexText(
          1,
          0,
          4,
          0,
          0,
          2,
          80f,
          40f,
          0f,
          0f,
          1f,
          0,
          0,
          0,
          false,
          false,
          0,
        )
      it.matrixRotate(15f, 32f, 32f)
      it.drawComplexText(layout)
      it.endFrame()
      assertTrue(it.compositor.hasBackgroundBackend)
    }
    val frame = surface.buildFrame()
    assertEquals(" ", frame.grid[0, 0].grapheme)
    assertEquals(1, frame.graphicsLayers.size)
    assertTrue(hasAnyOpaquePixel(frame.graphicsLayers.single()))
  }

  @Test
  fun drawComplexText_plainTerminalTextLayout_paintsNativeCells() {
    val (_, surface, ctx) = newFixture()
    val termLayout = UnicodeTextMeasurer.layoutText("Hi", metrics, TextLayoutOptions())
    ctx.use {
      applySolidColor(it, 0xFF123456.toInt(), textSize = 16f)
      it.drawComplexText(termLayout)
      it.endFrame()
      assertFalse(it.compositor.hasBackgroundBackend)
    }
    val frame = surface.buildFrame()
    assertEquals("H", frame.grid[0, 0].grapheme)
    assertEquals("i", frame.grid[1, 0].grapheme)
  }

  @Test
  fun getTextBounds_emptyTextWithAndWithoutFontHeightFlag_returnsExpectedHeights() {
    val (remote, _, ctx) = newFixture()
    remote.loadText(1, "")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 32f)
      val withFlag = FloatArray(4)
      it.getTextBounds(1, 0, 0, PaintContext.TEXT_MEASURE_FONT_HEIGHT, withFlag)
      assertEquals(-32f, withFlag[1])

      val withoutFlag = FloatArray(4)
      it.getTextBounds(1, 0, 0, 0, withoutFlag)
      assertEquals(0f, withoutFlag[1])
    }
  }

  @Test
  fun getTextBounds_normalAndOversizedText_measuresNativeAndSkikoBounds() {
    val (remote, _, ctx) = newFixture()
    remote.loadText(1, "ABCD")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      val nativeBounds = FloatArray(4)
      it.getTextBounds(1, 0, 4, 0, nativeBounds)
      assertEquals(32f, nativeBounds[2])

      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 140f)
      val skikoBounds = FloatArray(4)
      it.getTextBounds(1, 0, 4, 0, skikoBounds)
      assertTrue(skikoBounds[2] > 100f)
    }
  }

  @Test
  fun getTextBounds_skikoFallbackConditions_matchesSkikoMeasurement() {
    val (remote, _, ctx) = newFixture()
    remote.loadText(1, "iiiiii")
    ctx.use {
      // Negative control: cellSpan=1 stays native even when wider than a narrow clip (2 cols < 6).
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.matrixSave()
      it.clipRect(0f, 0f, 16f, 128f)
      val narrowNativeBounds = FloatArray(4)
      it.getTextBounds(1, 0, -1, 0, narrowNativeBounds)
      it.matrixRestore()
      assertEquals(48f, narrowNativeBounds[2])

      // Expected Skiko bounds for proportional narrow glyphs at 48px (cellSpan = 3).
      val expectedSkiko = FloatArray(4)
      measureTextWithSkiko(
        "iiiiii",
        PaintState(color = 0xFFFFFFFF.toInt(), textSize = 48f),
        fontBytes = null,
        outBounds = expectedSkiko,
      )

      // Baseline: unclipped, untransformed cellSpan=3 text uses native monospace bounds (6*3*8=144)
      // and differs from Skiko's proportional width.
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 48f)
      val scaledNativeBaseline = FloatArray(4)
      it.getTextBounds(1, 0, -1, 0, scaledNativeBaseline)
      assertEquals(144f, scaledNativeBaseline[2])
      assertTrue(expectedSkiko[2] < scaledNativeBaseline[2])

      // Scaled matrix makes native text ineligible -> getTextBounds switches to Skiko.
      it.matrixSave()
      it.matrixScale(1.5f, 1.5f, 0f, 0f)
      val transformedBounds = FloatArray(4)
      it.getTextBounds(1, 0, -1, 0, transformedBounds)
      it.matrixRestore()
      assertEquals(expectedSkiko[2], transformedBounds[2])

      // Clipped cellSpan > 1 text exceeding clip width (18 > 10 cols) -> Skiko.
      it.matrixSave()
      it.clipRect(0f, 0f, 80f, 128f)
      val widthClippedBounds = FloatArray(4)
      it.getTextBounds(1, 0, -1, 0, widthClippedBounds)
      it.matrixRestore()
      assertEquals(expectedSkiko[2], widthClippedBounds[2])

      // Clipped cellSpan > 1 text exceeding clip height (3 > 2 rows) -> Skiko.
      it.matrixSave()
      it.clipRect(0f, 0f, 160f, 32f)
      val heightClippedBounds = FloatArray(4)
      it.getTextBounds(1, 0, -1, 0, heightClippedBounds)
      it.matrixRestore()
      assertEquals(expectedSkiko[2], heightClippedBounds[2])

      // Negative control: empty clip stays native (consistent with canPaintScaledRowCleanly).
      it.matrixSave()
      it.clipRect(0f, 0f, 0f, 0f)
      val emptyClipBounds = FloatArray(4)
      it.getTextBounds(1, 0, -1, 0, emptyClipBounds)
      it.matrixRestore()
      assertEquals(144f, emptyClipBounds[2])
    }
  }

  @Test
  fun endFrame_backgroundRectTextForegroundOverlay_splitsDualPlanesWithCorrectZOrder() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Label")
    ctx.use {
      applySolidColor(it, 0xFF102030.toInt())
      it.drawRect(0f, 0f, 80f, 48f)

      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.drawTextRun(1, 0, 5, 0, 5, 8f, 32f, false)

      applySolidColor(it, 0x80FF0000.toInt())
      it.drawRect(8f, 16f, 40f, 32f)
      it.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals("L", frame.grid[1, 1].grapheme)
    assertEquals(2, frame.graphicsLayers.size)
    val bg = frame.graphicsLayers.first { it.id == HybridLayerCompositor.BACKGROUND_LAYER_ID }
    val fg = frame.graphicsLayers.first { it.id == HybridLayerCompositor.FOREGROUND_LAYER_ID }
    assertEquals(HybridLayerCompositor.BACKGROUND_Z_INDEX, bg.zIndex)
    assertEquals(HybridLayerCompositor.FOREGROUND_Z_INDEX, fg.zIndex)
    assertTrue(bg.zIndex < 0)
    assertTrue(fg.zIndex > 0)
    assertTrue(hasAnyOpaquePixel(bg))
    assertTrue(hasAnyOpaquePixel(fg))
  }

  @Test
  fun drawTextRun_overlappingExistingForegroundLayer_fallsBackToSkiko() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "First")
    remote.loadText(2, "Top")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.drawTextRun(1, 0, 5, 0, 5, 8f, 32f, false)

      applySolidColor(it, 0xFFFF0000.toInt())
      it.drawRect(8f, 16f, 48f, 32f)

      applySolidColor(it, 0xFF00FF00.toInt(), textSize = 16f)
      it.drawTextRun(2, 0, 3, 0, 3, 8f, 32f, false)
      it.endFrame()
      assertTrue(it.compositor.hasForegroundBackend)
    }
    val frame = surface.buildFrame()
    assertEquals("F", frame.grid[1, 1].grapheme)
    assertEquals(1, frame.graphicsLayers.size)
    assertEquals(HybridLayerCompositor.FOREGROUND_LAYER_ID, frame.graphicsLayers.single().id)
  }

  @Test
  fun drawTextRun_skikoFallbackAfterNativeGetTextBounds_alignsOriginMidpointWithDirectSkiko() {
    val metrics =
      TerminalMetrics(columns = 20, rows = 8, cellPixelWidth = 10f, cellPixelHeight = 20f)
    val anchorX = 30f
    val anchorY = 80f
    val label = "CONFIRM"

    // Fixture A: DrawTextAnchored-style flow — getTextBounds returns native cellSpan=2 bounds
    // [0, -40, 140, 0], then drawTextRun at anchoredX = -40f overflows clip.left and falls back to
    // Skiko.
    var anchoredX = 0f
    val remoteA = TerminalRemoteContext().apply { loadText(1, label) }
    val surfaceA = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(remoteA, metrics, surfaceA).use { ctx ->
      applySolidColor(ctx, 0xFFFFFFFF.toInt(), textSize = 32f)
      val nativeBounds = FloatArray(4)
      ctx.getTextBounds(1, 0, -1, 0, nativeBounds)
      assertEquals(0f, nativeBounds[0])
      assertEquals(-40f, nativeBounds[1])
      assertEquals(140f, nativeBounds[2])
      assertEquals(0f, nativeBounds[3])
      anchoredX = anchorX - (nativeBounds[0] + nativeBounds[2]) * 0.5f
      val anchoredY = anchorY - (nativeBounds[1] + nativeBounds[3]) * 0.5f
      ctx.drawTextRun(1, 0, label.length, 0, label.length, anchoredX, anchoredY, false)
      ctx.endFrame()
    }
    val layerA = surfaceA.buildFrame().graphicsLayers.single()

    // Fixture B (reference + negative control): direct drawTextRun without getTextBounds uses the
    // caller's Skiko-anchored origin unmodified.
    val skikoBounds = FloatArray(4)
    measureTextWithSkiko(
      label,
      PaintState(color = 0xFFFFFFFF.toInt(), textSize = 32f),
      fontBytes = null,
      outBounds = skikoBounds,
    )
    val skikoX = anchorX - (skikoBounds[0] + skikoBounds[2]) * 0.5f
    val skikoY = anchorY - (skikoBounds[1] + skikoBounds[3]) * 0.5f
    // Ensure a non-trivial horizontal delta is actually exercised by adjustFallbackOrigin.
    assertTrue(kotlin.math.abs(anchoredX - skikoX) > 1f)
    val remoteB = TerminalRemoteContext().apply { loadText(1, label) }
    val surfaceB = MutableTerminalSurface(metrics.columns, metrics.rows)
    KittyHybridPaintContext(remoteB, metrics, surfaceB).use { ctx ->
      applySolidColor(ctx, 0xFFFFFFFF.toInt(), textSize = 32f)
      ctx.drawTextRun(1, 0, label.length, 0, label.length, skikoX, skikoY, false)
      ctx.endFrame()
    }
    val layerB = surfaceB.buildFrame().graphicsLayers.single()

    // Both layers must have identical pixel placement (adjusted fallback matches direct Skiko).
    assertEquals(layerB.bounds, layerA.bounds)
    assertTrue(layerA.copyRgbaPixels().contentEquals(layerB.copyRgbaPixels()))
  }

  @Test
  fun drawRectAndRoundRect_invertedCoordinates_matchesCanonicalGraphicsLayer() {
    val metrics =
      TerminalMetrics(columns = 12, rows = 6, cellPixelWidth = 10f, cellPixelHeight = 20f)
    fun render(draw: (KittyHybridPaintContext) -> Unit) =
      MutableTerminalSurface(metrics.columns, metrics.rows)
        .also { surface ->
          KittyHybridPaintContext(TerminalRemoteContext(), metrics, surface).use { ctx ->
            applySolidColor(ctx, 0xFF33AA55.toInt())
            draw(ctx)
            ctx.endFrame()
          }
        }
        .buildFrame()

    val canonicalRect = render { it.drawRect(10f, 20f, 90f, 80f) }
    val invertedRect = render { it.drawRect(10f, 80f, 90f, 20f) }
    assertEquals(
      canonicalRect.graphicsLayers.single().bounds,
      invertedRect.graphicsLayers.single().bounds,
    )
    assertTrue(
      canonicalRect.graphicsLayers
        .single()
        .copyRgbaPixels()
        .contentEquals(invertedRect.graphicsLayers.single().copyRgbaPixels()),
    )

    val canonicalRound = render { it.drawRoundRect(10f, 20f, 90f, 80f, 8f, 8f) }
    val invertedRound = render { it.drawRoundRect(90f, 80f, 10f, 20f, 8f, 8f) }
    assertEquals(
      canonicalRound.graphicsLayers.single().bounds,
      invertedRound.graphicsLayers.single().bounds,
    )
    assertTrue(
      canonicalRound.graphicsLayers
        .single()
        .copyRgbaPixels()
        .contentEquals(invertedRound.graphicsLayers.single().copyRgbaPixels()),
    )

    // Negative control: zero-area and non-finite bounds emit no graphics layers, and a closed
    // context still throws even for degenerate rects.
    val empty = render {
      it.drawRect(20f, 20f, 20f, 80f)
      it.drawRoundRect(10f, 40f, 90f, 40f, 4f, 4f)
      it.drawRect(Float.NaN, 20f, 90f, 80f)
    }
    assertTrue(empty.graphicsLayers.isEmpty())
    val closed =
      KittyHybridPaintContext(
        TerminalRemoteContext(),
        metrics,
        MutableTerminalSurface(metrics.columns, metrics.rows),
      )
    closed.close()
    assertFailsWith<IllegalStateException> { closed.drawRect(20f, 20f, 20f, 80f) }
    assertFailsWith<IllegalStateException> { closed.drawRoundRect(10f, 40f, 90f, 40f, 4f, 4f) }
  }

  @Test
  fun adjustFallbackOrigin_mismatchedOrClearedMeasurement_returnsUnchangedOrigin() {
    val paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 32f)
    val measurement = NativeTextBoundsMeasurement(1, "HELLO", 32f, 0f, -40f, 160f, 0f)
    val unchanged = FallbackTextOrigin(50f, 100f)
    assertEquals(unchanged, adjustFallbackOrigin(50f, 100f, 1, "HELLO", paint, null, null))
    assertEquals(unchanged, adjustFallbackOrigin(50f, 100f, 2, "HELLO", paint, null, measurement))
    assertEquals(unchanged, adjustFallbackOrigin(50f, 100f, 1, "WORLD", paint, null, measurement))
    assertEquals(
      unchanged,
      adjustFallbackOrigin(50f, 100f, 1, "HELLO", paint.copy(textSize = 24f), null, measurement),
    )
    val nonFinite = measurement.copy(left = Float.NaN, top = Float.NaN)
    val degenerate = measurement.copy(left = 0f, right = 0f, top = -40f, bottom = -40f)
    assertEquals(unchanged, adjustFallbackOrigin(50f, 100f, 1, "HELLO", paint, null, nonFinite))
    assertEquals(unchanged, adjustFallbackOrigin(50f, 100f, 1, "HELLO", paint, null, degenerate))
    assertEquals(
      unchanged,
      adjustFallbackOrigin(50f, 100f, 1, "", paint, null, measurement.copy(text = "")),
    )
    // Positive control: matching measurement aligns both X and Y midpoints with Skiko bounds.
    val skiko = FloatArray(4)
    measureTextWithSkiko("HELLO", paint, null, skiko)
    val adjusted = adjustFallbackOrigin(50f, 100f, 1, "HELLO", paint, null, measurement)
    val expectedX = 50f + ((0f + 160f) - (skiko[0] + skiko[2])) * 0.5f
    val expectedY = 100f + ((-40f + 0f) - (skiko[1] + skiko[3])) * 0.5f
    assertEquals(expectedX, adjusted.x, 1e-4f)
    assertEquals(expectedY, adjusted.y, 1e-4f)

    val (remote, _, ctx) = newFixture()
    remote.loadText(1, "HELLO")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 32f)
      val bounds = FloatArray(4)

      // applyPaint clears prior native measurement.
      it.getTextBounds(1, 0, -1, 0, bounds)
      assertTrue(it.lastNativeTextBounds != null)
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 32f)
      assertEquals(null, it.lastNativeTextBounds)

      // Intervening matrix change clears prior native measurement.
      it.getTextBounds(1, 0, -1, 0, bounds)
      assertTrue(it.lastNativeTextBounds != null)
      it.matrixSave()
      it.matrixRotate(15f, 0f, 0f)
      assertEquals(null, it.lastNativeTextBounds)

      // Skiko-measured getTextBounds (under rotated matrix) must not record a native measurement.
      it.getTextBounds(1, 0, -1, 0, bounds)
      assertEquals(null, it.lastNativeTextBounds)
      it.matrixRestore()

      // Intervening clipRect clears prior native measurement.
      it.getTextBounds(1, 0, -1, 0, bounds)
      assertTrue(it.lastNativeTextBounds != null)
      it.matrixSave()
      it.clipRect(0f, 0f, 100f, 100f)
      assertEquals(null, it.lastNativeTextBounds)
      it.matrixRestore()

      // Intervening graphics layer clears prior native measurement.
      it.getTextBounds(1, 0, -1, 0, bounds)
      assertTrue(it.lastNativeTextBounds != null)
      it.startGraphicsLayer(64, 64)
      assertEquals(null, it.lastNativeTextBounds)
      it.endGraphicsLayer()

      // Intervening vector draw (e.g., TextMeasure -> background rect -> DrawText) clears it.
      it.getTextBounds(1, 0, -1, 0, bounds)
      assertTrue(it.lastNativeTextBounds != null)
      it.drawRect(0f, 0f, 40f, 40f)
      assertEquals(null, it.lastNativeTextBounds)

      // One-shot consumption: drawTextRun consumes lastNativeTextBounds so a second drawTextRun
      // is not adjusted.
      it.getTextBounds(1, 0, -1, 0, bounds)
      assertTrue(it.lastNativeTextBounds != null)
      it.drawTextRun(1, 0, 5, 0, 5, -10f, 60f, false)
      assertEquals(null, it.lastNativeTextBounds)
    }
  }
}

class KittyHybridPaintContextEdgeCaseTest {
  private val metrics = TEST_METRICS

  @Test
  fun endGraphicsLayer_calledAtDepthZero_isSafeNoOpAndPreservesMatrix() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "X")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.translate(24f, 32f)
      it.endGraphicsLayer()
      it.drawTextRun(1, 0, 1, 0, 1, 0f, 16f, false)
      it.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals("X", frame.grid[3, 2].grapheme)
  }

  @Test
  fun matrixRestore_insideGraphicsLayer_cannotPopPastSavedMatrixFloor() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "A")
    remote.loadText(2, "B")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.translate(16f, 0f)
      it.matrixSave()
      it.translate(16f, 0f)
      it.startGraphicsLayer(32, 32)
      it.matrixRestore()
      it.matrixRestore()
      it.endGraphicsLayer()
      // Should still be at x = 32px (col 4) because inner restores could not pop outer save.
      it.drawTextRun(1, 0, 1, 0, 1, 0f, 16f, false)
      it.matrixRestore()
      // Now back to x = 16px (col 2).
      it.drawTextRun(2, 0, 1, 0, 1, 0f, 16f, false)
      it.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals("A", frame.grid[4, 0].grapheme)
    assertEquals("B", frame.grid[2, 0].grapheme)
  }

  @Test
  fun endGraphicsLayer_withUnclosedInnerSaves_unwindsToFloorAndRestoresParentMatrix() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "P")
    ctx.use {
      applySolidColor(it, 0xFF00AAFF.toInt(), textSize = 16f)
      it.translate(16f, 16f)
      it.startGraphicsLayer(32, 32)
      it.matrixSave()
      it.translate(40f, 40f)
      it.matrixSave()
      it.drawRect(0f, 0f, 16f, 16f)
      it.endGraphicsLayer()
      // Parent matrix (16, 16) must be restored despite unclosed inner saves.
      it.drawTextRun(1, 0, 1, 0, 1, 0f, 16f, false)
      it.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals("P", frame.grid[2, 1].grapheme)
  }

  @Test
  fun endFrame_withUnclosedGraphicsLayer_unwindsAndFlushesLayer() {
    val (_, surface, ctx) = newFixture()
    ctx.use {
      applySolidColor(it, 0xFF22DD44.toInt())
      it.startGraphicsLayer(40, 32)
      val attrs = HashMap<Int, Any>()
      attrs[GraphicsLayerModifierOperation.ALPHA] = 1f
      it.setGraphicsLayer(attrs)
      it.drawRect(0f, 0f, 40f, 32f)
      // Deliberately omit endGraphicsLayer().
      it.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals(1, frame.graphicsLayers.size)
    assertTrue(hasAnyOpaquePixel(frame.graphicsLayers.single()))
  }

  @Test
  fun endFrame_calledTwice_isIdempotentAndEmitsLayersOnce() {
    val (_, surface, ctx) = newFixture()
    ctx.use {
      applySolidColor(it, 0xFF336699.toInt())
      it.drawRect(0f, 0f, 24f, 32f)
      it.endFrame()
      it.endFrame()
    }
    assertEquals(1, surface.buildFrame().graphicsLayers.size)
  }

  @Test
  fun combinePath_existingRemotePathAtOutId_preservesDerivedPathAcrossDrawPath() {
    val (remote, surface, ctx) = newFixture()
    remote.loadPathData(1, 0, rectPathData(0f, 0f, 24f, 32f))
    remote.loadPathData(2, 0, rectPathData(24f, 0f, 48f, 32f))
    // Pre-existing small remote path at outId = 3 that must NOT overwrite the union!
    remote.loadPathData(3, 0, rectPathData(0f, 0f, 8f, 16f))
    ctx.use {
      applySolidColor(it, 0xFFFF8800.toInt())
      it.combinePath(3, 1, 2, PathCombine.OP_UNION)
      it.drawPath(3, 0f, 1f)
      it.endFrame()
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    // Union covers x in [0, 48), whereas stale remote path only covered [0, 8).
    assertTrue(layer.bounds.right >= 6)
    val unionRightHalfPx = pixelAt(layer, 36 - layer.bounds.left * 8, 8)
    assertEquals(0xFF, unionRightHalfPx[3])
  }

  @Test
  fun combinePath_remotePathReRecordedAtOutId_syncsNewRemotePath() {
    val (remote, surface, ctx) = newFixture()
    remote.loadPathData(1, 0, rectPathData(0f, 0f, 24f, 32f))
    remote.loadPathData(2, 0, rectPathData(24f, 0f, 48f, 32f))
    ctx.use {
      applySolidColor(it, 0xFFFF8800.toInt())
      it.combinePath(3, 1, 2, PathCombine.OP_UNION)
      // Now document re-records path 3 with a new remote path at x in [64, 80).
      remote.loadPathData(3, 0, rectPathData(64f, 0f, 80f, 16f))
      it.drawPath(3, 0f, 1f)
      it.endFrame()
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertTrue(layer.bounds.left >= 7)
    val reRecordedPx = pixelAt(layer, 72 - layer.bounds.left * 8, 8)
    assertEquals(0xFF, reRecordedPx[3])
  }

  @Test
  fun tweenPath_existingRemotePathAtOutId_preservesTweenedPathAcrossDrawPath() {
    val (remote, surface, ctx) = newFixture()
    remote.loadPathData(1, 0, rectPathData(0f, 0f, 16f, 16f))
    remote.loadPathData(2, 0, rectPathData(32f, 0f, 48f, 16f))
    // Stale remote path at outId = 3 at x in [0, 8).
    remote.loadPathData(3, 0, rectPathData(0f, 0f, 8f, 16f))
    ctx.use {
      applySolidColor(it, 0xFF00BBCC.toInt())
      it.tweenPath(3, 1, 2, 0.5f)
      it.drawPath(3, 0f, 1f)
      it.endFrame()
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    // Halfway tween between [0,16] and [32,48] is [16,32], disjoint from stale [0,8].
    assertTrue(layer.bounds.left >= 1)
    val tweenCenterPx = pixelAt(layer, 24 - layer.bounds.left * 8, 8)
    assertEquals(0xFF, tweenCenterPx[3])
  }

  @Test
  fun clipRect_nonFiniteCoordinates_leavesGridClipAndCompositorUnchanged() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "OK")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.clipRect(Float.NaN, 0f, 80f, 80f)
      it.clipRect(0f, Float.POSITIVE_INFINITY, 80f, 80f)
      assertEquals(CellRect(0, 0, metrics.columns, metrics.rows), surface.grid.currentClip)
      assertFalse(it.compositor.hasNonRectClip)
      it.drawTextRun(1, 0, 2, 0, 2, 8f, 32f, false)
      it.endFrame()
    }
    assertEquals("O", surface.buildFrame().grid[1, 1].grapheme)
  }

  @Test
  fun roundedClipRect_nonFiniteRadiiOrSize_leavesGridClipAndCompositorUnchanged() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "OK")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.roundedClipRect(80f, 80f, Float.NaN, 4f, 4f, 4f)
      it.roundedClipRect(Float.POSITIVE_INFINITY, 80f, 4f, 4f, 4f, 4f)
      assertEquals(CellRect(0, 0, metrics.columns, metrics.rows), surface.grid.currentClip)
      assertFalse(it.compositor.hasNonRectClip)
      it.drawTextRun(1, 0, 2, 0, 2, 8f, 32f, false)
      it.endFrame()
    }
    assertEquals("O", surface.buildFrame().grid[1, 1].grapheme)
  }

  @Test
  fun clipRect_validRectAndRestore_clipsNativeTextAndRestoresOnMatrixRestore() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "ABCDE")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.matrixSave()
      it.clipRect(0f, 0f, 16f, 16f)
      it.drawTextRun(1, 0, 5, 0, 5, 0f, 16f, false)
      it.matrixRestore()
      it.drawTextRun(1, 0, 5, 0, 5, 0f, 32f, false)
      it.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals("A", frame.grid[0, 0].grapheme)
    assertEquals("B", frame.grid[1, 0].grapheme)
    assertEquals(" ", frame.grid[2, 0].grapheme)
    assertEquals("E", frame.grid[4, 1].grapheme)
  }

  @Test
  fun drawShapes_roundRectOvalCircleArcSectorLine_rasterizeVisiblePixels() {
    val (_, surface, ctx) = newFixture()
    ctx.use {
      applySolidColor(it, 0xFFCC4422.toInt())
      it.drawRoundRect(0f, 0f, 24f, 24f, 4f, 4f)
      it.drawOval(32f, 0f, 56f, 24f)
      it.drawCircle(72f, 12f, 10f)
      it.drawArc(0f, 32f, 24f, 56f, 0f, 180f)
      it.drawSector(32f, 32f, 56f, 56f, 0f, 90f)
      it.drawLine(64f, 32f, 88f, 56f)
      it.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals(1, frame.graphicsLayers.size)
    assertTrue(hasAnyOpaquePixel(frame.graphicsLayers.single()))
  }

  @Test
  fun drawBitmap_fullAndSrcDstRect_rasterizesExactPixels() {
    val (remote, surface, ctx) = newFixture()
    val argb = IntArray(4) { 0xFF123456.toInt() }
    remote.mRemoteComposeState.cacheData(7, DecodedBitmap(2, 2, argb))
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt())
      it.drawBitmap(7, 0f, 0f, 16f, 16f)
      it.drawBitmap(7, 0, 0, 2, 2, 16, 0, 32, 16, 0)
      it.endFrame()
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    val rgba = pixelAt(layer, 4, 4)
    assertEquals(0x12, rgba[0])
    assertEquals(0x34, rgba[1])
    assertEquals(0x56, rgba[2])
    assertEquals(0xFF, rgba[3])
  }

  @Test
  fun drawBitmap_zeroAlphaSrcOver_skipsAllocation() {
    val (remote, surface, ctx) = newFixture()
    remote.mRemoteComposeState.cacheData(7, DecodedBitmap(2, 2, IntArray(4) { 0xFF123456.toInt() }))
    ctx.use {
      val bundle = PaintBundle()
      bundle.setColor(0x00FFFFFF)
      bundle.setAlpha(0f)
      it.replacePaint(bundle)
      it.drawBitmap(7, 0f, 0f, 16f, 16f)
      it.endFrame()
      assertFalse(it.compositor.hasBackgroundBackend)
    }
    assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
  }

  @Test
  fun drawMesh_coloredTriangle_rasterizesVisiblePixels() {
    val (_, surface, ctx) = newFixture()
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt())
      it.setMesh(
        meshId = 1,
        layout = 0,
        uCount = 2,
        vCount = 2,
        verts = floatArrayOf(0f, 0f, 40f, 0f, 20f, 32f),
        uv = FloatArray(0),
        colors = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt()),
        indices = intArrayOf(0, 1, 2),
      )
      it.drawMesh(1, 0, 0)
      it.endFrame()
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertTrue(hasAnyOpaquePixel(layer))
  }

  @Test
  fun drawTextOnPath_validPathAndNonFiniteOffsets_handlesValidAndGuardsInvalid() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Curve")
    remote.loadPathData(10, 0, linePathData(0f, 32f, 120f, 32f))
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.drawTextOnPath(1, 10, Float.NaN, 0f)
      assertFalse(it.compositor.hasBackgroundBackend)
      it.drawTextOnPath(1, 10, 0f, 0f)
      it.endFrame()
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertTrue(hasAnyOpaquePixel(layer))
  }

  @Test
  fun drawTextOnCircle_validAndNonPositiveRadius_handlesValidAndGuardsInvalid() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Ring")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.drawTextOnCircle(1, 60f, 60f, 0f, 0f, 0f, 0, 0)
      assertFalse(it.compositor.hasBackgroundBackend)
      it.drawTextOnCircle(1, 60f, 60f, 30f, 0f, 0f, 0, 0)
      it.endFrame()
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    assertTrue(hasAnyOpaquePixel(layer))
  }

  @Test
  fun matrixFromPath_validPath_concatenatesPathPositionTransform() {
    val (remote, surface, ctx) = newFixture()
    remote.loadPathData(1, 0, linePathData(0f, 0f, 64f, 0f))
    remote.loadText(2, "M")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.matrixFromPath(1, 0.5f, 0f, MatrixFromPath.POSITION_MATRIX_FLAG)
      it.drawTextRun(2, 0, 1, 0, 1, 0f, 16f, false)
      it.endFrame()
    }
    // Midpoint of (0,0)->(64,0) is x=32px -> col 4.
    assertEquals("M", surface.buildFrame().grid[4, 0].grapheme)
  }

  @Test
  fun clipPath_intersectRegion_clipsSubsequentDrawsAndForcesSkikoText() {
    val (remote, surface, ctx) = newFixture()
    remote.loadPathData(1, 0, rectPathData(0f, 0f, 40f, 32f))
    remote.loadText(2, "Clipped")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.clipPath(1, ClipPath.INTERSECT)
      assertTrue(it.compositor.hasNonRectClip)
      it.drawTextRun(2, 0, 7, 0, 7, 0f, 16f, false)
      it.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals(" ", frame.grid[0, 0].grapheme)
    assertEquals(1, frame.graphicsLayers.size)
  }

  @Test
  fun savePaint_nestedApplyAndRestore_isolatesColorChanges() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "A")
    remote.loadText(2, "B")
    ctx.use {
      applySolidColor(it, 0xFF111111.toInt(), textSize = 16f)
      it.savePaint()
      val inner = PaintBundle()
      inner.setColor(0xFF998877.toInt())
      it.applyPaint(inner)
      it.drawTextRun(1, 0, 1, 0, 1, 0f, 16f, false)
      it.restorePaint()
      it.restorePaint() // Stray extra restore at depth 0 is safe no-op.
      it.drawTextRun(2, 0, 1, 0, 1, 8f, 16f, false)
      it.endFrame()
    }
    val frame = surface.buildFrame()
    assertEquals(TerminalColor.Rgb(0xFF998877.toInt()), frame.grid[0, 0].fg)
    assertEquals(TerminalColor.Rgb(0xFF111111.toInt()), frame.grid[1, 0].fg)
  }

  @Test
  fun reset_afterSurfaceResetAndUnbalancedClips_clearsStateForNextFrame() {
    val (_, surface, ctx) = newFixture()
    ctx.use {
      applySolidColor(it, 0xFFFF0000.toInt())
      it.matrixSave()
      it.clipRect(0f, 0f, 32f, 32f)
      it.drawRect(0f, 0f, 32f, 32f)
      it.endFrame()
      assertEquals(1, surface.buildFrame().graphicsLayers.size)

      // Mimic TerminalDocumentPlayer: surface.reset() before paintContext.reset().
      surface.reset()
      it.reset()
      it.endFrame()
    }
    assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
  }

  @Test
  fun drawPath_reRecordedWithDifferentNanOpcode_resyncsAndUpdatesRenderedPixels() {
    val (remote, surface, ctx) = newFixture()
    val filledRect = rectPathData(0f, 0f, 40f, 32f)
    remote.loadPathData(1, 0, filledRect)
    ctx.use {
      applySolidColor(it, 0xFFFF0000.toInt())
      it.drawPath(1, 0f, 1f)
      it.endFrame()
      val frame1Layer = surface.buildFrame().graphicsLayers.single()
      assertEquals(0xFF, pixelAt(frame1Layer, 20 - frame1Layer.bounds.left * 8, 16)[3])

      // Same length & coordinates, but replace the 2nd LINE NaN verb with DONE -> 0-area segment.
      val truncated = filledRect.copyOf()
      truncated[8] = Utils.asNan(PathData.DONE)
      remote.loadPathData(1, 0, truncated)
      surface.reset()
      it.reset()
      applySolidColor(it, 0xFFFF0000.toInt())
      it.drawPath(1, 0f, 1f)
      it.endFrame()
    }
    assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
  }

  @Test
  fun combinePath_inPlaceXorAcrossReset_producesIdenticalPixelsEachFrame() {
    val (remote, surface, ctx) = newFixture()
    remote.loadPathData(10, 0, rectPathData(0f, 0f, 32f, 32f))
    remote.loadPathData(20, 0, rectPathData(16f, 0f, 48f, 32f))
    ctx.use {
      applySolidColor(it, 0xFF33AA55.toInt())
      it.combinePath(10, 10, 20, PathCombine.OP_XOR)
      it.drawPath(10, 0f, 1f)
      it.endFrame()
      val layer1 = surface.buildFrame().graphicsLayers.single()
      val px1 = layer1.copyRgbaPixels()
      assertEquals(0xFF, pixelAt(layer1, 8 - layer1.bounds.left * 8, 16)[3])
      assertEquals(0, pixelAt(layer1, 24 - layer1.bounds.left * 8, 16)[3])

      surface.reset()
      it.reset()
      applySolidColor(it, 0xFF33AA55.toInt())
      it.combinePath(10, 10, 20, PathCombine.OP_XOR)
      it.drawPath(10, 0f, 1f)
      it.endFrame()
      val layer2 = surface.buildFrame().graphicsLayers.single()
      assertEquals(layer1.bounds, layer2.bounds)
      assertTrue(px1.contentEquals(layer2.copyRgbaPixels()))
    }
  }

  @Test
  fun tweenPath_inPlaceAcrossReset_producesIdenticalPixelsEachFrame() {
    val (remote, surface, ctx) = newFixture()
    remote.loadPathData(10, 0, rectPathData(0f, 0f, 16f, 16f))
    remote.loadPathData(20, 0, rectPathData(32f, 0f, 48f, 16f))
    ctx.use {
      applySolidColor(it, 0xFF2288EE.toInt())
      it.tweenPath(10, 10, 20, 0.5f)
      it.drawPath(10, 0f, 1f)
      it.endFrame()
      val layer1 = surface.buildFrame().graphicsLayers.single()
      val px1 = layer1.copyRgbaPixels()

      surface.reset()
      it.reset()
      applySolidColor(it, 0xFF2288EE.toInt())
      it.tweenPath(10, 10, 20, 0.5f)
      it.drawPath(10, 0f, 1f)
      it.endFrame()
      val layer2 = surface.buildFrame().graphicsLayers.single()
      assertEquals(layer1.bounds, layer2.bounds)
      assertTrue(px1.contentEquals(layer2.copyRgbaPixels()))
    }
  }

  @Test
  fun drawLine_pathDashEffectWithUnsyncedStampPath_syncsStampAndRendersDashes() {
    val (remote, surface, ctx) = newFixture()
    remote.loadPathData(77, 0, rectPathData(-3f, -3f, 3f, 3f))
    remote.loadPathData(78, 0, rectPathData(-3f, -3f, 3f, 3f))
    ctx.use {
      val strokeBundle = PaintBundle()
      strokeBundle.setColor(0xFFFFFFFF.toInt())
      strokeBundle.setStyle(PaintBundle.STYLE_STROKE)
      strokeBundle.setStrokeWidth(2f)
      strokeBundle.setPathEffect(
        floatArrayOf(
          Float.fromBits(PaintPathEffects.PATH_DASH),
          Float.fromBits(77),
          24f,
          0f,
          Float.fromBits(0),
        ),
      )
      it.replacePaint(strokeBundle)
      it.drawLine(0f, 32f, 96f, 32f)

      val fillBundle = PaintBundle()
      fillBundle.setColor(0xFF00FF00.toInt())
      fillBundle.setStyle(PaintBundle.STYLE_FILL)
      fillBundle.setPathEffect(
        floatArrayOf(
          Float.fromBits(PaintPathEffects.PATH_DASH),
          Float.fromBits(78),
          24f,
          0f,
          Float.fromBits(0),
        ),
      )
      it.replacePaint(fillBundle)
      it.drawRect(0f, 64f, 64f, 96f)
      it.endFrame()
      assertTrue(it.compositor.paths.contains(77))
      assertTrue(it.compositor.paths.contains(78))
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    val lx = layer.bounds.left * 8
    val ly = layer.bounds.top * 16
    // Gap midpoint at x=12 must be transparent; stamp at x=24 must be opaque.
    assertEquals(0, pixelAt(layer, 12 - lx, 32 - ly)[3])
    assertEquals(0xFF, pixelAt(layer, 24 - lx, 32 - ly)[3])
  }

  @Test
  fun close_calledTwice_isIdempotentAndRejectsSubsequentDraws() {
    val (_, _, ctx) = newFixture()
    ctx.close()
    ctx.close()
    assertTrue(ctx.compositor.isClosed)
    assertFailsWith<IllegalStateException> { ctx.drawRect(0f, 0f, 16f, 16f) }
    assertFailsWith<IllegalStateException> { ctx.endFrame() }
    assertFailsWith<IllegalStateException> { ctx.reset() }
  }
}

class KittyHybridPaintContextPathLifecycleTest {
  @Test
  fun reset_derivedPathAbsentFromRemoteContext_evictsFromPathRegistry() {
    val (remote, surface, ctx) = newFixture()
    remote.loadPathData(10, 0, rectPathData(0f, 0f, 24f, 32f))
    remote.loadPathData(20, 0, rectPathData(24f, 0f, 48f, 32f))
    ctx.use {
      applySolidColor(it, 0xFFFF6600.toInt())
      it.combinePath(99, 10, 20, PathCombine.OP_UNION)
      it.drawPath(99, 0f, 1f)
      it.endFrame()
      assertEquals(1, surface.buildFrame().graphicsLayers.size)

      surface.reset()
      it.reset()
      assertFalse(it.compositor.paths.contains(99))
      applySolidColor(it, 0xFFFF6600.toInt())
      it.drawPath(99, 0f, 1f)
      it.endFrame()
    }
    assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
  }

  @Test
  fun drawTextOnCircle_followedByResetAndDrawPathMinValue_emitsZeroLayers() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Arc")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.drawTextOnCircle(1, 60f, 60f, 30f, 0f, 0f, 0, 0)
      it.endFrame()
      assertFalse(it.compositor.paths.contains(Int.MIN_VALUE))

      surface.reset()
      it.reset()
      applySolidColor(it, 0xFFFFFFFF.toInt())
      it.drawPath(Int.MIN_VALUE, 0f, 1f)
      it.endFrame()
    }
    assertTrue(surface.buildFrame().graphicsLayers.isEmpty())
  }

  @Test
  fun drawTextOnCircle_withDerivedPathAtMinValue_preservesDerivedPathPixels() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Arc")
    remote.loadPathData(10, 0, rectPathData(0f, 0f, 24f, 16f))
    remote.loadPathData(20, 0, rectPathData(24f, 0f, 48f, 16f))
    ctx.use {
      applySolidColor(it, 0xFF00CC44.toInt(), textSize = 16f)
      it.combinePath(Int.MIN_VALUE, 10, 20, PathCombine.OP_UNION)
      it.drawTextOnCircle(1, 100f, 100f, 24f, 0f, 0f, 0, 0)
      it.drawPath(Int.MIN_VALUE, 0f, 1f)
      it.endFrame()
      assertTrue(it.compositor.paths.contains(Int.MIN_VALUE))
    }
    val layer = surface.buildFrame().graphicsLayers.single()
    val lx = layer.bounds.left * 8
    val ly = layer.bounds.top * 16
    assertEquals(0xFF, pixelAt(layer, 36 - lx, 8 - ly)[3])
  }

  @Test
  fun drawRoundRect_thinBorderBelowHeaderText_staysOnBackgroundPlane() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Header")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.drawTextRun(1, 0, -1, 0, 0, 0f, 16f, false)

      val borderPaint = PaintBundle()
      borderPaint.setColor(0xFF38BDF8.toInt())
      borderPaint.setStyle(PaintBundle.STYLE_STROKE)
      borderPaint.setStrokeWidth(1f)
      it.replacePaint(borderPaint)
      it.drawRoundRect(0f, 16f, 160f, 144f, 8f, 8f)
      it.endFrame()
    }
    val layers = surface.buildFrame().graphicsLayers
    assertEquals(1, layers.size)
    assertEquals(HybridLayerCompositor.BACKGROUND_Z_INDEX, layers.single().zIndex)
  }

  @Test
  fun drawRoundRect_thinBorderOverlappingText_promotesToForegroundPlane() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Header")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.drawTextRun(1, 0, -1, 0, 0, 0f, 16f, false)

      val borderPaint = PaintBundle()
      borderPaint.setColor(0xFF38BDF8.toInt())
      borderPaint.setStyle(PaintBundle.STYLE_STROKE)
      borderPaint.setStrokeWidth(1f)
      it.replacePaint(borderPaint)
      it.drawRoundRect(0f, 0f, 160f, 64f, 8f, 8f)
      it.endFrame()
    }
    val layers = surface.buildFrame().graphicsLayers
    assertEquals(1, layers.size)
    assertEquals(HybridLayerCompositor.FOREGROUND_Z_INDEX, layers.single().zIndex)
  }

  @Test
  fun drawRoundRect_thickStrokeIntrudingIntoHeaderText_promotesToForegroundPlane() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Header")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.drawTextRun(1, 0, -1, 0, 0, 0f, 16f, false)

      val borderPaint = PaintBundle()
      borderPaint.setColor(0xFF38BDF8.toInt())
      borderPaint.setStyle(PaintBundle.STYLE_STROKE)
      borderPaint.setStrokeWidth(10f)
      it.replacePaint(borderPaint)
      it.drawRoundRect(0f, 16f, 160f, 144f, 8f, 8f)
      it.endFrame()
    }
    val layers = surface.buildFrame().graphicsLayers
    assertEquals(1, layers.size)
    assertEquals(HybridLayerCompositor.FOREGROUND_Z_INDEX, layers.single().zIndex)
  }

  @Test
  fun drawRect_subPixelStrokedHairline_isNotDropped() {
    val (_, surface, ctx) = newFixture()
    ctx.use {
      val hairlinePaint = PaintBundle()
      hairlinePaint.setColor(0xFF38BDF8.toInt())
      hairlinePaint.setStyle(PaintBundle.STYLE_STROKE)
      hairlinePaint.setStrokeWidth(1f)
      it.replacePaint(hairlinePaint)
      it.drawRect(8f, 32f, 120f, 32.25f)
      it.endFrame()
    }
    val layers = surface.buildFrame().graphicsLayers
    assertEquals(1, layers.size)
    assertTrue(hasAnyOpaquePixel(layers.single()))
  }

  @Test
  fun drawRoundRect_scaledThinStrokeIntrudingIntoHeaderText_promotesToForegroundPlane() {
    val (remote, surface, ctx) = newFixture()
    remote.loadText(1, "Header")
    ctx.use {
      applySolidColor(it, 0xFFFFFFFF.toInt(), textSize = 16f)
      it.drawTextRun(1, 0, -1, 0, 0, 0f, 16f, false)

      val borderPaint = PaintBundle()
      borderPaint.setColor(0xFF38BDF8.toInt())
      borderPaint.setStyle(PaintBundle.STYLE_STROKE)
      borderPaint.setStrokeWidth(2f)
      it.replacePaint(borderPaint)
      // Scale 5x -> 2f local stroke becomes 10px device stroke, intruding into row 0 header text.
      it.matrixScale(5f, 5f, 0f, 16f)
      it.drawRoundRect(0f, 16f, 32f, 32f, 1f, 1f)
      it.endFrame()
    }
    val layers = surface.buildFrame().graphicsLayers
    assertEquals(1, layers.size)
    assertEquals(HybridLayerCompositor.FOREGROUND_Z_INDEX, layers.single().zIndex)
  }

  @Test
  fun matrixScaleAndRotate_nanPivot_treatsAsOriginAndRejectsInfiniteOrNanFactors() {
    val (_, _, ctx) = newFixture()
    ctx.use {
      it.matrixScale(2f, 3f, Float.NaN, Float.NaN)
      assertEquals(Matrix2D.IDENTITY.scale(2f, 3f, 0f, 0f), it.currentMatrix)

      it.reset()
      it.matrixRotate(90f, Float.NaN, Float.NaN)
      assertEquals(Matrix2D.IDENTITY.rotate(90f, 0f, 0f), it.currentMatrix)

      // Negative controls: NaN scale/angle, partial-NaN pivot, or Infinite pivot remain no-ops.
      it.reset()
      it.matrixScale(Float.NaN, 2f, Float.NaN, Float.NaN)
      it.matrixScale(2f, 3f, Float.NaN, 10f)
      it.matrixScale(2f, 3f, 10f, Float.NaN)
      it.matrixScale(2f, 2f, Float.POSITIVE_INFINITY, 0f)
      it.matrixRotate(Float.NaN, Float.NaN, Float.NaN)
      it.matrixRotate(90f, Float.NaN, 10f)
      it.matrixRotate(90f, 10f, Float.NaN)
      it.matrixRotate(90f, Float.NEGATIVE_INFINITY, 0f)
      assertEquals(Matrix2D.IDENTITY, it.currentMatrix)
    }
  }

  @Test
  fun drawTextOnCircle_alignmentAndPlacement_rendersDistinctInkPositions() {
    fun renderCenterOfMassX(alignment: Int, placement: Int): Double {
      val wideMetrics =
        TerminalMetrics(columns = 32, rows = 16, cellPixelWidth = 8f, cellPixelHeight = 16f)
      val remote = TerminalRemoteContext()
      val surface = MutableTerminalSurface(wideMetrics.columns, wideMetrics.rows)
      val ctx = KittyHybridPaintContext(remote, wideMetrics, surface)
      remote.loadText(1, "HELLO")
      ctx.use {
        applySolidColor(it, 0xFFFF2222.toInt(), textSize = 18f)
        it.drawTextOnCircle(
          textId = 1,
          centerX = 128f,
          centerY = 128f,
          radius = 72f,
          startAngle = 270f,
          warpRadiusOffset = 0f,
          alignment = alignment,
          placement = placement,
        )
        it.endFrame()
      }
      val layer = surface.buildFrame().graphicsLayers.single()
      val rgba = layer.copyRgbaPixels()
      var sumX = 0.0
      var count = 0
      for (y in 0 until layer.pixelHeight) {
        for (x in 0 until layer.pixelWidth) {
          val alpha = rgba[(y * layer.pixelWidth + x) * 4 + 3].toInt() and 0xFF
          if (alpha > 32) {
            sumX += (layer.bounds.left * wideMetrics.cellPixelWidth) + x
            count++
          }
        }
      }
      assertTrue(
        count > 20,
        "Expected rendered ink pixels for alignment=$alignment placement=$placement",
      )
      return sumX / count
    }

    val startOutside =
      renderCenterOfMassX(
        DrawTextOnCircle.Alignment.START.ordinal,
        DrawTextOnCircle.Placement.OUTSIDE.ordinal,
      )
    val centerOutside =
      renderCenterOfMassX(
        DrawTextOnCircle.Alignment.CENTER.ordinal,
        DrawTextOnCircle.Placement.OUTSIDE.ordinal,
      )
    val endOutside =
      renderCenterOfMassX(
        DrawTextOnCircle.Alignment.END.ordinal,
        DrawTextOnCircle.Placement.OUTSIDE.ordinal,
      )
    val startInside =
      renderCenterOfMassX(
        DrawTextOnCircle.Alignment.START.ordinal,
        DrawTextOnCircle.Placement.INSIDE.ordinal,
      )

    // At 270 deg (top of circle): OUTSIDE sweeps clockwise (rightward), so START > CENTER > END.
    assertTrue(
      startOutside > centerOutside + 10.0,
      "startOutside=$startOutside centerOutside=$centerOutside",
    )
    assertTrue(
      centerOutside > endOutside + 10.0,
      "centerOutside=$centerOutside endOutside=$endOutside",
    )
    assertTrue(abs(centerOutside - 128.0) < 12.0, "centerOutside=$centerOutside")
    // INSIDE sweeps counter-clockwise (leftward), opposite of START+OUTSIDE.
    assertTrue(startInside < 128.0 - 10.0, "startInside=$startInside")
  }
}
