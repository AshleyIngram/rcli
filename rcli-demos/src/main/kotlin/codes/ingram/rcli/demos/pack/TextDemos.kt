package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.layout.managers.RowLayout
import androidx.compose.remote.creation.RemoteComposeContext
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

/** Demo Pack 1 — Text & Typography category. */
internal object TextDemos {
  fun category(): Category {
    val wId = "text-wrapping-and-ellipsis"
    val uId = "text-unicode-and-styles"
    val d1 = entry(wId, "Wrapping & Ellipsis", "Wrap & ellipsis.", "text,wrapping", ::wrap)
    val d2 = entry(uId, "Unicode & Styles", "CJK, emoji & SGR.", "text,unicode", ::unicode)
    val d3 =
      entry(
        "text-sizing-and-path",
        "Sized & Path Text",
        "OSC 66 variable text scale & drawTextOnPath curves.",
        "text,sizing,path",
        ::sizedAndPathTextDocument,
      )
    return Category(
      "text",
      "Text & Typography",
      "Wrapping, sizing, path text & styles.",
      listOf(d1, d2, d3),
    )
  }

  private fun wrap() =
    build("Wrapping & Ellipsis") {
      val para =
        "RemoteCompose renders responsive multi-line terminal paragraphs " +
          "with clean word wrapping inside bounded boxes."
      page("Wrapping & Ellipsis", "Multi-line wrap, overflow & alignment") {
        gap()
        box(mod().fillMaxWidth().card(CYAN)) {
          text(para, mod().fillMaxWidth(), FG_PRIMARY, fontSize = FONT_PX, maxLines = 3)
        }
        gap()
        val endMsg = "End ellipsis truncates long status messages cleanly TAILWORD"
        ellip(endMsg, AMBER, CoreText.OVERFLOW_ELLIPSIS)
        ellip(
          "/var/log/remotecompose/terminal/session.rc",
          EMERALD,
          CoreText.OVERFLOW_MIDDLE_ELLIPSIS,
        )
        gap()
        column(mod().fillMaxWidth().card(VIOLET, r = 0f)) {
          aligned("Left aligned", FG_PRIMARY, CoreText.TEXT_ALIGN_LEFT)
          aligned("Centered text", CYAN, CoreText.TEXT_ALIGN_CENTER)
          aligned("Right aligned", AMBER, CoreText.TEXT_ALIGN_RIGHT)
        }
      }
    }

  private fun unicode() =
    build("Unicode & Styled Spans") {
      val styleId = addTextStyle(color = CYAN, fontSize = FONT_PX, fontWeight = 700f)
      val sharedId = textCreateId("Shared addTextStyle: Reusable bold cyan text")
      page("Unicode & Styles", "Wide CJK, emoji clusters & inline SGR attributes") {
        gap()
        column(mod().fillMaxWidth().card(CYAN).spacedBy(16f)) {
          demoText("CJK: 日本語テスト • 中文排版 • 한글", FG_PRIMARY)
          demoText("Emoji: 🚀 Rocket  ✨ Sparkles  🎨 Palette", FG_PRIMARY)
        }
        gap()
        val rowM = mod().fillMaxWidth().card(EMERALD).spacedBy(8f)
        row(rowM, RowLayout.START, RowLayout.CENTER) {
          demoText("Bold", AMBER, bold = true)
          text("Italic", color = CYAN, fontSize = FONT_PX, fontStyle = 1)
          text("Underline", color = EMERALD, fontSize = FONT_PX, underline = true)
          text("Strike", color = ROSE, fontSize = FONT_PX, strikethrough = true)
          demoText("Plain", FG_PRIMARY)
        }
        gap()
        text(sharedId, modifier = mod().fillMaxWidth(), textStyleId = styleId)
      }
    }
}

private fun RemoteComposeContext.ellip(s: String, c: Int, ov: Int) =
  text(s, mod().width(240), c, fontSize = FONT_PX, overflow = ov, maxLines = 1)

private fun RemoteComposeContext.aligned(s: String, c: Int, a: Int) =
  text(s, mod().fillMaxWidth(), c, fontSize = FONT_PX, textAlign = a)
