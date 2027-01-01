package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.TextFromFloat
import androidx.compose.remote.core.operations.layout.managers.FlowLayout
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import androidx.compose.remote.creation.RemoteComposeContext
import androidx.compose.remote.creation.actions.HostAction
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

private const val COVER_ART_SIZE = 32

/** Demo Pack 2b — Showcase category with composite dashboards and media controls. */
internal object ShowcaseDemos {
  const val TELEMETRY_LIGHT_BG = 0xFFF8FAFC.toInt()
  const val TELEMETRY_DARK_BG = BG_CANVAS

  private val coverArtPng: ByteArray by lazy { encodeCoverArtPng() }

  /** Encodes the procedural [COVER_ART_SIZE]² synthwave sunset album art as PNG bytes. */
  internal fun encodeCoverArtPng(): ByteArray =
    encodeArgbPng(COVER_ART_SIZE, COVER_ART_SIZE) { x, y ->
      val sun = (x - 15.5) * (x - 15.5) + (y - 13.0) * (y - 13.0) <= 52.0
      when {
        sun && (y < 14 || y % 2 == 0) -> AMBER
        y >= 20 -> if ((x + y) % 4 == 0) CYAN else 0xFF1E1B4B.toInt()
        else -> (0xFF shl 24) or ((48 + y * 8) shl 16) or ((24 + y * 3) shl 8) or (110 + x * 4)
      }
    }

  fun category(): Category =
    Category(
      id = "showcase",
      title = "Showcase",
      description = "Composite dashboards & media controls.",
      children =
        listOf(
          entry(
            "showcase-telemetry-card",
            "Telemetry Deck",
            "Adaptive light/dark dashboard with live Braille gauges.",
            "theme",
            ::deck,
          ),
          entry(
            "showcase-media-player",
            "Media Player",
            "Half-block album art with play/pause & transport controls.",
            "media",
            ::media,
          ),
        ),
    )

  private fun deck(): ByteArray =
    build("Telemetry Deck") {
      val canvasBg = demoThemedColor(TELEMETRY_LIGHT_BG, TELEMETRY_DARK_BG)
      val cardBg = demoThemedColor(0xFFE2E8F0.toInt(), BG_CARD)
      val primaryFg = demoThemedColor(0xFF0F172A.toInt(), FG_PRIMARY)
      val accentCyan = demoThemedColor(0xFF0284C7.toInt(), CYAN)
      val accentEmerald = demoThemedColor(0xFF059669.toInt(), EMERALD)

      val modeToggle = toggleState("telemetry_mode")
      val modeLabelId = textLookup(addStringList("Mode: LIVE", "Mode: PEAK"), modeToggle.valueNan)
      val sinPhase = multiply(RemoteContext.FLOAT_CONTINUOUS_SEC, 1.4f)
      val wave = multiply(floatExpression(sinPhase, AnimatedFloatExpression.SIN), 18f)
      val cpuPercent = floatExpression(66f, wave, AnimatedFloatExpression.ADD)
      val cpuNumId = createTextFromFloat(cpuPercent, 3, 0, TextFromFloat.PAD_PRE_SPACE)
      val cpuLabelId = textMerge(textCreateId("CPU: "), cpuNumId, textCreateId("%"))

      root {
        column(mod().fillMaxSize().backgroundId(canvasBg).padding(8, 16, 8, 16)) {
          column(mod().fillMaxWidth().backgroundId(cardBg).padding(8, 0, 8, 0)) {
            flow(mod().fillMaxWidth(), FlowLayout.SPACE_BETWEEN, FlowLayout.TOP) {
              themedText("Telemetry Deck", primaryFg, bold = true)
              val badge =
                mod(2501).width(112).height(16).backgroundId(accentCyan).onToggle(2501, modeToggle)
              cBox(badge) { dynamicText(modeLabelId, FG_PRIMARY, 104, centered = true) }
            }
            themedText("Adaptive theme + live telemetry", primaryFg)
          }
          row(mod().fillMaxWidth().verticalWeight(1f)) {
            column(dynamicCard(cardBg, accentEmerald)) {
              dynamicText(cpuLabelId, EMERALD, 88, colorId = accentEmerald.toInt())
              clipCanvas { width, height ->
                val geometry = circleGeometry(width, height, radiusScale = 0.42f)
                paint(0xFF64748B.toInt())
                drawCircle(geometry.centerX, geometry.centerY, geometry.radius)
                strokeThemed(accentEmerald)
                drawCenteredArc(geometry, geometry.radius, -90f, multiply(cpuPercent, 3.6f))
              }
            }
            column(dynamicCard(cardBg, accentCyan)) {
              themedText("Throughput", accentCyan, bold = true)
              clipCanvas { width, height ->
                strokeThemed(accentCyan)
                drawAnimatedWave(width, height, 14, AnimatedFloatExpression.SIN)
              }
            }
          }
        }
      }
    }

  private fun media(): ByteArray =
    build("Media Player") {
      val coverId = writer.addBitmap(COVER_ART_SIZE, COVER_ART_SIZE, coverArtPng)
      val playToggle = toggleState("media_toggle")
      val statusId = textLookup(addStringList("Paused ", "Playing"), playToggle.valueNan)
      val toggleLabelId = textLookup(addStringList("[ Play ] ", "[ Pause ]"), playToggle.valueNan)
      page("Media Player", "Album art + transport controls") {
        row(mod().fillMaxWidth().verticalWeight(1f)) {
          column(mod().horizontalWeight(1f).fillMaxHeight().card(VIOLET)) {
            clipCanvas { width, height -> drawBitmap(coverId, 0f, 0f, width, height, "Cover") }
          }
          column(mod().horizontalWeight(1f).fillMaxHeight().card(CYAN)) {
            demoText("Synthwave #04", FG_PRIMARY, bold = true)
            dynamicText(statusId, EMERALD, widthPx = 72)
            demoText("01:42 / 03:58", FG_MUTED)
          }
        }
        row(mod().fillMaxWidth().height(48)) {
          actionButton(2511, "[ Prev ]", CYAN, HostAction("media_prev"))
          val playMod =
            mod(2512).horizontalWeight(1f).fillMaxHeight().card(EMERALD).onToggle(2512, playToggle)
          cBox(playMod) { dynamicText(toggleLabelId, EMERALD, 88, centered = true) }
          actionButton(2513, "[ Next ]", CYAN, HostAction("media_next"))
        }
      }
    }
}

private fun RemoteComposeContext.themedText(label: String, colorId: Short, bold: Boolean = false) =
  text(label, colorId = colorId.toInt(), fontSize = FONT_PX, fontWeight = if (bold) 700f else 400f)

private fun RemoteComposeContext.strokeThemed(colorId: Short) =
  writer.rcPaint.setStyle(PaintBundle.STYLE_STROKE).setColorId(colorId.toInt()).commit()
