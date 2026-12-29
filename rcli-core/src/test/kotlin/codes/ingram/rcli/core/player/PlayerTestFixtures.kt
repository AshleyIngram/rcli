package codes.ingram.rcli.core.player

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.FloatConstant
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import java.time.Instant
import java.time.ZoneOffset

internal fun encodeDocument(build: (WireBuffer) -> Unit): ByteArray {
  val wireBuffer = WireBuffer()
  build(wireBuffer)
  return wireBuffer.buffer.copyOf(wireBuffer.size())
}

internal fun writeV8Header(
  wb: WireBuffer,
  width: Int,
  height: Int,
  profiles: Int = RcProfiles.PROFILE_ANDROIDX,
) {
  wb.start(Operations.HEADER)
  wb.writeInt(76283905)
  wb.writeInt(2)
  wb.writeInt(0)
  wb.writeInt(3)
  writeIntProperty(wb, Header.DOC_WIDTH, width)
  writeIntProperty(wb, Header.DOC_HEIGHT, height)
  writeIntProperty(wb, Header.DOC_PROFILES, profiles)
}

private fun writeIntProperty(wb: WireBuffer, key: Short, value: Int) {
  wb.writeShort(key.toInt())
  wb.writeShort(Int.SIZE_BYTES)
  wb.writeInt(value)
}

internal fun encodeResponsiveViewportBoxDocument(
  headerWidth: Int = 640,
  headerHeight: Int = 384,
): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = headerWidth, height = headerHeight)
  FloatExpression.apply(
    wb,
    42,
    floatArrayOf(RemoteContext.FLOAT_WINDOW_WIDTH, 0.5f, AnimatedFloatExpression.MUL),
    null,
  )
  FloatExpression.apply(
    wb,
    43,
    floatArrayOf(RemoteContext.FLOAT_DENSITY, 40f, AnimatedFloatExpression.MUL),
    null,
  )
  RootLayoutComponent.apply(wb, 1)
  BoxLayout.apply(wb, 2, -1, 0, 0)
  WidthModifierOperation.apply(wb, 0, Utils.asNan(42))
  HeightModifierOperation.apply(wb, 0, Utils.asNan(43))
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
}

internal fun encodeNamedWidthBoxDocument(
  varName: String = "boxWidth",
  initialWidth: Float = 100f,
): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 640, height = 384)
  NamedVariable.apply(wb, 44, NamedVariable.FLOAT_TYPE, varName)
  FloatConstant.apply(wb, 44, initialWidth)
  RootLayoutComponent.apply(wb, 1)
  BoxLayout.apply(wb, 2, -1, 0, 0)
  WidthModifierOperation.apply(wb, 0, Utils.asNan(44))
  HeightModifierOperation.apply(wb, 0, 40f)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
}

internal class FakeTestClock(initialMillis: Long) : RemoteClock {
  private var currentMillis: Long = initialMillis

  fun advanceBy(deltaMillis: Long) {
    currentMillis += deltaMillis
  }

  override fun millis(): Long = currentMillis

  override fun nanoTime(): Long = currentMillis * 1_000_000L

  override fun getZoneId(): String = "UTC"

  override fun snapshot(millis: Long?): RemoteClock.TimeSnapshot {
    val targetMillis = millis ?: currentMillis
    val zdt = Instant.ofEpochMilli(targetMillis).atZone(ZoneOffset.UTC)
    return object : RemoteClock.TimeSnapshot {
      override fun getMillis(): Long = targetMillis

      override fun getYear(): Int = zdt.year

      override fun getMonth(): Int = zdt.monthValue

      override fun getDayOfMonth(): Int = zdt.dayOfMonth

      override fun getDayOfYear(): Int = zdt.dayOfYear

      override fun getHour(): Int = zdt.hour

      override fun getMinute(): Int = zdt.minute

      override fun getSecond(): Int = zdt.second

      override fun getMillisOfSecond(): Int = (targetMillis % 1000L).toInt()

      override fun getDayOfWeek(): Int = zdt.dayOfWeek.value

      override fun getOffsetSeconds(): Int = 0
    }
  }
}

internal class RecordingProfile : TerminalProfile {
  override val id: String = "recording"
  override val capabilities: ProfileCapabilities = ProfileCapabilities(AnsiLevel.TRUECOLOR)

  var lastPaintContext: RecordingPaintContext? = null
    private set

  var failNextCreatePaintContext: Boolean = false

  override fun opcodeSupport(opcode: Int): SupportLevel = SupportLevel.SUPPORTED

  override fun createPaintContext(
    context: RemoteContext,
    metrics: TerminalMetrics,
    surface: TerminalSurfaceWriter,
  ): PaintContext {
    if (failNextCreatePaintContext) {
      failNextCreatePaintContext = false
      error("Simulated createPaintContext failure")
    }
    return RecordingPaintContext(context, metrics, surface).also { lastPaintContext = it }
  }
}

@Suppress("TooManyFunctions", "LongParameterList") // Required to implement upstream PaintContext.
internal class RecordingPaintContext(
  context: RemoteContext,
  private val metrics: TerminalMetrics,
  private val surface: TerminalSurfaceWriter,
) : PaintContext(context) {
  var endFrameCalls: Int = 0
    private set

  var resetCalls: Int = 0
    private set

  var requestRepaintOnNextDraw: Boolean = false

  var lastPaintAnimationEnabled: Boolean? = null
    private set

  var lastDrawRect: FloatArray? = null
    private set

  var lastMatrixScale: FloatArray? = null
    private set

  override fun drawRect(left: Float, top: Float, right: Float, bottom: Float) {
    lastPaintAnimationEnabled = mContext.isAnimationEnabled
    lastDrawRect = floatArrayOf(left, top, right, bottom)
    val col = metrics.pxToCol(left)
    val row = metrics.pxToRow(top)
    surface.grid[col, row] = Cell("R")
    if (requestRepaintOnNextDraw) {
      requestRepaintOnNextDraw = false
      needsRepaint()
    }
  }

  override fun endFrame() {
    lastPaintAnimationEnabled = mContext.isAnimationEnabled
    endFrameCalls++
    super.endFrame()
  }

  override fun drawBitmap(
    id: Int,
    srcLeft: Int,
    srcTop: Int,
    srcRight: Int,
    srcBottom: Int,
    dstLeft: Int,
    dstTop: Int,
    dstRight: Int,
    dstBottom: Int,
    cdId: Int,
  ) = Unit

  override fun scale(scaleX: Float, scaleY: Float) = Unit

  override fun translate(translateX: Float, translateY: Float) = Unit

  override fun drawArc(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) = Unit

  override fun drawSector(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) = Unit

  override fun drawBitmap(id: Int, left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun drawCircle(centerX: Float, centerY: Float, radius: Float) = Unit

  override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) = Unit

  override fun drawOval(left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun drawPath(id: Int, start: Float, end: Float) = Unit

  override fun drawRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radiusX: Float,
    radiusY: Float,
  ) = Unit

  override fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) = Unit

  override fun getTextBounds(
    textId: Int,
    start: Int,
    end: Int,
    flags: Int,
    bounds: FloatArray,
  ) {
    bounds[0] = 0f
    bounds[1] = -metrics.cellPixelHeight
    bounds[2] = metrics.cellPixelWidth
    bounds[3] = 0f
  }

  override fun layoutComplexText(
    textId: Int,
    start: Int,
    end: Int,
    alignment: Int,
    overflow: Int,
    maxLines: Int,
    maxWidth: Float,
    maxHeight: Float,
    letterSpacing: Float,
    lineHeightAdd: Float,
    lineHeightMultiplier: Float,
    lineBreakStrategy: Int,
    hyphenationFrequency: Int,
    justificationMode: Int,
    underline: Boolean,
    strikethrough: Boolean,
    flags: Int,
  ): RcPlatformServices.ComputedTextLayout? = null

  override fun drawTextRun(
    textId: Int,
    start: Int,
    end: Int,
    contextStart: Int,
    contextEnd: Int,
    x: Float,
    y: Float,
    rtl: Boolean,
  ) = Unit

  override fun drawComplexText(textLayout: RcPlatformServices.ComputedTextLayout?) = Unit

  override fun drawTweenPath(
    path1Id: Int,
    path2Id: Int,
    tween: Float,
    start: Float,
    end: Float,
  ) = Unit

  override fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) = Unit

  override fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) = Unit

  override fun applyPaint(mPaintData: PaintBundle) = Unit

  override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) {
    lastMatrixScale = floatArrayOf(scaleX, scaleY, centerX, centerY)
  }

  override fun matrixTranslate(translateX: Float, translateY: Float) = Unit

  override fun matrixSkew(skewX: Float, skewY: Float) = Unit

  override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) = Unit

  override fun matrixSave() = Unit

  override fun matrixRestore() = Unit

  override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun roundedClipRect(
    width: Float,
    height: Float,
    topStart: Float,
    topEnd: Float,
    bottomStart: Float,
    bottomEnd: Float,
  ) = Unit

  override fun clipPath(pathId: Int, regionOp: Int) = Unit

  override fun reset() {
    resetCalls++
    lastDrawRect = null
    lastMatrixScale = null
  }

  override fun startGraphicsLayer(w: Int, h: Int) = Unit

  override fun setGraphicsLayer(attributes: HashMap<Int, Any>) = Unit

  override fun endGraphicsLayer() = Unit

  override fun getText(textID: Int): String? = mContext.getText(textID)

  override fun replacePaint(mPaintData: PaintBundle) = Unit

  override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) = Unit

  override fun savePaint() = Unit

  override fun restorePaint() = Unit

  override fun matrixFromPath(pathId: Int, fraction: Float, vOffset: Float, flags: Int) = Unit
}
