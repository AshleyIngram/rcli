package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.creation.RemoteComposeContext
import androidx.compose.remote.creation.modifiers.GraphicsLayerModifier
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

internal const val BLEND_SRC_OVER_ID = 2107
internal const val BLEND_PLUS_ID = 2108
internal const val BLEND_DST_OUT_ID = 2109
internal const val BLEND_CLEAR_ID = 2110
internal const val CLIP_PATH_CANVAS_ID = 2111
internal const val GRAPHICS_LAYER_BOX_ID = 2112
internal const val ROTATED_LAYER_BOX_ID = 2113
internal const val LAYER_CARD_BG = 0xFF334155.toInt()

private const val BLEND_DST_CYAN = 0xDD38BDF8.toInt()
private const val BLEND_SRC_ROSE = 0xDDFB7185.toInt()

internal fun blendModesDocument(): ByteArray =
  build("Porter-Duff BlendModes") {
    page("Porter-Duff BlendModes", "Overlapping circles across 4 compositing modes") {
      gap()
      row(mod().fillMaxWidth().verticalWeight(1f)) {
        blendModeCard("SRC_OVER", CYAN, BLEND_SRC_OVER_ID, PaintBundle.BLEND_MODE_SRC_OVER)
        blendModeCard("PLUS", AMBER, BLEND_PLUS_ID, PaintBundle.BLEND_MODE_PLUS)
      }
      gap()
      row(mod().fillMaxWidth().verticalWeight(1f)) {
        blendModeCard("DST_OUT", VIOLET, BLEND_DST_OUT_ID, PaintBundle.BLEND_MODE_DST_OUT)
        blendModeCard("CLEAR", ROSE, BLEND_CLEAR_ID, PaintBundle.BLEND_MODE_CLEAR)
      }
    }
  }

internal fun clipPathAndLayersDocument(): ByteArray =
  build("ClipPath & GraphicsLayer") {
    page(
      "ClipPath & GraphicsLayer",
      "Non-rectangular clipPath mask & GraphicsLayer alpha/transform",
    ) {
      gap()
      row(mod().fillMaxWidth().verticalWeight(1f)) {
        cardCanvas("Diamond ClipPath", CYAN, CLIP_PATH_CANVAS_ID, "addClipPath(diamond)") { w, h ->
          drawDiamondClipMask(w, h)
        }
        graphicsLayerCard()
      }
    }
  }

private fun RemoteComposeContext.blendModeCard(
  title: String,
  accent: Int,
  canvasId: Int,
  blendMode: Int,
) =
  cardCanvas(title, accent, canvasId) { width, height ->
    val geometry = circleGeometry(width, height, radiusScale = 0.37f)
    val leftX = multiply(width, 0.38f)
    val rightX = multiply(width, 0.62f)

    writer.rcPaint
      .setStyle(PaintBundle.STYLE_FILL)
      .setBlendMode(PaintBundle.BLEND_MODE_SRC_OVER)
      .setColor(BLEND_DST_CYAN)
      .commit()
    drawCircle(leftX, geometry.centerY, geometry.radius)

    writer.rcPaint.setBlendMode(blendMode).setColor(BLEND_SRC_ROSE).commit()
    drawCircle(rightX, geometry.centerY, geometry.radius)

    writer.rcPaint.setBlendMode(PaintBundle.BLEND_MODE_SRC_OVER).commit()
  }

private fun RemoteComposeContext.drawDiamondClipMask(width: Float, height: Float) {
  val midX = multiply(width, 0.5f)
  val midY = multiply(height, 0.5f)
  val leftX = multiply(width, 0.08f)
  val rightX = multiply(width, 0.92f)
  val topY = multiply(height, 0.08f)
  val bottomY = multiply(height, 0.92f)

  val diamondPath = pathCreate(midX, topY)
  pathAppendLineTo(diamondPath, rightX, midY)
  pathAppendLineTo(diamondPath, midX, bottomY)
  pathAppendLineTo(diamondPath, leftX, midY)
  pathAppendClose(diamondPath)

  save()
  writer.addClipPath(diamondPath)
  val gradientColors = intArrayOf(CYAN, VIOLET, ROSE)
  writer.rcPaint
    .setStyle(PaintBundle.STYLE_FILL)
    .setLinearGradient(0f, 0f, width, height, gradientColors, null, 0)
    .commit()
  drawRect(0f, 0f, width, height)
  writer.rcPaint.setShader(0).setStyle(PaintBundle.STYLE_STROKE).setColor(AMBER).commit()
  drawCircle(midX, midY, circleGeometry(width, height, radiusScale = 0.30f).radius)
  restore()

  paint(CYAN)
  drawPath(diamondPath)
}

private fun RemoteComposeContext.graphicsLayerCard() =
  column(mod().horizontalWeight(1f).fillMaxHeight().card(EMERALD)) {
    demoText("GraphicsLayer", EMERALD, bold = true)
    gap()
    val alphaLayer =
      GraphicsLayerModifier().apply {
        setFloatAttribute(GraphicsLayerModifierOperation.ALPHA, 0.72f)
      }
    column(
      mod(GRAPHICS_LAYER_BOX_ID)
        .fillMaxWidth()
        .verticalWeight(1f)
        .then(alphaLayer)
        .card(AMBER, bg = LAYER_CARD_BG),
    ) {
      demoText("Alpha 0.72 Layer", AMBER, bold = true)
      // Wraps at 40 columns, where a visible overflow would draw over the card's border.
      demoText("Crisp composited text", FG_PRIMARY, overflow = CoreText.OVERFLOW_CLIP)
    }
    gap()
    val rotatedLayer =
      GraphicsLayerModifier().apply {
        setFloatAttribute(GraphicsLayerModifierOperation.ALPHA, 0.85f)
        setFloatAttribute(GraphicsLayerModifierOperation.ROTATION_Z, 4f)
        setFloatAttribute(GraphicsLayerModifierOperation.SCALE_X, 0.94f)
        setFloatAttribute(GraphicsLayerModifierOperation.SCALE_Y, 0.94f)
      }
    column(
      mod(ROTATED_LAYER_BOX_ID)
        .fillMaxWidth()
        .verticalWeight(1f)
        .then(rotatedLayer)
        .card(VIOLET, bg = LAYER_CARD_BG),
    ) {
      demoText("Rotate + Scale Layer", VIOLET, bold = true)
      demoText("Pure-JVM & Skiko", FG_MUTED)
    }
  }
