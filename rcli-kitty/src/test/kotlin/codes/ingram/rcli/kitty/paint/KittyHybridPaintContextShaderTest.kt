package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.operations.ShaderData
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import kotlin.test.Test

class KittyHybridPaintContextShaderTest {
  private val metrics =
    TerminalMetrics(columns = 10, rows = 4, cellPixelWidth = 8f, cellPixelHeight = 16f)

  @Test
  fun drawRect_validRuntimeShaderWithUpdatedUniform_rendersExpectedPixelsAcrossFrames() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val source =
      """
      uniform float uRed;
      half4 main(float2 coord) {
        return half4(uRed, 0.0, 1.0 - uRed, 1.0);
      }
      """
        .trimIndent()
    remote.loadText(10, source)
    remote.loadShader(50, ShaderData(50, 10, hashMapOf("uRed" to floatArrayOf(1.0f)), null, null))

    KittyHybridPaintContext(remote, metrics, surface).use { ctx ->
      val bundle = PaintBundle().apply { setShader(50) }
      ctx.replacePaint(bundle)
      ctx.drawRect(0f, 0f, 32f, 32f)
      ctx.endFrame()

      val rgba1 = surface.buildFrame().graphicsLayers.single().copyRgbaPixels()
      assertThat(rgba1[0].toInt() and 0xFF).isAtLeast(250)
      assertThat(rgba1[2].toInt() and 0xFF).isAtMost(4)

      // Next frame updates shader uniform while reusing cached RuntimeEffect.
      surface.reset()
      ctx.reset()
      remote.loadShader(50, ShaderData(50, 10, hashMapOf("uRed" to floatArrayOf(0.0f)), null, null))
      ctx.replacePaint(bundle)
      ctx.drawRect(0f, 0f, 32f, 32f)
      ctx.endFrame()

      val rgba2 = surface.buildFrame().graphicsLayers.single().copyRgbaPixels()
      assertThat(rgba2[0].toInt() and 0xFF).isAtMost(4)
      assertThat(rgba2[2].toInt() and 0xFF).isAtLeast(250)
      assertThat(ctx.runtimeShaders.cacheSize).isEqualTo(1)
    }
  }

  @Test
  fun drawRect_invalidRuntimeShader_fallsBackToSolidPaintColor() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    remote.loadText(10, "broken {{{ shader")
    remote.loadShader(51, ShaderData(51, 10, null, null, null))

    KittyHybridPaintContext(remote, metrics, surface).use { ctx ->
      val bundle =
        PaintBundle().apply {
          setColor(0xFF00CC44.toInt())
          setShader(51)
        }
      ctx.replacePaint(bundle)
      ctx.drawRect(0f, 0f, 16f, 16f)
      ctx.endFrame()

      val rgba = surface.buildFrame().graphicsLayers.single().copyRgbaPixels()
      assertThat(rgba[0].toInt() and 0xFF).isAtMost(4)
      assertThat(rgba[1].toInt() and 0xFF).isIn(200..208)
      assertThat(rgba[2].toInt() and 0xFF).isIn(64..72)
    }
  }

  @Test
  fun drawTextRun_activeRuntimeShader_routesToSkikoAndAppliesShaderFill() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    remote.loadText(10, "half4 main(float2 c) { return half4(1.0, 0.0, 0.0, 1.0); }")
    remote.loadText(20, "H")
    remote.loadShader(52, ShaderData(52, 10, null, null, null))

    KittyHybridPaintContext(remote, metrics, surface).use { ctx ->
      val bundle =
        PaintBundle().apply {
          setColor(0xFF0000FF.toInt())
          setTextSize(16f)
          setShader(52)
        }
      ctx.replacePaint(bundle)
      ctx.drawTextRun(20, 0, 1, 0, 1, 4f, 20f, false)
      ctx.endFrame()

      // Native terminal text cells should be untouched; glyph rendered via Skiko graphics layer.
      assertThat(surface.grid.get(0, 0).grapheme).isEqualTo(" ")
      val rgba = surface.buildFrame().graphicsLayers.single().copyRgbaPixels()
      var sawRedPixel = false
      for (i in rgba.indices step 4) {
        val r = rgba[i].toInt() and 0xFF
        val b = rgba[i + 2].toInt() and 0xFF
        val a = rgba[i + 3].toInt() and 0xFF
        if (a > 128 && r > 200 && b < 20) {
          sawRedPixel = true
          break
        }
      }
      assertThat(sawRedPixel).isTrue()
    }
  }

  @Test
  fun drawRect_setShaderZeroClearsActiveShader_restoresSolidPaintColor() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    remote.loadText(10, "half4 main(float2 c) { return half4(1.0, 0.0, 0.0, 1.0); }")
    remote.loadShader(53, ShaderData(53, 10, null, null, null))

    KittyHybridPaintContext(remote, metrics, surface).use { ctx ->
      ctx.replacePaint(
        PaintBundle().apply {
          setColor(0xFF0000FF.toInt())
          setShader(53)
        },
      )
      ctx.applyPaint(PaintBundle().apply { setShader(0) })
      ctx.drawRect(0f, 0f, 16f, 16f)
      ctx.endFrame()

      val rgba = surface.buildFrame().graphicsLayers.single().copyRgbaPixels()
      assertThat(rgba[0].toInt() and 0xFF).isAtMost(4)
      assertThat(rgba[2].toInt() and 0xFF).isAtLeast(250)
    }
  }
}
