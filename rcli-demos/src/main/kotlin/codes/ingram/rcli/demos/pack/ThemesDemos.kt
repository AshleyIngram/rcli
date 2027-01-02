package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.operations.ColorAttribute
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.layout.managers.FlowLayout
import androidx.compose.remote.core.operations.layout.modifiers.ShapeType
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import androidx.compose.remote.creation.RemoteComposeContext
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

/** Demo Pack 1 — Adaptive Light & Dark Themes category. */
internal object ThemesDemos {
  const val LIGHT_CANVAS_BG = 0xFFF8FAFC.toInt()
  const val DARK_CANVAS_BG = 0xFF0F172A.toInt()
  const val LIGHT_PRIMARY_FG = 0xFF0F172A.toInt()
  const val DARK_PRIMARY_FG = 0xFFF8FAFC.toInt()
  const val STATIC_BRAND_BG = 0xFF7C3AED.toInt()

  fun category(): Category {
    val id = "themes-adaptive-light-dark"
    val d = entry(id, "Adaptive Theme", "Live ColorTheme.", "theme,light,dark", ::adaptive)
    val material =
      entry(
        "themes-material-palette",
        "Material 3 Palette",
        "Android Material 3 SystemColorPalette Light & Dark tokens.",
        "theme,material,palette",
        ::materialPaletteDocument,
      )
    return Category("themes", "Themes", "Adaptive Light & Dark palettes.", listOf(d, material))
  }

  private fun adaptive() =
    build("Adaptive Light & Dark Theme") {
      val canvas = demoThemedColor(LIGHT_CANVAS_BG, DARK_CANVAS_BG)
      val cardBg = demoThemedColor(0xFFE2E8F0.toInt(), BG_CARD)
      val border = demoThemedColor(0xFF64748B.toInt(), CYAN)
      val accent = demoThemedColor(0xFF2563EB.toInt(), 0xFF0EA5E9.toInt())
      val fg = demoThemedColor(LIGHT_PRIMARY_FG, DARK_PRIMARY_FG)
      val muted = demoThemedColor(0xFF475569.toInt(), 0xFF94A3B8.toInt())
      val red = getColorAttribute(canvas.toInt(), ColorAttribute.COLOR_RED)
      val idx = floatExpression(red, AnimatedFloatExpression.ROUND)
      val modeId = textLookup(addStringList("Active Theme: DARK ", "Active Theme: LIGHT"), idx)
      val align = CoreText.TEXT_ALIGN_CENTER
      val style =
        addTextStyle(0xFFFFFFFF.toInt(), fontSize = FONT_PX, fontWeight = 700f, textAlign = align)
      root {
        column(mod().fillMaxSize().backgroundId(canvas).padding(8, 16, 8, 16)) {
          flow(mod().fillMaxWidth(), FlowLayout.SPACE_BETWEEN, FlowLayout.TOP) {
            box(mod().padding(0, 0, 8, 0)) { tText("Adaptive Theme", fg, bold = true) }
            cBox(mod().width(184).backgroundId(accent)) {
              text(
                modeId,
                modifier = mod().width(184).height(16),
                textStyleId = style,
                overflow = CoreText.OVERFLOW_VISIBLE,
              )
            }
          }
          gap()
          themeCards(cardBg, border, fg, muted)
        }
      }
    }
}

private fun RemoteComposeContext.tText(s: String, c: Short, bold: Boolean = false) =
  text(s, colorId = c.toInt(), fontSize = FONT_PX, fontWeight = if (bold) 700f else 400f)

private fun themedCard(bg: Short, b: Short) =
  mod()
    .horizontalWeight(1f)
    .fillMaxHeight()
    .backgroundId(bg)
    .dynamicBorder(1f, 8f, b, ShapeType.ROUNDED_RECTANGLE)
    .padding(8, 16, 8, 16)
    .spacedBy(16f)

private fun RemoteComposeContext.themeCards(bg: Short, border: Short, fg: Short, muted: Short) {
  row(mod().fillMaxWidth().verticalWeight(1f)) {
    column(themedCard(bg, border)) {
      tText("Themed Surface", fg, bold = true)
      tText("Adapts live to Light & Dark", muted)
    }
    column(themedCard(bg, border)) {
      tText("Static Brand Swatch", fg, bold = true)
      box(mod().background(ThemesDemos.STATIC_BRAND_BG).padding(8, 0, 8, 0)) {
        demoText("BRAND", 0xFFFFFFFF.toInt(), bold = true)
      }
    }
  }
}
