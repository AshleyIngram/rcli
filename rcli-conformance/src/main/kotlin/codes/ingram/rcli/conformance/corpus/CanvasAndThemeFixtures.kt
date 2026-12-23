package codes.ingram.rcli.conformance.corpus

import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.creation.modifiers.RecordingModifier
import codes.ingram.rcli.conformance.corpus.FixtureCategory.CANVAS
import codes.ingram.rcli.conformance.corpus.FixtureCategory.TEXT
import codes.ingram.rcli.conformance.corpus.FixtureCategory.THEME
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport.addPair
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport.buildDocument

/**
 * Programmatic text, canvas primitive, vector path, and theme `.rc` fixtures, each paired 1:1 with
 * a symmetric negative control.
 */
object CanvasAndThemeFixtures {
  const val ROOT_CONTAINER_ID: Int = 300
  const val TEXT_COMPONENT_ID: Int = 301
  const val CANVAS_COMPONENT_ID: Int = 302
  const val THEMED_COLOR_VAR: String = "theme_accent_color"

  /** Complete ordered catalog of text, canvas, and theme fixtures with paired negative controls. */
  val all: List<SyntheticFixture> = buildList {
    addTextFixtures()
    addCanvasFixtures()
    addThemePair()
  }

  /** Looks up a fixture by [id], throwing [IllegalArgumentException] if absent. */
  fun byId(id: String): SyntheticFixture =
    requireNotNull(all.firstOrNull { it.id == id }) { "Unknown canvas/theme fixture: $id" }

  private fun sized(id: Int, w: Int, h: Int) = RecordingModifier().componentId(id).size(w, h)

  private fun s(id: String, desc: String, build: () -> ByteArray) = FixtureSpec(id, desc, build)

  private fun MutableList<SyntheticFixture>.addTextFixtures() {
    fun textDoc(w: Int, h: Int, boxW: Int, text: String, align: Int, overflow: Int, maxLines: Int) =
      buildDocument(w, h, "text") {
        val textId = textCreateId(text)
        val styleId =
          addTextStyle(
            color = 0xFF111111.toInt(),
            fontSize = 16f,
            textAlign = align,
            overflow = overflow,
            maxLines = maxLines,
          )
        root {
          box(sized(ROOT_CONTAINER_ID, w, h)) {
            textComponent(sized(TEXT_COMPONENT_ID, boxW, 40), textId, styleId) {}
          }
        }
      }
    val longText = "RemoteCompose conformance overflow sample string spanning multiple lines"
    addPair(
      TEXT,
      FixtureViewport(200, 100),
      s("text_overflow_ellipsis_single_line", "CoreText OVERFLOW_ELLIPSIS maxLines=1") {
        textDoc(200, 100, 80, longText, CoreText.TEXT_ALIGN_LEFT, CoreText.OVERFLOW_ELLIPSIS, 1)
      },
      s("text_overflow_clip_multi_line", "Control: OVERFLOW_CLIP maxLines=3") {
        textDoc(200, 100, 80, longText, CoreText.TEXT_ALIGN_LEFT, CoreText.OVERFLOW_CLIP, 3)
      },
    )
    addPair(
      TEXT,
      FixtureViewport(200, 80),
      s("text_align_center", "CoreText TEXT_ALIGN_CENTER") {
        textDoc(200, 80, 160, "Aligned", CoreText.TEXT_ALIGN_CENTER, CoreText.OVERFLOW_CLIP, 1)
      },
      s("text_align_left", "Control: TEXT_ALIGN_LEFT") {
        textDoc(200, 80, 160, "Aligned", CoreText.TEXT_ALIGN_LEFT, CoreText.OVERFLOW_CLIP, 1)
      },
    )
  }

  private fun MutableList<SyntheticFixture>.addCanvasFixtures() {
    fun shapesDoc(fullSet: Boolean) =
      buildDocument(240, 180, "canvasShapes") {
        root {
          canvas(sized(CANVAS_COMPONENT_ID, 240, 180)) {
            if (fullSet) {
              drawRect(10f, 10f, 70f, 50f)
              drawRoundRect(80f, 10f, 150f, 50f, 8f, 8f)
              drawCircle(40f, 95f, 24f)
              drawLine(80f, 75f, 150f, 115f)
              drawOval(160f, 10f, 230f, 60f)
              drawArc(160f, 70f, 230f, 130f, 15f, 150f)
              drawSector(10f, 130f, 90f, 175f, 0f, 120f)
            } else {
              drawRect(24f, 24f, 64f, 48f)
              drawCircle(120f, 90f, 12f)
            }
          }
        }
      }
    fun pathDoc(closedTriangle: Boolean) =
      buildDocument(200, 140, "canvasPath") {
        val pathId =
          if (closedTriangle) {
            pathCreate(20f, 120f).also { id ->
              pathAppendLineTo(id, 100f, 20f)
              pathAppendLineTo(id, 180f, 120f)
              pathAppendClose(id)
            }
          } else {
            pathCreate(10f, 10f).also { id ->
              pathAppendLineTo(id, 190f, 70f)
              pathAppendLineTo(id, 10f, 130f)
            }
          }
        root { canvas(sized(CANVAS_COMPONENT_ID, 200, 140)) { drawPath(pathId) } }
      }
    addPair(
      CANVAS,
      FixtureViewport(240, 180),
      s("canvas_shapes_primitives", "Canvas draws all 7 shape primitives") { shapesDoc(true) },
      s("canvas_shapes_compact_control", "Control: compact rect & circle") { shapesDoc(false) },
    )
    addPair(
      CANVAS,
      FixtureViewport(200, 140),
      s("canvas_path_triangle_closed", "Closed triangle path") { pathDoc(true) },
      s("canvas_path_polyline_open", "Control: open two-segment polyline") { pathDoc(false) },
    )
  }

  private fun MutableList<SyntheticFixture>.addThemePair() {
    fun adaptiveThemeDoc() =
      buildDocument(240, 140, "themeAdaptive") {
        val themedColorId =
          writer
            .addThemedColor("theme_light", 0xFFF0E0D0.toInt(), "theme_dark", 0xFF102030.toInt())
            .toInt()
        setColorName(themedColorId, THEMED_COLOR_VAR)
        setTheme(Theme.DARK)
        writer.rcPaint.setColorId(themedColorId).commit()
        drawRect(10f, 10f, 110f, 60f)
        setTheme(Theme.LIGHT)
        writer.rcPaint.setColorId(themedColorId).commit()
        drawRect(120f, 70f, 220f, 120f)
        setTheme(Theme.UNSPECIFIED)
        root { box(sized(ROOT_CONTAINER_ID, 240, 140)) }
      }
    fun staticThemeDoc() =
      buildDocument(240, 140, "themeStatic") {
        addNamedColor(THEMED_COLOR_VAR, 0xFF666666.toInt())
        writer.rcPaint.setColor(0xFF666666.toInt()).commit()
        drawRect(40f, 40f, 160f, 100f)
        root { box(sized(ROOT_CONTAINER_ID, 240, 140)) }
      }
    addPair(
      THEME,
      FixtureViewport(240, 140),
      s("theme_dark_light_adaptive", "Theme.DARK/LIGHT emit distinct draws") { adaptiveThemeDoc() },
      s("theme_unthemed_static_control", "Control: static unthemed draw") { staticThemeDoc() },
    )
  }
}
