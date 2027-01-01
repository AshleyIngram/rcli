package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.creation.RemoteComposeContext
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

internal const val AGSL_SHADER_CANVAS_ID = 2210
internal const val OFFSCREEN_STAMP_ID = 2211
internal const val TEXTURE_TILED_ID = 2212

private const val OFFSCREEN_TILE_PX = 32
private const val TILE_MODE_REPEAT: Short = 1
private const val FILTER_LINEAR: Short = 1
private const val MAX_ANISOTROPY_NONE: Short = 0

private val AGSL_WAVE_SHADER =
  """
  uniform float uTime;
  uniform float uWidth;
  uniform float uHeight;
  half4 main(float2 coord) {
    float2 uv = float2(coord.x / max(uWidth, 1.0), coord.y / max(uHeight, 1.0));
    float w1 = sin(uv.x * 8.0 + uTime * 2.2);
    float w2 = cos(uv.y * 6.0 - uTime * 1.7);
    float w3 = sin((uv.x + uv.y) * 6.0 + uTime);
    float v = (w1 + w2 + w3) / 6.0 + 0.5;
    return half4(0.18 + 0.72 * v, 0.25 + 0.55 * (1.0 - v), 0.55 + 0.40 * sin(v * 3.14), 1.0);
  }
  """
    .trimIndent()

internal fun agslShaderDocument(): ByteArray =
  build("AGSL Runtime Shader") {
    val timeExpr = floatExpression(RemoteContext.FLOAT_CONTINUOUS_SEC)
    val shaderId =
      writer
        .createShader(AGSL_WAVE_SHADER)
        .setFloatUniform("uTime", timeExpr)
        .setFloatUniform("uWidth", 640f)
        .setFloatUniform("uHeight", 384f)
        .commit()
    page("AGSL Runtime Shader", "Animated SkSL/AGSL plasma shader (Kitty/Skiko)") {
      gap()
      column(mod().fillMaxWidth().verticalWeight(1f).card(CYAN)) {
        demoText("Live AGSL Plasma (uTime)", CYAN, bold = true)
        clipCanvas(AGSL_SHADER_CANVAS_ID) { width, height ->
          writer.rcPaint
            .setStyle(PaintBundle.STYLE_FILL)
            .setColor(VIOLET)
            .setShader(shaderId)
            .commit()
          drawRect(0f, 0f, width, height)
          writer.rcPaint.setShader(0).commit()
        }
        demoText("Shader reset check", EMERALD)
      }
    }
  }

internal fun offscreenAndTextureDocument(): ByteArray =
  build("Offscreen & TextureShader") {
    val offscreenId = writer.createBitmap(OFFSCREEN_TILE_PX, OFFSCREEN_TILE_PX)
    page("Offscreen & TextureShader", "drawOnBitmap procedural tile + REPEAT TextureShader") {
      gap()
      row(mod().fillMaxWidth().verticalWeight(1f)) {
        cardCanvas("Offscreen Stamp", CYAN, OFFSCREEN_STAMP_ID, "drawOnBitmap(32x32)") { w, h ->
          renderProceduralTile(offscreenId)
          drawBitmap(offscreenId, 0f, 0f, w, h, "Procedural tile")
        }
        cardCanvas("Tiled TextureShader", AMBER, TEXTURE_TILED_ID, "REPEAT sampler") { w, h ->
          writer.rcPaint
            .setStyle(PaintBundle.STYLE_FILL)
            .setTextureShader(
              offscreenId,
              TILE_MODE_REPEAT,
              TILE_MODE_REPEAT,
              FILTER_LINEAR,
              MAX_ANISOTROPY_NONE,
            )
            .commit()
          drawRect(0f, 0f, w, h)
          writer.rcPaint.setShader(0).commit()
        }
      }
    }
  }

private fun RemoteComposeContext.renderProceduralTile(bitmapId: Int) {
  writer.drawOnBitmap(bitmapId)
  val tileF = OFFSCREEN_TILE_PX.toFloat()
  val half = tileF / 2f
  paint(BG_CANVAS, filled = true)
  drawRect(0f, 0f, tileF, tileF)
  paint(CYAN, filled = true)
  drawRect(0f, 0f, half, half)
  paint(ROSE, filled = true)
  drawRect(half, half, tileF, tileF)
  paint(AMBER, filled = true)
  drawCircle(half, half, tileF * 0.28f)
  writer.drawOnBitmap(0)
}
