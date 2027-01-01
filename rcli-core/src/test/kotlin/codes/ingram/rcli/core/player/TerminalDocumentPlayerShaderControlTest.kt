package codes.ingram.rcli.core.player

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.ShaderData
import androidx.compose.remote.core.operations.TextData
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import kotlin.test.Test

class TerminalDocumentPlayerShaderControlTest {
  private fun encodeShaderDocument(shaderId: Int = 42, textId: Int = 43): ByteArray =
    encodeDocument { wb ->
      writeV8Header(wb, width = 100, height = 100)
      TextData.apply(
        wb,
        textId,
        "half4 main(float2 coord) { return half4(1.0, 0.0, 0.0, 1.0); }",
      )
      ShaderData.apply(wb, shaderId, textId, null, null, null)
    }

  private fun profileWithShaderSupport(
    supportLevel: SupportLevel,
    onPaint: (RemoteContext) -> Unit,
  ): TerminalProfile {
    val delegate = RecordingProfile()
    return object : TerminalProfile by delegate {
      override fun opcodeSupport(opcode: Int): SupportLevel =
        if (opcode == Operations.DATA_SHADER) supportLevel else delegate.opcodeSupport(opcode)

      override fun createPaintContext(
        context: RemoteContext,
        metrics: TerminalMetrics,
        surface: TerminalSurfaceWriter,
      ): PaintContext {
        onPaint(context)
        return delegate.createPaintContext(context, metrics, surface)
      }
    }
  }

  @Test
  fun load_profileSupportsDataShader_enablesShaderDataForPaint() {
    var observedContext: RemoteContext? = null
    val profile = profileWithShaderSupport(SupportLevel.SUPPORTED) { observedContext = it }
    val player = TerminalDocumentPlayer(profile = profile)
    player.setViewport(TerminalMetrics(columns = 20, rows = 10))
    player.load(encodeShaderDocument(shaderId = 42, textId = 43))
    player.renderFrame()

    val shader = checkNotNull(observedContext).getShader(42)
    assertThat(shader).isNotNull()
    assertThat(shader!!.shaderTextId).isEqualTo(43)
  }

  @Test
  fun load_profileDoesNotSupportDataShader_keepsShaderDataDisabled() {
    var observedContext: RemoteContext? = null
    val profile = profileWithShaderSupport(SupportLevel.UNSUPPORTED) { observedContext = it }
    val player = TerminalDocumentPlayer(profile = profile)
    player.setViewport(TerminalMetrics(columns = 20, rows = 10))
    player.load(encodeShaderDocument(shaderId = 42, textId = 43))
    player.renderFrame()

    assertThat(checkNotNull(observedContext).getShader(42)).isNull()
  }
}
