package codes.ingram.rcli.conformance.tier4

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.focus.FocusManager
import androidx.compose.remote.core.operations.ColorTheme
import androidx.compose.remote.core.operations.DrawText
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.PaintData
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.layout.ClickModifierOperation
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.PropertyBundleLookupOperation
import androidx.compose.remote.core.operations.layout.PropertyBundleModifierOperation
import androidx.compose.remote.core.operations.layout.PropertyKeys
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.managers.RowLayout
import androidx.compose.remote.core.operations.layout.modifiers.DimensionModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.ScrollModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import codes.ingram.rcli.tty.TerminalCapabilities
import codes.ingram.rcli.tty.TerminalProtocolOptions
import codes.ingram.rcli.tty.TerminalRendererFactory
import codes.ingram.rcli.tty.TerminalSession
import codes.ingram.rcli.tty.TerminalSessionConfig
import codes.ingram.rcli.tty.TerminalSize
import codes.ingram.rcli.tty.TestTerminalBackend
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Deterministic headless runner for Tier 4 interactive conformance tests driving
 * [TestTerminalBackend] and [TerminalSession] while observing rendered frames, [RemoteContext]
 * state, and emitted [HostActionEvent]s without wall-clock sleeps.
 */
class Tier4SessionHarness(
  initialSize: TerminalSize = TerminalSize(columns = 20, rows = 8),
  capabilities: TerminalCapabilities = FULL_CAPABILITIES,
  initialTheme: TerminalTheme = TerminalTheme.LIGHT,
  exitOnInterrupt: Boolean = true,
  clock: RemoteClock = RemoteClock.SYSTEM,
) : AutoCloseable {
  val backend: TestTerminalBackend = TestTerminalBackend(initialSize = initialSize)
  val actions: CopyOnWriteArrayList<HostActionEvent> = CopyOnWriteArrayList()

  private val frameLock = ReentrantLock()
  private val frameArrived = frameLock.newCondition()
  private var emittedFrames: Int = 0
  private var lastFrame: TerminalFrame? = null
  @Volatile private var capturedContext: RemoteContext? = null
  private var runJob: Job? = null

  private val delegateProfile: TerminalProfile = StandardTerminalProfile()

  private val trackingProfile: TerminalProfile =
    object : TerminalProfile by delegateProfile {
      override fun createPaintContext(
        context: RemoteContext,
        metrics: TerminalMetrics,
        surface: TerminalSurfaceWriter,
      ): PaintContext {
        capturedContext = context
        return delegateProfile.createPaintContext(context, metrics, surface)
      }
    }

  private val trackingEmitter: TerminalFrameEmitter =
    object : TerminalFrameEmitter {
      private val delegate = StandardFrameEmitter(ansiLevel = capabilities.ansiLevel)

      override fun emitFull(frame: TerminalFrame): String =
        delegate.emitFull(frame).also { recordFrame(frame) }

      override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String =
        delegate.emitDiff(previous, current).also { recordFrame(current) }
    }

  val session: TerminalSession =
    TerminalSession(
      backend = backend,
      config =
        TerminalSessionConfig(
          rendererFactory = TerminalRendererFactory.fixed(trackingProfile, trackingEmitter),
          capabilities = capabilities,
          initialTheme = initialTheme,
          protocol =
            TerminalProtocolOptions(
              probeCapabilities = false,
              exitOnInterrupt = exitOnInterrupt,
              idlePollTimeoutMs = 10L,
            ),
          onHostAction = { actions.add(it) },
        ),
      clock = clock,
    )

  /** Launches [TerminalSession.run] with [document] and waits until frame 1 is emitted. */
  fun start(scope: CoroutineScope, document: ByteArray, timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
    check(runJob == null) { "Tier4SessionHarness already started" }
    runJob = scope.launch(Dispatchers.Default) { session.run(document) }
    awaitFrameCount(minCount = 1, timeoutMs = timeoutMs)
  }

  /** Pushes raw VT/Kitty bytes and blocks until at least one new frame is rendered. */
  fun sendInputAndAwaitFrame(rawVtBytes: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
    val before = frameCount()
    backend.pushInput(rawVtBytes)
    awaitFrameCount(minCount = before + 1, timeoutMs = timeoutMs)
  }

  /** Runs [action] (e.g., `backend.resize(...)`) and waits for the resulting frame. */
  fun performAndAwaitFrame(timeoutMs: Long = DEFAULT_TIMEOUT_MS, action: () -> Unit) {
    val before = frameCount()
    action()
    awaitFrameCount(minCount = before + 1, timeoutMs = timeoutMs)
  }

  /** Triggers session exit via [trigger] and joins the runner coroutine within [timeoutMs]. */
  suspend fun stopAndJoin(timeoutMs: Long = DEFAULT_TIMEOUT_MS, trigger: () -> Unit) {
    val job = checkNotNull(runJob) { "Tier4SessionHarness was not started" }
    trigger()
    withTimeout(timeoutMs) { job.join() }
  }

  fun context(): RemoteContext = checkNotNull(capturedContext) { "RemoteContext not yet captured" }

  fun component(id: Int): Component {
    val doc = checkNotNull(context().document) { "CoreDocument not yet attached" }
    return checkNotNull(doc.getComponent(id)) { "Component $id not found" }
  }

  fun focusedPropertyValue(lookupValueId: Int): Int = context().getInteger(lookupValueId)

  fun focusedBounds(): FloatArray? {
    val ctx = context()
    val doc = checkNotNull(ctx.document) { "CoreDocument not yet attached" }
    val bounds = FloatArray(4)
    return if (doc.focusManager.getFocusedBounds(ctx, bounds)) bounds else null
  }

  fun latestFrame(): TerminalFrame = frameLock.withLock {
    checkNotNull(lastFrame) { "No frame emitted yet" }
  }

  fun latestFrameText(): String {
    val grid = latestFrame().grid
    return buildString {
      for (row in 0 until grid.rows) {
        for (col in 0 until grid.columns) {
          val cell = grid[col, row]
          if (!cell.isContinuation) append(cell.grapheme)
        }
        append('\n')
      }
    }
  }

  fun frameCount(): Int = frameLock.withLock { emittedFrames }

  override fun close() {
    session.close()
    backend.close()
  }

  private fun recordFrame(frame: TerminalFrame) {
    frameLock.withLock {
      emittedFrames++
      lastFrame = frame
      frameArrived.signalAll()
    }
  }

  private fun awaitFrameCount(minCount: Int, timeoutMs: Long) {
    var remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    frameLock.withLock {
      while (emittedFrames < minCount && remainingNanos > 0L) {
        remainingNanos = frameArrived.awaitNanos(remainingNanos)
      }
      check(emittedFrames >= minCount) {
        "Timed out after ${timeoutMs}ms waiting for frame #$minCount (current=$emittedFrames)"
      }
    }
  }

  companion object {
    const val DEFAULT_TIMEOUT_MS: Long = 3_000L

    val FULL_CAPABILITIES: TerminalCapabilities =
      TerminalCapabilities(
        ansiLevel = AnsiLevel.TRUECOLOR,
        synchronizedOutput = true,
        themeEvents = true,
        inBandResize = true,
        kittyKeyboard = true,
      )
  }
}

/** Shared RemoteCompose `.rc` document builders for Tier 4 interactive conformance tests. */
object Tier4Fixtures {
  const val FOCUS_TOP_LEFT_ID: Int = 11
  const val FOCUS_DISABLED_ID: Int = 19
  const val FOCUS_TOP_RIGHT_ID: Int = 12
  const val FOCUS_BOTTOM_LEFT_ID: Int = 21
  const val FOCUS_BOTTOM_RIGHT_ID: Int = 22

  const val LOOKUP_TOP_LEFT: Int = 511
  const val LOOKUP_DISABLED: Int = 519
  const val LOOKUP_TOP_RIGHT: Int = 512
  const val LOOKUP_BOTTOM_LEFT: Int = 521
  const val LOOKUP_BOTTOM_RIGHT: Int = 522

  const val ACTION_TOP_LEFT: Int = 1011
  const val ACTION_DISABLED: Int = 1019
  const val ACTION_TOP_RIGHT: Int = 1012
  const val ACTION_BOTTOM_LEFT: Int = 1021
  const val ACTION_BOTTOM_RIGHT: Int = 1022

  const val BUTTON_ID: Int = 10
  const val BUTTON_ACTION_ID: Int = 201
  const val SCROLL_COLUMN_ID: Int = 20

  const val RESIZE_BOX_ID: Int = 30
  const val THEME_COLOR_ID: Int = 45
  const val LIGHT_THEME_ARGB: Int = 0xFF112233.toInt()
  const val DARK_THEME_ARGB: Int = 0xFFDDEEFF.toInt()
  const val BANNER_VAR_NAME: String = "banner"

  /**
   * 2x2 grid of focusable boxes (`11`, `12` on row 0; `21`, `22` on row 1) with an explicitly
   * unfocusable disabled box (`19`, `CAN_FOCUS_FALSE`) positioned between `11` and `12`.
   */
  fun focusGridDocument(): ByteArray = encodeDocument { wb ->
    writeV8Header(wb, width = 160, height = 128)
    RootLayoutComponent.apply(wb, 1)
    ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
    LayoutComponentContent.apply(wb, 3)

    RowLayout.apply(wb, 4, -1, 0, 0, 0f)
    LayoutComponentContent.apply(wb, 5)
    writeFocusBox(wb, FOCUS_TOP_LEFT_ID, 110, LOOKUP_TOP_LEFT, ACTION_TOP_LEFT, canFocus = true)
    writeFocusBox(wb, FOCUS_DISABLED_ID, 190, LOOKUP_DISABLED, ACTION_DISABLED, canFocus = false)
    writeFocusBox(wb, FOCUS_TOP_RIGHT_ID, 120, LOOKUP_TOP_RIGHT, ACTION_TOP_RIGHT, canFocus = true)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)

    RowLayout.apply(wb, 6, -1, 0, 0, 0f)
    LayoutComponentContent.apply(wb, 7)
    writeFocusBox(
      wb,
      FOCUS_BOTTOM_LEFT_ID,
      210,
      LOOKUP_BOTTOM_LEFT,
      ACTION_BOTTOM_LEFT,
      canFocus = true,
    )
    writeFocusBox(
      wb,
      FOCUS_BOTTOM_RIGHT_ID,
      220,
      LOOKUP_BOTTOM_RIGHT,
      ACTION_BOTTOM_RIGHT,
      canFocus = true,
    )
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)

    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
  }

  /** Clickable box `[0..64)x[0..32)` above a scrollable column `[0..80)x[32..80)`. */
  fun pointerAndScrollDocument(): ByteArray = encodeDocument { wb ->
    writeV8Header(wb, width = 160, height = 128)
    RootLayoutComponent.apply(wb, 1)
    ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
    LayoutComponentContent.apply(wb, 3)

    BoxLayout.apply(wb, BUTTON_ID, -1, 0, 0)
    WidthModifierOperation.apply(wb, 0, 64f)
    HeightModifierOperation.apply(wb, 0, 32f)
    ClickModifierOperation.apply(wb)
    HostActionOperation.apply(wb, BUTTON_ACTION_ID)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)

    ColumnLayout.apply(wb, SCROLL_COLUMN_ID, -1, 0, 0, 0f)
    WidthModifierOperation.apply(wb, 0, 80f)
    HeightModifierOperation.apply(wb, 0, 48f)
    ScrollModifierOperation.apply(wb, 0, 0f, 120f, 0f)
    ContainerEnd.apply(wb)
    LayoutComponentContent.apply(wb, 21)
    BoxLayout.apply(wb, 22, -1, 0, 0)
    WidthModifierOperation.apply(wb, 0, 80f)
    HeightModifierOperation.apply(wb, 0, 160f)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)

    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
  }

  /** Fill-sized box paired with [ColorTheme], themed text sections, and a named banner variable. */
  fun dynamicResizeAndThemeDocument(initialBanner: String = "READY"): ByteArray =
    encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 128)
      TextData.apply(wb, 40, "LIGHT_LABEL")
      TextData.apply(wb, 41, "DARK_LABEL")
      TextData.apply(wb, 42, initialBanner)
      NamedVariable.apply(wb, 42, NamedVariable.STRING_TYPE, BANNER_VAR_NAME)
      TextData.apply(wb, 46, "accent")
      NamedVariable.apply(wb, THEME_COLOR_ID, NamedVariable.COLOR_TYPE, "accent")
      ColorTheme.apply(wb, THEME_COLOR_ID, 46, 0, 0, LIGHT_THEME_ARGB, DARK_THEME_ARGB)

      val paint =
        PaintBundle().apply {
          setColorId(THEME_COLOR_ID)
          setTextSize(16f)
        }
      PaintData.apply(wb, paint)
      DrawText.apply(wb, 42, 0, -1, 0, -1, 0f, 16f, false)
      Theme.apply(wb, Theme.LIGHT)
      DrawText.apply(wb, 40, 0, -1, 0, -1, 0f, 32f, false)
      Theme.apply(wb, Theme.DARK)
      DrawText.apply(wb, 41, 0, -1, 0, -1, 0f, 32f, false)
      Theme.apply(wb, Theme.UNSPECIFIED)

      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, RESIZE_BOX_ID, -1, 0, 0)
      WidthModifierOperation.apply(wb, DimensionModifierOperation.Type.FILL.ordinal, 1f)
      HeightModifierOperation.apply(wb, DimensionModifierOperation.Type.FILL.ordinal, 1f)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

  private fun writeFocusBox(
    wb: WireBuffer,
    componentId: Int,
    bundleId: Int,
    lookupValueId: Int,
    actionId: Int,
    canFocus: Boolean,
  ) {
    BoxLayout.apply(wb, componentId, -1, 0, 0)
    WidthModifierOperation.apply(wb, 0, 48f)
    HeightModifierOperation.apply(wb, 0, 32f)
    PropertyBundleModifierOperation.apply(
      wb,
      bundleId,
      -1,
      intArrayOf(PropertyKeys.FOCUSED, PropertyKeys.CAN_FOCUS),
      intArrayOf(
        FocusManager.FOCUSED_FALSE,
        if (canFocus) FocusManager.CAN_FOCUS_TRUE else FocusManager.CAN_FOCUS_FALSE,
      ),
    )
    ClickModifierOperation.apply(wb)
    HostActionOperation.apply(wb, actionId)
    ContainerEnd.apply(wb)
    PropertyBundleLookupOperation.apply(
      wb,
      lookupValueId,
      componentId,
      PropertyKeys.FOCUSED,
      FocusManager.FOCUSED_FALSE,
    )
    ContainerEnd.apply(wb)
  }

  private fun encodeDocument(build: (WireBuffer) -> Unit): ByteArray {
    val wb = WireBuffer()
    build(wb)
    return wb.buffer.copyOf(wb.size())
  }

  private fun writeV8Header(wb: WireBuffer, width: Int, height: Int) {
    wb.start(Operations.HEADER)
    wb.writeInt(76283905)
    wb.writeInt(2)
    wb.writeInt(0)
    wb.writeInt(3)
    writeIntProperty(wb, Header.DOC_WIDTH, width)
    writeIntProperty(wb, Header.DOC_HEIGHT, height)
    writeIntProperty(
      wb,
      Header.DOC_PROFILES,
      RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
    )
  }

  private fun writeIntProperty(wb: WireBuffer, key: Short, value: Int) {
    wb.writeShort(key.toInt())
    wb.writeShort(Int.SIZE_BYTES)
    wb.writeInt(value)
  }
}
