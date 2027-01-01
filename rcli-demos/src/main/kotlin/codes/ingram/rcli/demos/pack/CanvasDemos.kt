package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import androidx.compose.remote.creation.RemoteComposeContext
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

private const val TRACK_COLOR = 0xFF334155.toInt()
private const val SPARKLINE_POINT_COUNT = 10

/** Demo Pack 2a — Canvas, Paths & Charts category. */
internal object CanvasDemos {
  const val PIE_CANVAS_ID = 2101
  const val RINGS_CANVAS_ID = 2102
  const val SPARK_CANVAS_ID = 2103
  const val BEZIER_CANVAS_ID = 2104
  const val ROTATED_CANVAS_ID = 2105
  const val CLIPPED_CANVAS_ID = 2106

  fun category(): Category {
    val pieAndRingsEntry =
      entry(
        "canvas-pie-and-rings",
        "Pie Chart & Rings",
        "Braille pie sectors & concentric progress rings.",
        "canvas,pie",
        ::pieAndRings,
      )
    val sparklineAndBezierEntry =
      entry(
        "canvas-sparkline-and-bezier",
        "Sparkline & Bezier",
        "Live animated sparkline & quad/cubic Bezier paths.",
        "canvas,paths",
        ::sparklineAndBezier,
      )
    val transformsAndClipEntry =
      entry(
        "canvas-transforms-and-clip",
        "Transforms & Clipping",
        "Animated matrix rotation, clipRect bounds & translucent fills.",
        "canvas,transforms,clip",
        ::transformsAndClip,
      )
    val blendModesEntry =
      entry(
        "canvas-blend-modes",
        "Porter-Duff BlendModes",
        "Overlapping shapes composited with SRC_OVER, PLUS, DST_OUT & CLEAR.",
        "canvas,compositing,blend",
        ::blendModesDocument,
      )
    val clipPathAndLayersEntry =
      entry(
        "canvas-clip-path-and-layers",
        "ClipPath & GraphicsLayer",
        "Diamond clipPath mask alongside alpha & transformed GraphicsLayer cards.",
        "canvas,clip,graphics-layer",
        ::clipPathAndLayersDocument,
      )
    return Category(
      id = "canvas",
      title = "Canvas, Paths & Charts",
      description = "Charts, rings, curves, blend modes & layers.",
      children =
        listOf(
          pieAndRingsEntry,
          sparklineAndBezierEntry,
          transformsAndClipEntry,
          blendModesEntry,
          clipPathAndLayersEntry,
        ),
    )
  }

  private fun pieAndRings(): ByteArray =
    build("Pie Chart & Rings") {
      page("Pie Chart & Rings", "Braille drawSector pie & drawArc gauges") {
        gap()
        row(mod().fillMaxWidth().verticalWeight(1f)) {
          cardCanvas("Resource Pie", CYAN, PIE_CANVAS_ID, "40% 25% 20% 15%") { width, height ->
            drawPie(width, height)
          }
          cardCanvas("Progress Rings", EMERALD, RINGS_CANVAS_ID, footer = "C:80 M:65 I:45") {
            width,
            height ->
            drawRings(width, height)
          }
        }
      }
    }

  private fun sparklineAndBezier(): ByteArray =
    build("Sparkline & Bezier") {
      page("Sparkline & Bezier", "Live sparkline + quad/cubic curves") {
        gap()
        column(mod().fillMaxWidth().verticalWeight(1f).card(CYAN)) {
          demoText("Live Sparkline", CYAN, bold = true)
          clipCanvas(SPARK_CANVAS_ID) { width, height -> drawSparkline(width, height) }
        }
        gap()
        column(mod().fillMaxWidth().verticalWeight(1f).card(VIOLET)) {
          demoText("Quad & Cubic Bezier", VIOLET, bold = true)
          clipCanvas(BEZIER_CANVAS_ID) { width, height -> drawBeziers(width, height) }
        }
      }
    }

  private fun transformsAndClip(): ByteArray =
    build("Transforms & Clipping") {
      page("Transforms & Clipping", "Animated matrixRotate + clipRect translucent layers") {
        gap()
        row(mod().fillMaxWidth().verticalWeight(1f)) {
          cardCanvas("Rotated Rotor", CYAN, ROTATED_CANVAS_ID, "matrixRotate(t)") { width, height ->
            drawRotatedRotor(width, height)
          }
          cardCanvas("Clipped Layers", ROSE, CLIPPED_CANVAS_ID, "clipRect + alpha") { width, height
            ->
            drawClippedLayers(width, height)
          }
        }
      }
    }
}

private fun RemoteComposeContext.drawPie(width: Float, height: Float) {
  val geometry = circleGeometry(width, height)
  val startAngles = floatArrayOf(-90f, 54f, 144f, 216f)
  val sweepAngles = floatArrayOf(144f, 90f, 72f, 54f)
  val sliceColors = intArrayOf(CYAN, EMERALD, AMBER, ROSE)
  for (index in startAngles.indices) {
    paint(sliceColors[index], filled = true)
    drawCenteredArc(geometry, geometry.radius, startAngles[index], sweepAngles[index], true)
  }
}

private fun RemoteComposeContext.drawRings(width: Float, height: Float) {
  val geometry = circleGeometry(width, height)
  paint(TRACK_COLOR)
  drawCircle(geometry.centerX, geometry.centerY, geometry.radius)
  val radiusScales = floatArrayOf(0.96f, 0.70f, 0.44f)
  val sweepAngles = floatArrayOf(288f, 234f, 162f)
  val ringColors = intArrayOf(CYAN, EMERALD, AMBER)
  for (index in radiusScales.indices) {
    paint(ringColors[index])
    val ringRadius = multiply(geometry.radius, radiusScales[index])
    drawCenteredArc(geometry, ringRadius, startAngle = -90f, sweepAngle = sweepAngles[index])
  }
}

private fun RemoteComposeContext.drawSparkline(width: Float, height: Float) {
  val midY = multiply(height, 0.5f)
  val amplitude = multiply(height, 0.36f)
  paint(TRACK_COLOR)
  drawLine(0f, midY, width, midY)
  var pathId = -1
  var pointX = 0f
  var pointY = midY
  for (step in 0 until SPARKLINE_POINT_COUNT) {
    pointX = multiply(width, (step + 0.5f) / SPARKLINE_POINT_COUNT)
    val phase =
      floatExpression(
        RemoteContext.FLOAT_CONTINUOUS_SEC,
        1.5f,
        AnimatedFloatExpression.MUL,
        step * 0.65f,
        AnimatedFloatExpression.ADD,
      )
    pointY =
      floatExpression(
        midY,
        phase,
        AnimatedFloatExpression.SIN,
        amplitude,
        AnimatedFloatExpression.MUL,
        AnimatedFloatExpression.ADD,
      )
    if (step == 0) pathId = pathCreate(pointX, pointY) else pathAppendLineTo(pathId, pointX, pointY)
  }
  paint(CYAN)
  drawPath(pathId)
  paint(AMBER, filled = true)
  drawCircle(pointX, pointY, 6f)
}

private fun RemoteComposeContext.drawBeziers(width: Float, height: Float) {
  val startX = multiply(width, 0.05f)
  val endX = multiply(width, 0.95f)
  val baselineY = multiply(height, 0.80f)
  val quadPathId = pathCreate(startX, baselineY)
  pathAppendQuadTo(quadPathId, multiply(width, 0.5f), multiply(height, 0.05f), endX, baselineY)
  paint(EMERALD)
  drawPath(quadPathId)

  val cubicPathId = pathCreate(startX, multiply(height, 0.20f))
  writer.pathAppendCubicTo(
    cubicPathId,
    multiply(width, 0.35f),
    multiply(height, 0.95f),
    multiply(width, 0.65f),
    multiply(height, 0.05f),
    endX,
    baselineY,
  )
  paint(VIOLET)
  drawPath(cubicPathId)

  paint(ROSE, filled = true)
  drawCircle(startX, baselineY, 4f)
  drawCircle(endX, baselineY, 4f)
}

private const val ROTOR_DEGREES_PER_SEC = 45f
private const val TRANSLUCENT_CYAN = 0x8838BDF8.toInt()
private const val TRANSLUCENT_ROSE = 0x88FB7185.toInt()
private const val TRANSLUCENT_AMBER = 0x88FBBF24.toInt()

private fun RemoteComposeContext.drawRotatedRotor(width: Float, height: Float) {
  val geometry = circleGeometry(width, height, radiusScale = 0.42f)
  paint(TRACK_COLOR)
  drawCircle(geometry.centerX, geometry.centerY, geometry.radius)

  val angle =
    floatExpression(
      RemoteContext.FLOAT_CONTINUOUS_SEC,
      ROTOR_DEGREES_PER_SEC,
      AnimatedFloatExpression.MUL,
    )
  val bladeColors = intArrayOf(CYAN, EMERALD, AMBER, ROSE)
  val tipOffset = multiply(geometry.radius, 0.90f)
  val bladeTop = floatExpression(geometry.centerY, tipOffset, AnimatedFloatExpression.SUB)
  val hubRadius = multiply(geometry.radius, 0.24f)

  save()
  rotate(angle, geometry.centerX, geometry.centerY)
  for (index in bladeColors.indices) {
    if (index > 0) rotate(90f, geometry.centerX, geometry.centerY)
    paint(bladeColors[index])
    drawLine(geometry.centerX, geometry.centerY, geometry.centerX, bladeTop)
    paint(bladeColors[index], filled = true)
    drawCircle(geometry.centerX, bladeTop, 6f)
  }
  restore()

  paint(TRANSLUCENT_CYAN, filled = true)
  drawCircle(geometry.centerX, geometry.centerY, hubRadius)
}

private fun RemoteComposeContext.drawClippedLayers(width: Float, height: Float) {
  val clipLeft = multiply(width, 0.14f)
  val clipTop = multiply(height, 0.14f)
  val clipRight = multiply(width, 0.86f)
  val clipBottom = multiply(height, 0.86f)
  val radius =
    floatExpression(
      width,
      height,
      AnimatedFloatExpression.MIN,
      0.34f,
      AnimatedFloatExpression.MUL,
    )

  save()
  clipRect(clipLeft, clipTop, clipRight, clipBottom)
  paint(TRANSLUCENT_CYAN, filled = true)
  drawCircle(multiply(width, 0.34f), multiply(height, 0.42f), radius)
  paint(TRANSLUCENT_ROSE, filled = true)
  drawCircle(multiply(width, 0.66f), multiply(height, 0.42f), radius)
  paint(TRANSLUCENT_AMBER, filled = true)
  drawCircle(multiply(width, 0.50f), multiply(height, 0.66f), radius)
  restore()

  paint(FG_MUTED)
  drawRect(clipLeft, clipTop, clipRight, clipBottom)
}
