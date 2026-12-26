package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteContext as Rc
import androidx.compose.remote.core.focus.FocusManager
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.PropertyKeys
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.modifiers.HostNamedActionOperation.INT_TYPE
import androidx.compose.remote.core.operations.layout.modifiers.ShapeType
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression as Op
import androidx.compose.remote.creation.RemoteComposeContext
import androidx.compose.remote.creation.RemoteComposeWriter
import androidx.compose.remote.creation.RemoteComposeWriter.HTag
import androidx.compose.remote.creation.RemoteComposeWriter.L_XOR
import androidx.compose.remote.creation.actions.Action
import androidx.compose.remote.creation.actions.HostAction
import androidx.compose.remote.creation.actions.ValueIntegerExpressionChange
import androidx.compose.remote.creation.modifiers.RecordingModifier
import androidx.compose.remote.creation.modifiers.RectShape
import androidx.compose.remote.creation.profile.Profile
import codes.ingram.rcli.demos.catalog.DemoNode.DemoEntry
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

internal const val FONT_PX = 16f
internal const val BG_CANVAS = 0xFF0F172A.toInt()
internal const val BG_CARD = 0xFF1E293B.toInt()
internal const val FG_PRIMARY = 0xFFF8FAFC.toInt()
internal const val FG_MUTED = 0xFFCBD5E1.toInt()
internal const val CYAN = 0xFF38BDF8.toInt()
internal const val EMERALD = 0xFF34D399.toInt()
internal const val AMBER = 0xFFFBBF24.toInt()
internal const val ROSE = 0xFFFB7185.toInt()
internal const val VIOLET = 0xFFA78BFA.toInt()

/** Pure-JVM synchronous [RemoteComposeContext] document factory shared across demo packs. */
internal object DemoDocumentBuilder {
  private val flags = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL
  private val profile =
    Profile(CoreDocument.getDocumentApiLevel(), flags, RcPlatformServices.None) { i, p, cb ->
      RemoteComposeWriter(i, null, p, cb)
    }

  fun build(desc: String, block: RemoteComposeContext.() -> Unit): ByteArray =
    RemoteComposeContext(
        HTag(Header.DOC_WIDTH, 640),
        HTag(Header.DOC_HEIGHT, 384),
        HTag(Header.DOC_CONTENT_DESCRIPTION, desc),
        HTag(Header.FEATURE_MEASURE_VERSION, 4),
        profile = profile,
        content = block,
      )
      .buffer()
}

internal fun mod(id: Int = -1) =
  if (id >= 0) RecordingModifier().componentId(id) else RecordingModifier()

internal fun RecordingModifier.card(c: Int, r: Float = 8f, w: Float = 1f, bg: Int = BG_CARD) =
  background(bg)
    .border(w, r, c, if (r > 0f) ShapeType.ROUNDED_RECTANGLE else ShapeType.RECTANGLE)
    .padding(8, 16, 8, 16)

internal fun entry(id: String, t: String, d: String, tags: String, fn: () -> ByteArray) =
  DemoEntry(id, t, d, tags.split(','), fn)

internal fun RemoteComposeContext.gap() = box(mod().height(16))

internal fun RemoteComposeContext.cBox(m: RecordingModifier, b: RemoteComposeContext.() -> Unit) =
  box(m, BoxLayout.CENTER, BoxLayout.CENTER, b)

internal fun RemoteComposeContext.page(t: String, s: String, b: RemoteComposeContext.() -> Unit) =
  root {
    column(mod().fillMaxSize().background(BG_CANVAS).padding(8, 16, 8, 16)) {
      column(mod().fillMaxWidth().background(BG_CARD).padding(8, 0, 8, 0)) {
        demoText(t, FG_PRIMARY, bold = true)
        demoText(s, 0xFF94A3B8.toInt())
      }
      b()
    }
  }

internal fun RemoteComposeContext.demoText(s: String, c: Int, bold: Boolean = false) =
  text(s, mod(), c, fontSize = FONT_PX, fontWeight = if (bold) 700f else 400f)

internal fun RemoteComposeContext.demoThemedColor(light: Int, dark: Int): Short =
  writer.addThemedColor("rcli_theme", 0.toShort(), 0.toShort(), light, dark)

internal fun RecordingModifier.focusable(bundleId: Int): RecordingModifier {
  val k = intArrayOf(PropertyKeys.FOCUSED, PropertyKeys.CAN_FOCUS)
  val v = intArrayOf(FocusManager.FOCUSED_FALSE, FocusManager.CAN_FOCUS_TRUE)
  return propertyBundle(bundleId, -1, k, v)
}

internal fun encodeArgbPng(width: Int, height: Int, pixelAt: (Int, Int) -> Int): ByteArray {
  val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
  for (y in 0 until height) for (x in 0 until width) img.setRGB(x, y, pixelAt(x, y))
  val out = ByteArrayOutputStream()
  check(ImageIO.write(img, "png", out)) { "PNG writer unavailable" }
  return out.toByteArray()
}

internal fun RemoteComposeContext.paint(c: Int, fill: Boolean = false) {
  val st = if (fill) PaintBundle.STYLE_FILL else PaintBundle.STYLE_STROKE
  writer.rcPaint.setStyle(st).setColor(c).commit()
}

internal fun RemoteComposeContext.clipCanvas(id: Int = -1, full: Boolean = false, draw: DrawFn) {
  val m = if (full) mod(id).fillMaxSize() else mod(id).fillMaxWidth().verticalWeight(1f)
  canvas(m.clip(RectShape(0f, 0f, 0f, 0f))) {
    draw(addComponentWidthValue(), addComponentHeightValue())
  }
}

internal fun RemoteComposeContext.dynText(id: Int, w: Int, c: Int, bold: Boolean = true) {
  val st = addTextStyle(c, fontSize = FONT_PX, fontWeight = if (bold) 700f else 400f)
  text(id, mod().width(w).height(16), textStyleId = st)
}

internal fun RemoteComposeContext.mul(a: Float, b: Float) = floatExpression(a, b, Op.MUL)

internal fun RemoteComposeContext.cxCyR(w: Float, h: Float, s: Float = 0.44f) =
  Triple(mul(w, 0.5f), mul(h, 0.5f), floatExpression(w, h, Op.MIN, s, Op.MUL))

internal fun RemoteComposeContext.drawWave(
  w: Float,
  h: Float,
  n: Float,
  c: Int,
  op: Float = Op.SIN,
) {
  val mid = mul(h, 0.5f)
  val amp = mul(h, 0.35f)
  val i = addFloatConstant(0f)
  paint(c)
  loop(Utils.idFromNan(i), 0f, 1f, n) {
    val x0 = floatExpression(w, i, n, Op.DIV, Op.MUL)
    val x1 = floatExpression(w, i, 1f, Op.ADD, n, Op.DIV, Op.MUL)
    val p0 = floatExpression(Rc.FLOAT_CONTINUOUS_SEC, 2f, Op.MUL, i, 0.4f, Op.MUL, Op.ADD)
    val y0 = floatExpression(mid, p0, op, amp, Op.MUL, Op.ADD)
    val y1 = floatExpression(mid, floatExpression(p0, 0.4f, Op.ADD), op, amp, Op.MUL, Op.ADD)
    drawLine(x0, y0, x1, y1)
  }
}

internal fun RemoteComposeContext.cardCanvas(
  t: String,
  c: Int,
  id: Int = -1,
  foot: String? = null,
  draw: DrawFn,
) =
  column(mod().horizontalWeight(1f).fillMaxHeight().card(c)) {
    demoText(t, c, bold = true)
    clipCanvas(id, draw = draw)
    if (foot != null) demoText(foot, FG_MUTED)
  }

internal fun RemoteComposeContext.actionBtn(
  id: Int,
  l: String,
  c: Int,
  a1: Action,
  a2: Action? = null,
) {
  val b = mod(id).horizontalWeight(1f).fillMaxHeight().card(c).focusable(id)
  cBox(if (a2 != null) b.onClick(a1, a2) else b.onClick(a1)) { demoText(l, c, bold = true) }
}

internal fun RemoteComposeContext.toggleInt(act: String): Triple<Float, Action, Action> {
  val l = addInteger(0)
  val id = Utils.idFromLong(l).toInt()
  val a1 = ValueIntegerExpressionChange(l, integerExpression(l, 1L, L_XOR))
  return Triple(Utils.asNan(id), a1, HostAction(act, INT_TYPE, id))
}

internal fun RemoteComposeContext.arc(
  g: CenterRadius,
  r: Float,
  s: Float,
  sw: Float,
  sec: Boolean = false,
) {
  val l = floatExpression(g.first, r, Op.SUB)
  val t = floatExpression(g.second, r, Op.SUB)
  val ri = floatExpression(g.first, r, Op.ADD)
  val b = floatExpression(g.second, r, Op.ADD)
  if (sec) drawSector(l, t, ri, b, s, sw) else drawArc(l, t, ri, b, s, sw)
}

internal typealias DrawFn = RemoteComposeContext.(Float, Float) -> Unit

internal typealias CenterRadius = Triple<Float, Float, Float>
