package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.paint.ColorFilterSpec
import codes.ingram.rcli.core.paint.GradientSpec
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class GradientSamplerTest {

  @Test
  fun sampleGradient_linearEvenStopsAndTileModes_interpolatesAndTilesPositiveAndNegative() {
    val red = 0xFFFF0000.toInt()
    val blue = 0xFF0000FF.toInt()

    val clamp = GradientSpec.Linear(listOf(red, blue), null, 0f, 0f, 100f, 0f, tileMode = 0)
    assertThat(GradientSampler.sampleGradient(clamp, -50.0, 0.0)).isEqualTo(red)
    assertThat(GradientSampler.sampleGradient(clamp, 50.0, 0.0)).isEqualTo(0xFF800080.toInt())
    assertThat(GradientSampler.sampleGradient(clamp, 150.0, 0.0)).isEqualTo(blue)

    val repeat = GradientSpec.Linear(listOf(red, blue), null, 0f, 0f, 100f, 0f, tileMode = 1)
    assertThat(GradientSampler.sampleGradient(repeat, 125.0, 0.0))
      .isEqualTo(GradientSampler.sampleGradient(clamp, 25.0, 0.0))
    assertThat(GradientSampler.sampleGradient(repeat, -25.0, 0.0))
      .isEqualTo(GradientSampler.sampleGradient(clamp, 75.0, 0.0))

    val mirror = GradientSpec.Linear(listOf(red, blue), null, 0f, 0f, 100f, 0f, tileMode = 2)
    assertThat(GradientSampler.sampleGradient(mirror, 125.0, 0.0))
      .isEqualTo(GradientSampler.sampleGradient(clamp, 75.0, 0.0))
    assertThat(GradientSampler.sampleGradient(mirror, -25.0, 0.0))
      .isEqualTo(GradientSampler.sampleGradient(clamp, 25.0, 0.0))

    val decal = GradientSpec.Linear(listOf(red, blue), null, 0f, 0f, 100f, 0f, tileMode = 3)
    assertThat(GradientSampler.sampleGradient(decal, -1.0, 0.0)).isEqualTo(0)
    assertThat(GradientSampler.sampleGradient(decal, 101.0, 0.0)).isEqualTo(0)
    assertThat(GradientSampler.sampleGradient(decal, 50.0, 0.0)).isEqualTo(0xFF800080.toInt())
  }

  @Test
  fun sampleGradient_customDuplicateNonMonotonicAndSingleStops_followsSkiaStopSemantics() {
    val red = 0xFFFF0000.toInt()
    val green = 0xFF00FF00.toInt()
    val blue = 0xFF0000FF.toInt()
    val custom =
      GradientSpec.Linear(
        colors = listOf(red, green, blue),
        stops = listOf(0.2f, 0.5f, 0.8f),
        startX = 0f,
        startY = 0f,
        endX = 100f,
        endY = 0f,
        tileMode = 0,
      )
    assertThat(GradientSampler.sampleGradient(custom, 10.0, 0.0)).isEqualTo(red)
    assertThat(GradientSampler.sampleGradient(custom, 50.0, 0.0)).isEqualTo(green)
    assertThat(GradientSampler.sampleGradient(custom, 90.0, 0.0)).isEqualTo(blue)

    // Duplicate stop produces a hard-edge transition at 0.5.
    val hardEdge =
      GradientSpec.Linear(
        colors = listOf(red, red, blue, blue),
        stops = listOf(0f, 0.5f, 0.5f, 1f),
        startX = 0f,
        startY = 0f,
        endX = 100f,
        endY = 0f,
        tileMode = 0,
      )
    assertThat(GradientSampler.sampleGradient(hardEdge, 49.0, 0.0)).isEqualTo(red)
    assertThat(GradientSampler.sampleGradient(hardEdge, 51.0, 0.0)).isEqualTo(blue)

    // Non-monotonic stops clamp each stop up to the previous stop: [0.0, 0.75, 0.25, 1.0] ->
    // [0.0, 0.75, 0.75, 1.0].
    val nonMonotonic =
      GradientSpec.Linear(
        colors = listOf(red, green, blue, 0xFFFFFFFF.toInt()),
        stops = listOf(0.0f, 0.75f, 0.25f, 1.0f),
        startX = 0f,
        startY = 0f,
        endX = 100f,
        endY = 0f,
        tileMode = 0,
      )
    // At t = 0.375 (midpoint of [0.0, 0.75]), interpolates red -> green (not short-circuited).
    assertThat(GradientSampler.sampleGradient(nonMonotonic, 37.5, 0.0))
      .isEqualTo(0xFF808000.toInt())
    // At t = 0.875 (midpoint of [0.75, 1.0]), interpolates blue -> white.
    assertThat(GradientSampler.sampleGradient(nonMonotonic, 87.5, 0.0))
      .isEqualTo(0xFF8080FF.toInt())

    // Single-color gradient returns its only stop; degenerate zero-length returns last stop.
    val single = GradientSpec.Linear(listOf(green), null, 0f, 0f, 100f, 0f, tileMode = 0)
    assertThat(GradientSampler.sampleGradient(single, 50.0, 0.0)).isEqualTo(green)
    val degenerate = GradientSpec.Linear(listOf(red, blue), null, 10f, 10f, 10f, 10f, tileMode = 0)
    assertThat(GradientSampler.sampleGradient(degenerate, 50.0, 50.0)).isEqualTo(blue)
  }

  @Test
  fun sampleGradient_radialAndTwoPointRadial_interpolatesByRadiusAndHandlesOutsideCone() {
    val white = 0xFFFFFFFF.toInt()
    val black = 0xFF000000.toInt()

    val radial = GradientSpec.Radial(listOf(white, black), null, 50f, 50f, 50f, tileMode = 0)
    assertThat(GradientSampler.sampleGradient(radial, 50.0, 50.0)).isEqualTo(white)
    assertThat(GradientSampler.sampleGradient(radial, 75.0, 50.0)).isEqualTo(0xFF808080.toInt())
    assertThat(GradientSampler.sampleGradient(radial, 120.0, 50.0)).isEqualTo(black)

    // Degenerate zero-radius radial returns last stop.
    val zeroRadial = GradientSpec.Radial(listOf(white, black), null, 50f, 50f, 0f, tileMode = 0)
    assertThat(GradientSampler.sampleGradient(zeroRadial, 50.0, 50.0)).isEqualTo(black)

    // Concentric two-point radial from radius 10 to radius 30.
    val concentric =
      GradientSpec.TwoPointRadial(
        colors = listOf(white, black),
        stops = null,
        startX = 0f,
        startY = 0f,
        startRadius = 10f,
        endX = 0f,
        endY = 0f,
        endRadius = 30f,
        tileMode = 0,
      )
    assertThat(GradientSampler.sampleGradient(concentric, 20.0, 0.0)).isEqualTo(0xFF808080.toInt())
    assertThat(GradientSampler.sampleGradient(concentric, 30.0, 0.0)).isEqualTo(black)

    // Non-concentric conical gradient (|cd| = 20 > |dr| = 10): points behind the cone return 0.
    val conical =
      GradientSpec.TwoPointRadial(
        colors = listOf(white, black),
        stops = null,
        startX = 0f,
        startY = 0f,
        startRadius = 0f,
        endX = 20f,
        endY = 0f,
        endRadius = 10f,
        tileMode = 0,
      )
    assertThat(GradientSampler.sampleGradient(conical, -10.0, 0.0)).isEqualTo(0)
    assertThat(GradientSampler.sampleGradient(conical, 10.0, 0.0)).isNotEqualTo(0)

    // Linear-equation branch (a == 0 when |cd| == |dr| = 10): point inside half-plane vs outside.
    val tangentCone =
      GradientSpec.TwoPointRadial(
        colors = listOf(white, black),
        stops = null,
        startX = 0f,
        startY = 0f,
        startRadius = 0f,
        endX = 10f,
        endY = 0f,
        endRadius = 10f,
        tileMode = 0,
      )
    assertThat(GradientSampler.sampleGradient(tangentCone, -10.0, 0.0)).isEqualTo(0)
    assertThat(GradientSampler.sampleGradient(tangentCone, 10.0, 0.0)).isEqualTo(0xFF808080.toInt())
  }

  @Test
  fun sampleGradient_sweepGradient_interpolatesAllFourQuadrantsAndRejectsNonFinite() {
    val red = 0xFFFF0000.toInt()
    val green = 0xFF00FF00.toInt()
    val blue = 0xFF0000FF.toInt()
    val white = 0xFFFFFFFF.toInt()
    val sweep =
      GradientSpec.Sweep(
        colors = listOf(red, green, blue, white, red),
        stops = listOf(0f, 0.25f, 0.5f, 0.75f, 1f),
        centerX = 0f,
        centerY = 0f,
      )

    assertThat(GradientSampler.sampleGradient(sweep, 10.0, 0.0)).isEqualTo(red)
    assertThat(GradientSampler.sampleGradient(sweep, 0.0, 10.0)).isEqualTo(green)
    assertThat(GradientSampler.sampleGradient(sweep, -10.0, 0.0)).isEqualTo(blue)
    assertThat(GradientSampler.sampleGradient(sweep, 0.0, -10.0)).isEqualTo(white)
    // Negative control: non-finite coordinates yield transparent 0.
    assertThat(GradientSampler.sampleGradient(sweep, Double.NaN, 0.0)).isEqualTo(0)
  }

  @Test
  fun sampleEffectiveColor_alphaAndColorFilter_modulatesAndTintsGradientOutput() {
    val spec =
      GradientSpec.Linear(
        colors = listOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
        stops = null,
        startX = 0f,
        startY = 0f,
        endX = 100f,
        endY = 0f,
        tileMode = 0,
      )
    val tintedPaint =
      PaintState(
        gradient = spec,
        alpha = 0.5f,
        colorFilter = ColorFilterSpec(0xFF00FF00.toInt(), PaintBundle.BLEND_MODE_SRC_IN),
      )
    val sampled = GradientSampler.sampleEffectiveColor(tintedPaint, 50.0, 0.0)
    assertThat(sampled).isEqualTo(TerminalColor.Rgb(0x8000FF00.toInt()))

    // Negative control: alpha = 0f returns null.
    val invisible = PaintState(gradient = spec, alpha = 0f)
    assertThat(GradientSampler.sampleEffectiveColor(invisible, 50.0, 0.0)).isNull()
  }

  @Test
  fun drawRect_translatedAndTranslucentGradient_mapsLocalCoordinatesAndBlendsBackdrop() {
    val metrics = TerminalMetrics(columns = 4, rows = 2, cellPixelWidth = 8f, cellPixelHeight = 16f)
    val context = TerminalRemoteContext()
    val surface = GradientTestSurfaceWriter(4, 2)
    val paint = StandardPaintContext(context, metrics, surface)

    // White backdrop on row 0, including a wide CJK grapheme spanning cols 1..2.
    val white = TerminalColor.Rgb(0xFFFFFFFF.toInt())
    val bgBundle = PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) }
    paint.applyPaint(bgBundle)
    paint.drawRect(0f, 0f, 32f, 16f)
    surface.grid[1, 0] =
      Cell(grapheme = "界", fg = TerminalColor.Default, bg = white, displayWidth = 2)

    // Translated translucent red-to-transparent horizontal gradient across cols 1..3.
    paint.save()
    paint.translate(8f, 0f)
    val gradBundle =
      PaintBundle().apply {
        setLinearGradient(intArrayOf(0x80FF0000.toInt(), 0x00FF0000), 0, null, 0f, 0f, 24f, 0f, 0)
      }
    paint.applyPaint(gradBundle)
    paint.drawRect(0f, 0f, 24f, 16f)
    paint.restore()

    // Col 0 untouched white backdrop.
    assertThat(surface.grid[0, 0].bg).isEqualTo(white)
    // Col 1 & Col 2 both preserved the white backdrop under the wide grapheme before blending.
    val c1 = surface.grid[1, 0].bg as TerminalColor.Rgb
    val c2 = surface.grid[2, 0].bg as TerminalColor.Rgb
    val c3 = surface.grid[3, 0].bg as TerminalColor.Rgb
    assertThat(c1.red).isEqualTo(255)
    assertThat(c2.red).isEqualTo(255)
    assertThat(c1.green).isLessThan(c2.green)
    assertThat(c2.green).isLessThan(c3.green)
    assertThat(c3.green).isLessThan(255)
  }

  @Test
  fun drawRect_fillAndStrokeClippedRotatedAndDecalGradient_respectsStyleClipTransformAndDecal() {
    val metrics = TerminalMetrics(columns = 6, rows = 4, cellPixelWidth = 8f, cellPixelHeight = 16f)
    val context = TerminalRemoteContext()
    val surface = GradientTestSurfaceWriter(6, 4)
    val paint = StandardPaintContext(context, metrics, surface)

    // STYLE_FILL_AND_STROKE with linear gradient clipped to cols 0..3, rows 0..3.
    paint.save()
    paint.clipRect(0f, 0f, 24f, 48f)
    paint.applyPaint(
      PaintBundle().apply {
        setStyle(PaintBundle.STYLE_FILL_AND_STROKE)
        setLinearGradient(
          intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
          0,
          null,
          0f,
          0f,
          32f,
          0f,
          0,
        )
      },
    )
    paint.drawRect(0f, 0f, 32f, 48f)
    paint.restore()

    assertThat(surface.grid[0, 0].grapheme).isEqualTo("┌")
    val leftBg = surface.grid[0, 0].bg as TerminalColor.Rgb
    val midBg = surface.grid[2, 1].bg as TerminalColor.Rgb
    assertThat(leftBg.red).isGreaterThan(midBg.red)
    assertThat(midBg.blue).isGreaterThan(leftBg.blue)
    // Clipped column 3 remains untouched.
    assertThat(surface.grid[3, 0]).isEqualTo(Cell.EMPTY)

    // Rotated 90° horizontal gradient becomes vertical along rows 0..3 at col 4.
    paint.save()
    paint.translate(40f, 0f)
    paint.matrixRotate(90f, 0f, 0f)
    paint.applyPaint(
      PaintBundle().apply {
        setStyle(PaintBundle.STYLE_FILL)
        setLinearGradient(
          intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt()),
          0,
          null,
          0f,
          0f,
          64f,
          0f,
          0,
        )
      },
    )
    paint.drawRect(0f, 0f, 64f, 8f)
    paint.restore()

    val topRot = surface.grid[4, 0].bg as TerminalColor.Rgb
    val botRot = surface.grid[4, 3].bg as TerminalColor.Rgb
    assertThat(topRot.red).isGreaterThan(botRot.red)
    assertThat(botRot.green).isGreaterThan(topRot.green)

    // TILE_DECAL leaves cells outside [0, 1] untouched.
    val backdrop = TerminalColor.Rgb(0xFF112233.toInt())
    surface.grid[5, 0] = Cell(grapheme = " ", bg = backdrop)
    surface.grid[5, 3] = Cell(grapheme = " ", bg = backdrop)
    paint.applyPaint(
      PaintBundle().apply {
        setStyle(PaintBundle.STYLE_FILL)
        setLinearGradient(
          intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
          0,
          null,
          40f,
          0f,
          40f,
          16f,
          3,
        )
      },
    )
    paint.drawRect(40f, 0f, 48f, 64f)
    assertThat(surface.grid[5, 0].bg).isNotEqualTo(backdrop)
    assertThat(surface.grid[5, 3].bg).isEqualTo(backdrop)
  }

  private class GradientTestSurfaceWriter(columns: Int, rows: Int) : TerminalSurfaceWriter {
    override val grid: CellGrid = CellGrid(columns, rows)
    private var cursorState: CursorState? = null

    override fun setCursor(cursor: CursorState?) {
      cursorState = cursor
    }

    override fun addGraphicsLayer(layer: GraphicsLayer) = Unit

    override fun buildFrame(): TerminalFrame =
      TerminalFrame(grid.snapshot(), emptyList(), cursorState)
  }
}
