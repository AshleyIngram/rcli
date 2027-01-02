package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.focus.FocusManager
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.PropertyKeys
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.layout.modifiers.HostNamedActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.ShapeType
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import androidx.compose.remote.creation.RemoteComposeContext
import androidx.compose.remote.creation.RemoteComposeWriter
import androidx.compose.remote.creation.RemoteComposeWriter.HTag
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
import javax.imageio.stream.MemoryCacheImageOutputStream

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

internal fun RemoteComposeContext.demoText(
  s: String,
  c: Int,
  bold: Boolean = false,
  overflow: Int = CoreText.OVERFLOW_VISIBLE,
) =
  text(
    s,
    mod(),
    c,
    fontSize = FONT_PX,
    fontWeight = if (bold) 700f else 400f,
    overflow = overflow,
  )

internal fun RemoteComposeContext.demoThemedColor(light: Int, dark: Int): Short =
  writer.addThemedColor("rcli_theme", 0.toShort(), 0.toShort(), light, dark)

/** Canvas drawing lambda receiving the component's dynamic `(width, height)` expression IDs. */
internal typealias CanvasDrawBlock = RemoteComposeContext.(width: Float, height: Float) -> Unit

/** Dynamic center coordinates and radius for circular charts or gauges inside a canvas. */
internal data class CircleGeometry(val centerX: Float, val centerY: Float, val radius: Float)

/** Encodes a pure-JVM ARGB bitmap into PNG bytes using [pixelAt] for each `(x, y)` coordinate. */
internal fun encodeArgbPng(width: Int, height: Int, pixelAt: (Int, Int) -> Int): ByteArray {
  val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
  for (y in 0 until height) {
    for (x in 0 until width) {
      image.setRGB(x, y, pixelAt(x, y))
    }
  }
  val output = ByteArrayOutputStream()
  MemoryCacheImageOutputStream(output).use { stream ->
    check(ImageIO.write(image, "png", stream)) { "PNG writer unavailable" }
  }
  return output.toByteArray()
}

/** Configures the active canvas paint with [color] and either fill or stroke style. */
internal fun RemoteComposeContext.paint(color: Int, filled: Boolean = false) {
  val style = if (filled) PaintBundle.STYLE_FILL else PaintBundle.STYLE_STROKE
  writer.rcPaint.setStyle(style).setColor(color).commit()
}

/** Adds a weighted, bounds-clipped canvas and invokes [draw] with its dynamic dimensions. */
internal fun RemoteComposeContext.clipCanvas(canvasId: Int = -1, draw: CanvasDrawBlock) {
  val modifier = mod(canvasId).fillMaxWidth().verticalWeight(1f).clip(RectShape(0f, 0f, 0f, 0f))
  canvas(modifier) { draw(addComponentWidthValue(), addComponentHeightValue()) }
}

/** Multiplies a dynamic float [value] by [factor] using a RemoteCompose float expression. */
internal fun RemoteComposeContext.multiply(value: Float, factor: Float): Float =
  floatExpression(value, factor, AnimatedFloatExpression.MUL)

/** Computes centered [CircleGeometry] for a canvas of dynamic dimensions ([width], [height]). */
internal fun RemoteComposeContext.circleGeometry(
  width: Float,
  height: Float,
  radiusScale: Float = 0.44f,
): CircleGeometry =
  CircleGeometry(
    centerX = multiply(width, 0.5f),
    centerY = multiply(height, 0.5f),
    radius =
      floatExpression(
        width,
        height,
        AnimatedFloatExpression.MIN,
        radiusScale,
        AnimatedFloatExpression.MUL,
      ),
  )

/** Renders a bordered card containing a [title], clipped canvas, and optional [footer] caption. */
internal fun RemoteComposeContext.cardCanvas(
  title: String,
  color: Int,
  canvasId: Int = -1,
  footer: String? = null,
  draw: CanvasDrawBlock,
) =
  column(mod().horizontalWeight(1f).fillMaxHeight().card(color)) {
    demoText(title, color, bold = true)
    clipCanvas(canvasId = canvasId, draw = draw)
    if (footer != null) demoText(footer, FG_MUTED)
  }

/** Draws a stroked arc or filled pie sector centered on [geometry] with the given [radius]. */
internal fun RemoteComposeContext.drawCenteredArc(
  geometry: CircleGeometry,
  radius: Float,
  startAngle: Float,
  sweepAngle: Float,
  filledSector: Boolean = false,
) {
  val left = floatExpression(geometry.centerX, radius, AnimatedFloatExpression.SUB)
  val top = floatExpression(geometry.centerY, radius, AnimatedFloatExpression.SUB)
  val right = floatExpression(geometry.centerX, radius, AnimatedFloatExpression.ADD)
  val bottom = floatExpression(geometry.centerY, radius, AnimatedFloatExpression.ADD)
  if (filledSector) {
    drawSector(left, top, right, bottom, startAngle, sweepAngle)
  } else {
    drawArc(left, top, right, bottom, startAngle, sweepAngle)
  }
}

/** Reactive binary toggle state paired with its state-mutation and host-notification actions. */
internal data class ToggleBinding(
  val valueNan: Float,
  val toggleAction: Action,
  val hostAction: Action,
)

/** Marks a component focusable with an initial unfocused property bundle for [componentId]. */
internal fun RecordingModifier.focusable(componentId: Int): RecordingModifier {
  val keys = intArrayOf(PropertyKeys.FOCUSED, PropertyKeys.CAN_FOCUS)
  val values = intArrayOf(FocusManager.FOCUSED_FALSE, FocusManager.CAN_FOCUS_TRUE)
  return propertyBundle(componentId, -1, keys, values)
}

/** Looks up the reactive 0/1 focus state of [id] as a float-NaN reference. */
internal fun RemoteComposeContext.focusState(id: Int): Float {
  val raw = writer.addPropertyBundleLookup(id, PropertyKeys.FOCUSED, FocusManager.FOCUSED_FALSE)
  return Utils.asNan(Utils.idFromLong(raw).toInt())
}

/** Builds a weighted rounded card modifier driven by dynamic [bgId] and [borderId] colors. */
internal fun dynamicCard(bgId: Short, borderId: Short, componentId: Int = -1): RecordingModifier {
  val base = mod(componentId).horizontalWeight(1f).fillMaxHeight().backgroundId(bgId)
  return base.dynamicBorder(1f, 8f, borderId, ShapeType.ROUNDED_RECTANGLE).padding(8, 16, 8, 16)
}

/** Creates a 0/1 toggle state whose mutation action is ordered before its [HostAction]. */
internal fun RemoteComposeContext.toggleState(actionName: String): ToggleBinding {
  val stateLong = addInteger(0)
  val stateId = Utils.idFromLong(stateLong).toInt()
  val toggledLong = integerExpression(stateLong, 1L, RemoteComposeWriter.L_XOR)
  val toggle = ValueIntegerExpressionChange(stateLong, toggledLong)
  val host = HostAction(actionName, HostNamedActionOperation.INT_TYPE, stateId)
  return ToggleBinding(Utils.asNan(stateId), toggle, host)
}

/** Attaches focusability and [ToggleBinding] click actions for [id]. */
internal fun RecordingModifier.onToggle(id: Int, binding: ToggleBinding): RecordingModifier =
  focusable(id).onClick(binding.toggleAction, binding.hostAction)

/** Renders dynamic [textId] on the single-line CoreText fast path for Frame-1 updates. */
internal fun RemoteComposeContext.dynamicText(
  textId: Int,
  color: Int,
  widthPx: Int = 0,
  bold: Boolean = true,
  centered: Boolean = false,
  colorId: Int = -1,
) {
  val sized = (if (widthPx > 0) mod().width(widthPx) else mod().fillMaxWidth()).height(16)
  text(
    textId,
    sized,
    color = color,
    colorId = colorId,
    fontSize = FONT_PX,
    fontWeight = if (bold) 700f else 400f,
    textAlign = if (centered) CoreText.TEXT_ALIGN_CENTER else CoreText.TEXT_ALIGN_LEFT,
    overflow = CoreText.OVERFLOW_VISIBLE,
    maxLines = 1,
  )
}

/** Renders a weighted, focusable, clickable card button with a static [label]. */
internal fun RemoteComposeContext.actionButton(
  id: Int,
  label: String,
  color: Int,
  action: Action,
  second: Action? = null,
) {
  val base = mod(id).horizontalWeight(1f).fillMaxHeight().card(color).focusable(id)
  val clicked = if (second != null) base.onClick(action, second) else base.onClick(action)
  cBox(clicked) { demoText(label, color, bold = true) }
}

/** Draws a time-animated Braille wave path across [width] and [height] using [waveOp]. */
internal fun RemoteComposeContext.drawAnimatedWave(
  width: Float,
  height: Float,
  pointCount: Int,
  waveOp: Float,
) {
  require(pointCount > 0) { "pointCount must be positive, was $pointCount" }
  val midY = multiply(height, 0.5f)
  val amp = multiply(height, 0.36f)
  val mul = AnimatedFloatExpression.MUL
  val add = AnimatedFloatExpression.ADD
  var pathId = -1
  for (step in 0 until pointCount) {
    val pointX = multiply(width, (step + 0.5f) / pointCount)
    val phase =
      floatExpression(RemoteContext.FLOAT_CONTINUOUS_SEC, 2f, mul, step * 8.4f / pointCount, add)
    val pointY = floatExpression(midY, phase, waveOp, amp, mul, add)
    if (step == 0) pathId = pathCreate(pointX, pointY) else pathAppendLineTo(pathId, pointX, pointY)
  }
  drawPath(pathId)
}
