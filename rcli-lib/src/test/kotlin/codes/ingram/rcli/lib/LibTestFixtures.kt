package codes.ingram.rcli.lib

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.ClickArea
import androidx.compose.remote.core.operations.ColorTheme
import androidx.compose.remote.core.operations.ConditionalOperations
import androidx.compose.remote.core.operations.DrawText
import androidx.compose.remote.core.operations.FloatConstant
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.HapticFeedback
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.PaintData
import androidx.compose.remote.core.operations.RootContentDescription
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.TextFromFloat
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.WakeIn
import androidx.compose.remote.core.operations.layout.ClickModifierOperation
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.PropertyBundleModifierOperation
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.TouchCancelModifierOperation
import androidx.compose.remote.core.operations.layout.TouchDownModifierOperation
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionMetadataOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostNamedActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.types.IntegerConstant
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import java.time.Instant
import java.time.ZoneOffset

internal const val LIGHT_THEME_ARGB: Int = 0xFF112233.toInt()
internal const val DARK_THEME_ARGB: Int = 0xFFCCDDEE.toInt()
internal val ABSOLUTE_CUP_REGEX: Regex = Regex("\u001b\\[[0-9;]*H")

internal fun encodeDocument(build: (WireBuffer) -> Unit): ByteArray {
  val wireBuffer = WireBuffer()
  build(wireBuffer)
  return wireBuffer.buffer.copyOf(wireBuffer.size())
}

internal fun writeV8Header(
  wb: WireBuffer,
  width: Int = 160,
  height: Int = 80,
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

internal fun encodeGreetingDocument(
  initialTitle: String = "Hello",
  description: String = "Greeting card",
  includeColorVar: Boolean = false,
): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 80)
  TextData.apply(wb, 40, description)
  RootContentDescription.apply(wb, 40)
  NamedVariable.apply(wb, 42, NamedVariable.STRING_TYPE, "title")
  TextData.apply(wb, 42, initialTitle)
  NamedVariable.apply(wb, 43, NamedVariable.INT_TYPE, "count")
  IntegerConstant.apply(wb, 43, 5)
  NamedVariable.apply(wb, 44, NamedVariable.FLOAT_TYPE, "scale")
  FloatConstant.apply(wb, 44, 1.5f)
  val paint = PaintBundle().apply { setTextSize(16f) }
  if (includeColorVar) {
    NamedVariable.apply(wb, 45, NamedVariable.COLOR_TYPE, "accent")
    TextData.apply(wb, 46, "accent")
    ColorTheme.apply(wb, 45, 46, 0, 0, LIGHT_THEME_ARGB, DARK_THEME_ARGB)
    paint.setColorId(45)
  }
  PaintData.apply(wb, paint)
  // Baseline y = 16f draws on terminal row 0 under StandardPaintContext (cellPixelHeight = 16f).
  DrawText.apply(wb, 42, 0, -1, 0, -1, 0f, 16f, false)
}

internal fun encodeThemedTextDocument(): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 80)
  TextData.apply(wb, 40, "LIGHT")
  TextData.apply(wb, 41, "DARK")
  TextData.apply(wb, 42, "accent")
  NamedVariable.apply(wb, 43, NamedVariable.COLOR_TYPE, "accent")
  ColorTheme.apply(wb, 43, 42, 0, 0, LIGHT_THEME_ARGB, DARK_THEME_ARGB)

  val paint =
    PaintBundle().apply {
      setColorId(43)
      setTextSize(16f)
    }
  PaintData.apply(wb, paint)

  Theme.apply(wb, Theme.LIGHT)
  DrawText.apply(wb, 40, 0, -1, 0, -1, 0f, 16f, false)
  Theme.apply(wb, Theme.DARK)
  DrawText.apply(wb, 41, 0, -1, 0, -1, 0f, 16f, false)
  Theme.apply(wb, Theme.UNSPECIFIED)
}

internal fun encodeInteractiveActionsDocument(): ByteArray = encodeDocument { wb ->
  writeV8Header(
    wb,
    width = 160,
    height = 128,
    profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
  )
  TextData.apply(wb, 42, "metaPayload")
  TextData.apply(wb, 43, "submitAction")
  TextData.apply(wb, 44, "clickAreaMeta")
  IntegerConstant.apply(wb, 45, 77)
  HapticFeedback.apply(wb, 3)

  // ClickArea occupying local pixels [80, 160) x [0, 32) => local cols [10, 20), rows [0, 2).
  ClickArea.apply(wb, 900, 0, 80f, 0f, 160f, 32f, 44)

  RootLayoutComponent.apply(wb, 1)
  ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
  LayoutComponentContent.apply(wb, 3)

  // First focusable/clickable box: local pixels [0, 64) x [0, 32) => cols [0, 8), rows [0, 2).
  BoxLayout.apply(wb, 10, -1, 0, 0)
  WidthModifierOperation.apply(wb, 0, 64f)
  HeightModifierOperation.apply(wb, 0, 32f)
  PropertyBundleModifierOperation.apply(wb, 100, -1, intArrayOf(1, 34), intArrayOf(0, 1))
  ClickModifierOperation.apply(wb)
  HostActionOperation.apply(wb, 101)
  HostActionMetadataOperation.apply(wb, 102, 42)
  HostNamedActionOperation.apply(wb, 43, HostNamedActionOperation.INT_TYPE, 45)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)

  // Second focusable/clickable box: local pixels [0, 64) x [32, 64) => cols [0, 8), rows [2, 4).
  BoxLayout.apply(wb, 20, -1, 0, 0)
  WidthModifierOperation.apply(wb, 0, 64f)
  HeightModifierOperation.apply(wb, 0, 32f)
  PropertyBundleModifierOperation.apply(wb, 200, -1, intArrayOf(1, 34), intArrayOf(0, 1))
  ClickModifierOperation.apply(wb)
  HostActionOperation.apply(wb, 201)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)

  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
}

internal fun encodeWakeInDocument(wakeSeconds: Float): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 80, height = 40)
  WakeIn.apply(wb, wakeSeconds)
}

internal fun encodeContinuousAnimationDocument(): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 80, height = 40)
  FloatExpression.apply(wb, 50, floatArrayOf(RemoteContext.FLOAT_CONTINUOUS_SEC), null)
}

/** Encodes a document that shows the continuously running seconds as text, such as `1`. */
internal fun encodeSecondsDocument(): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 40)
  TextFromFloat.apply(wb, 51, RemoteContext.FLOAT_CONTINUOUS_SEC, 2.toShort(), 0.toShort(), 0)
  PaintData.apply(wb, PaintBundle().apply { setTextSize(16f) })
  DrawText.apply(wb, 51, 0, -1, 0, -1, 0f, 16f, false)
}

internal fun encodeBitmapDocument(): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 80, height = 40)
  BitmapData.apply(
    wb,
    57,
    BitmapData.TYPE_RAW8888,
    1.toShort(),
    BitmapData.ENCODING_INLINE,
    1.toShort(),
    byteArrayOf(0xFF.toByte(), 0x10, 0x20, 0x30),
  )
}

internal fun encodeTouchLifecycleDocument(
  boxWidth: Float = 64f,
  boxHeight: Float = 32f,
): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 80)
  RootLayoutComponent.apply(wb, 1)
  BoxLayout.apply(wb, 2, -1, 0, 0)
  WidthModifierOperation.apply(wb, 0, boxWidth)
  HeightModifierOperation.apply(wb, 0, boxHeight)
  TouchDownModifierOperation.apply(wb)
  HostActionOperation.apply(wb, 501)
  ContainerEnd.apply(wb)
  TouchCancelModifierOperation.apply(wb)
  HostActionOperation.apply(wb, 502)
  ContainerEnd.apply(wb)
  ClickModifierOperation.apply(wb)
  HostActionOperation.apply(wb, 503)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
}

internal fun encodeHapticDocument(duringPaint: Boolean): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 128, height = 32)
  if (duringPaint) {
    ConditionalOperations.apply(wb, ConditionalOperations.TYPE_EQ, 1f, 1f)
    HapticFeedback.apply(wb, 5)
    ContainerEnd.apply(wb)
  } else {
    HapticFeedback.apply(wb, 3)
  }
}

internal fun encodeHapticGreetingDocument(
  initialTitle: String = "Original",
  duringPaint: Boolean = false,
  includeWakeIn: Boolean = false,
): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 80)
  NamedVariable.apply(wb, 42, NamedVariable.STRING_TYPE, "title")
  TextData.apply(wb, 42, initialTitle)
  NamedVariable.apply(wb, 43, NamedVariable.INT_TYPE, "count")
  IntegerConstant.apply(wb, 43, 5)
  NamedVariable.apply(wb, 45, NamedVariable.COLOR_TYPE, "accent")
  TextData.apply(wb, 46, "accent")
  ColorTheme.apply(wb, 45, 46, 0, 0, LIGHT_THEME_ARGB, DARK_THEME_ARGB)
  if (includeWakeIn) {
    WakeIn.apply(wb, 1f)
  }
  if (!duringPaint) {
    HapticFeedback.apply(wb, 3)
  } else {
    ConditionalOperations.apply(wb, ConditionalOperations.TYPE_EQ, 1f, 1f)
    HapticFeedback.apply(wb, 5)
    ContainerEnd.apply(wb)
  }
  val paint =
    PaintBundle().apply {
      setColorId(45)
      setTextSize(16f)
    }
  PaintData.apply(wb, paint)
  DrawText.apply(wb, 42, 0, -1, 0, -1, 0f, 16f, false)
}

internal fun encodeCompressedDocument(rawBytes: ByteArray): ByteArray =
  Header.compressDocument(rawBytes, rawBytes.size)

internal fun extractRowText(grid: CellGridSnapshot, row: Int): String = buildString {
  for (col in 0 until grid.columns) {
    val cell = grid[col, row]
    if (!cell.isContinuation) {
      append(cell.grapheme)
    }
  }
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

internal class RecordingFrameEmitter(
  val viewport: EmbeddedViewport,
  private val delegate: TerminalFrameEmitter =
    StandardFrameEmitter(
      ansiLevel = AnsiLevel.TRUECOLOR,
      originCol = viewport.originCol,
      originRow = viewport.originRow,
      inlineMode = viewport.inlineMode,
      extendedUnderlines = false,
    ),
) : TerminalFrameEmitter, AutoCloseable {
  var emitFullCount: Int = 0
    private set

  var emitDiffCount: Int = 0
    private set

  var lastDiffPrevious: TerminalFrame? = null
    private set

  var lastEmittedCurrent: TerminalFrame? = null
    private set

  var closeCount: Int = 0
    private set

  var failNextEmit: Boolean = false
  var failOnClose: Boolean = false
  var onEmitFull: (() -> Unit)? = null
  var onEmitDiff: (() -> Unit)? = null

  override fun emitFull(frame: TerminalFrame): String {
    if (failNextEmit) {
      failNextEmit = false
      error("Simulated emitFull failure")
    }
    emitFullCount++
    lastEmittedCurrent = frame
    onEmitFull?.invoke()
    return delegate.emitFull(frame)
  }

  override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String {
    if (failNextEmit) {
      failNextEmit = false
      error("Simulated emitDiff failure")
    }
    emitDiffCount++
    lastDiffPrevious = previous
    lastEmittedCurrent = current
    onEmitDiff?.invoke()
    return delegate.emitDiff(previous, current)
  }

  override fun close() {
    closeCount++
    if (failOnClose) {
      error("Simulated close failure")
    }
  }
}

internal class FailingPaintContextProfile(
  private val delegate: TerminalProfile = StandardTerminalProfile(),
) : TerminalProfile by delegate {
  var failNextCreatePaintContext: Boolean = false
  var onCreatePaintContext: ((TerminalMetrics) -> Unit)? = null

  override fun createPaintContext(
    context: RemoteContext,
    metrics: TerminalMetrics,
    surface: TerminalSurfaceWriter,
  ): PaintContext {
    onCreatePaintContext?.invoke(metrics)
    if (failNextCreatePaintContext) {
      failNextCreatePaintContext = false
      error("Simulated createPaintContext failure")
    }
    return delegate.createPaintContext(context, metrics, surface)
  }
}
