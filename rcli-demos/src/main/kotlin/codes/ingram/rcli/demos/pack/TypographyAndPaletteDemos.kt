package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.creation.Rc
import androidx.compose.remote.creation.RemoteComposeContext
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

internal const val TEXT_PATH_CANVAS_ID = 2501
internal const val MATERIAL_FALLBACK_LIGHT = 0xFFCBD5E1.toInt()
internal const val MATERIAL_FALLBACK_DARK = 0xFF1E293B.toInt()

internal fun sizedAndPathTextDocument(): ByteArray =
  build("Sized & Path Text") {
    val archTextId = textCreateId("REMOTE COMPOSE ARCH")
    val waveTextId = textCreateId("RCLI CURVED PATH")
    page("Sized & Path Text", "OSC 66 variable text scale + drawTextOnPath curves") {
      gap()
      column(mod().fillMaxWidth().card(CYAN)) {
        text("Display 32px Headline", mod(), CYAN, fontSize = 32f, fontWeight = 700f)
        text("Title 24px Subheading", mod(), EMERALD, fontSize = 24f, fontWeight = 700f)
        text("Body 16px — crisp native terminal typography", mod(), FG_PRIMARY, fontSize = 16f)
        text("Caption 12px — scaled down cleanly", mod(), FG_MUTED, fontSize = 12f)
      }
      gap()
      column(mod().fillMaxWidth().verticalWeight(1f).card(VIOLET)) {
        demoText("Text on Path", VIOLET, bold = true)
        clipCanvas(TEXT_PATH_CANVAS_ID) { width, height ->
          drawPathTextShowcase(width, height, archTextId, waveTextId)
        }
      }
    }
  }

internal fun materialPaletteDocument(): ByteArray =
  build("Material 3 Palette") {
    val surface =
      materialColor(Rc.AndroidColors.SYSTEM_SURFACE_LIGHT, Rc.AndroidColors.SYSTEM_SURFACE_DARK)
    val onSurface =
      materialColor(
        Rc.AndroidColors.SYSTEM_ON_SURFACE_LIGHT,
        Rc.AndroidColors.SYSTEM_ON_SURFACE_DARK,
      )
    val primary =
      materialColor(Rc.AndroidColors.SYSTEM_PRIMARY_LIGHT, Rc.AndroidColors.SYSTEM_PRIMARY_DARK)
    val onPrimary =
      materialColor(
        Rc.AndroidColors.SYSTEM_ON_PRIMARY_LIGHT,
        Rc.AndroidColors.SYSTEM_ON_PRIMARY_DARK,
      )
    val secondary =
      materialColor(Rc.AndroidColors.SYSTEM_SECONDARY_LIGHT, Rc.AndroidColors.SYSTEM_SECONDARY_DARK)
    val onSecondary =
      materialColor(
        Rc.AndroidColors.SYSTEM_ON_SECONDARY_LIGHT,
        Rc.AndroidColors.SYSTEM_ON_SECONDARY_DARK,
      )
    val tertiary =
      materialColor(Rc.AndroidColors.SYSTEM_TERTIARY_LIGHT, Rc.AndroidColors.SYSTEM_TERTIARY_DARK)
    val onTertiary =
      materialColor(
        Rc.AndroidColors.SYSTEM_ON_TERTIARY_LIGHT,
        Rc.AndroidColors.SYSTEM_ON_TERTIARY_DARK,
      )
    val error =
      materialColor(Rc.AndroidColors.SYSTEM_ERROR_LIGHT, Rc.AndroidColors.SYSTEM_ERROR_DARK)
    val onError =
      materialColor(Rc.AndroidColors.SYSTEM_ON_ERROR_LIGHT, Rc.AndroidColors.SYSTEM_ON_ERROR_DARK)

    root {
      column(mod().fillMaxSize().backgroundId(surface).padding(8, 16, 8, 16)) {
        text(
          "Material 3 SystemColorPalette",
          colorId = onSurface.toInt(),
          fontSize = FONT_PX,
          fontWeight = 700f,
        )
        text(
          "Live android.R.color.* tokens — press 't' to toggle Light / Dark",
          colorId = onSurface.toInt(),
          fontSize = FONT_PX,
        )
        gap()
        row(mod().fillMaxWidth().verticalWeight(1f).spacedBy(8f)) {
          materialSwatchCard("Primary", "system_primary", primary, onPrimary)
          materialSwatchCard("Secondary", "system_secondary", secondary, onSecondary)
        }
        gap()
        row(mod().fillMaxWidth().verticalWeight(1f).spacedBy(8f)) {
          materialSwatchCard("Tertiary", "system_tertiary", tertiary, onTertiary)
          materialSwatchCard("Error", "system_error", error, onError)
        }
      }
    }
  }

private fun RemoteComposeContext.drawPathTextShowcase(
  width: Float,
  height: Float,
  archTextId: Int,
  waveTextId: Int,
) {
  val archPath = pathCreate(multiply(width, 0.04f), multiply(height, 0.74f))
  pathAppendQuadTo(
    archPath,
    multiply(width, 0.27f),
    multiply(height, 0.20f),
    multiply(width, 0.48f),
    multiply(height, 0.74f),
  )
  paint(0xFF475569.toInt())
  drawPath(archPath)
  writer.rcPaint.setStyle(PaintBundle.STYLE_FILL).setColor(AMBER).setTextSize(FONT_PX).commit()
  drawTextOnPath(archTextId, archPath, 6f, -6f)

  val wavePath = pathCreate(multiply(width, 0.52f), multiply(height, 0.38f))
  pathAppendQuadTo(
    wavePath,
    multiply(width, 0.74f),
    multiply(height, 0.88f),
    multiply(width, 0.96f),
    multiply(height, 0.38f),
  )
  paint(0xFF334155.toInt())
  drawPath(wavePath)
  writer.rcPaint.setStyle(PaintBundle.STYLE_FILL).setColor(CYAN).setTextSize(FONT_PX).commit()
  drawTextOnPath(waveTextId, wavePath, 6f, -6f)
}

private fun RemoteComposeContext.materialColor(lightIdx: Short, darkIdx: Short): Short =
  writer.addThemedColor(
    "android",
    lightIdx,
    darkIdx,
    MATERIAL_FALLBACK_LIGHT,
    MATERIAL_FALLBACK_DARK,
  )

private fun RemoteComposeContext.materialSwatchCard(
  title: String,
  token: String,
  bgColorId: Short,
  fgColorId: Short,
) =
  column(mod().horizontalWeight(1f).fillMaxHeight().backgroundId(bgColorId).padding(8, 16, 8, 16)) {
    text(title, colorId = fgColorId.toInt(), fontSize = FONT_PX, fontWeight = 700f)
    text(token, colorId = fgColorId.toInt(), fontSize = FONT_PX)
  }
