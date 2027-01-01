package codes.ingram.rcli.core.player

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operation
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.VariableSupport
import androidx.compose.remote.core.operations.ConditionalOperations
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.RootContentBehavior
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.layout.Container
import codes.ingram.rcli.core.context.BitmapLoader
import codes.ingram.rcli.core.context.DefaultBitmapLoader
import codes.ingram.rcli.core.context.SystemColorPalette
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.RenderResult
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.inspect.DocumentInspector
import codes.ingram.rcli.core.profile.ProfileCompatibilityReport
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalMetrics
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Protocol-agnostic RemoteCompose playback engine driving [CoreDocument] decoding, layout
 * measurement, themed painting onto a [MutableTerminalSurface], pointer/keyboard input routing,
 * named variable overrides, and deterministic [RemoteClock] synchronization.
 *
 * Viewport ([setViewport]), theme ([setTheme]), and variable overrides ([setVariableOverride]) may
 * be configured in any order before or after [load]. Calling [dumpLayoutTree] or [snapshotState]
 * requires a loaded document; calling [renderFrame] requires both a loaded document and a
 * configured viewport.
 */
public class TerminalDocumentPlayer(
  private val profile: TerminalProfile,
  private val clock: RemoteClock = RemoteClock.SYSTEM,
  private val bitmapLoader: BitmapLoader = DefaultBitmapLoader,
  private val onHostAction: (HostActionEvent) -> Unit = {},
  private val onHaptic: (Int) -> Unit = {},
  private val systemColorPalette: SystemColorPalette = SystemColorPalette.ANDROID_MATERIAL,
) {
  private var document: CoreDocument? = null
  private var context: TerminalRemoteContext? = null
  private var metrics: TerminalMetrics? = null
  private var surface: MutableTerminalSurface? = null
  private var paintContext: PaintContext? = null
  private var theme: TerminalTheme = TerminalTheme.UNKNOWN
  private var measureNeeded: Boolean = false
  private var lastMeasuredWidth: Float = Float.NaN
  private var lastMeasuredHeight: Float = Float.NaN
  private var lastMeasuredDensity: Float = Float.NaN

  private val variableOverrides: LinkedHashMap<String, VariableOverride> = LinkedHashMap()
  private val pointerTracker = PointerGestureTracker()
  private val textInputController = TextInputController()

  internal val activeDocument: CoreDocument?
    get() = document

  internal val activeContext: TerminalRemoteContext?
    get() = context

  /**
   * Decodes and initializes a RemoteCompose document from [bytes], replacing any previously loaded
   * document and returning its [ProfileCompatibilityReport] for [profile].
   *
   * If [bytes] is empty or malformed, throws [IllegalArgumentException] without modifying any
   * previously loaded document state.
   */
  public fun load(bytes: ByteArray): ProfileCompatibilityReport {
    require(bytes.isNotEmpty()) { "RemoteCompose document bytes must not be empty" }
    val newDocument = decodeDocument(bytes, clock)
    val newContext =
      TerminalRemoteContext(
        clock = clock,
        bitmapLoader = bitmapLoader,
        onHostAction = onHostAction,
        onHaptic = onHaptic,
        systemColorPalette = systemColorPalette,
      )
    wireDocumentCallbacks(newDocument)

    val activeMetrics = metrics
    val newSurface = activeMetrics?.let { MutableTerminalSurface(it.columns, it.rows) }
    val newPaintContext =
      if (activeMetrics != null && newSurface != null) {
        createConfiguredPaintContext(newContext, activeMetrics, newSurface)
      } else {
        null
      }

    if (activeMetrics != null) {
      applyViewportGeometry(newContext, activeMetrics, newDocument)
    }
    val mappedTheme = theme.toRemoteTheme()
    newContext.setDocLoadTime()
    newContext.currentTime = clock.millis()
    newContext.animationTime = 0f
    newContext.theme = mappedTheme
    newContext.paintTheme = mappedTheme
    for ((name, override) in variableOverrides) {
      override.applyTo(name, newContext)
    }

    val supportsShaders = profile.opcodeSupport(Operations.DATA_SHADER) != SupportLevel.UNSUPPORTED
    val initResult = runCatching {
      newDocument.initializeContext(newContext)
      if (supportsShaders) {
        newDocument.checkShaders(newContext) { true }
      }
      if (activeMetrics != null) {
        applyViewportGeometry(newContext, activeMetrics, newDocument)
      }
      applyPaletteToColorThemes(newDocument, newContext, mappedTheme)
      applyThemeToLoadedDocument(newDocument, newContext, mappedTheme)
    }
    val initFailure = initResult.exceptionOrNull()
    if (initFailure != null) {
      if (initFailure is Error) throw initFailure
      throw IllegalArgumentException(
        "Malformed RemoteCompose document: ${initFailure.message}",
        initFailure,
      )
    }

    resetPreviousSessionState()
    document = newDocument
    context = newContext
    surface = newSurface
    paintContext = newPaintContext
    measureNeeded = true
    lastMeasuredWidth = Float.NaN
    lastMeasuredHeight = Float.NaN
    lastMeasuredDensity = Float.NaN
    return DocumentInspector.buildCompatibilityReport(newDocument, profile)
  }

  /**
   * Configures the active viewport geometry ([metrics]). May be called before or after [load];
   * recreates the backing [MutableTerminalSurface] and profile [PaintContext] when a document is
   * loaded and marks layout measurement as needed.
   */
  public fun setViewport(metrics: TerminalMetrics) {
    val activeContext = context
    if (activeContext == null) {
      this.metrics = metrics
      return
    }
    val newSurface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val newPaintContext = createConfiguredPaintContext(activeContext, metrics, newSurface)
    this.metrics = metrics
    applyViewportGeometry(activeContext, metrics, document)
    surface = newSurface
    paintContext = newPaintContext
    measureNeeded = true
    document?.rootLayoutComponent?.invalidateMeasure()
  }

  /**
   * Sets the active [TerminalTheme] polarity, mapping [TerminalTheme.LIGHT] to [Theme.LIGHT],
   * [TerminalTheme.DARK] to [Theme.DARK], and [TerminalTheme.UNKNOWN] to [Theme.UNSPECIFIED]. May
   * be called before or after [load].
   */
  public fun setTheme(theme: TerminalTheme) {
    this.theme = theme
    val activeDocument = document ?: return
    val activeContext = context ?: return
    applyThemeToLoadedDocument(activeDocument, activeContext, theme.toRemoteTheme())
  }

  /**
   * Registers or updates a host override for named variable [name].
   *
   * Supported [value] types are [String], [Float], [Int], [Boolean], [Long],
   * [codes.ingram.rcli.core.surface.TerminalColor.Rgb], and
   * [codes.ingram.rcli.core.context.DecodedBitmap]. May be called before or after [load].
   *
   * @throws IllegalArgumentException if [name] is blank or [value] is an unsupported type.
   */
  public fun setVariableOverride(name: String, value: Any) {
    require(name.isNotBlank()) { "Variable name must not be blank" }
    val override = parseVariableOverride(name, value)
    val previous = variableOverrides.put(name, override)
    val activeContext = context ?: return
    if (previous != null && previous.channel != override.channel) {
      previous.clearFrom(name, activeContext)
      if (previous.channel == OverrideChannel.COLOR) {
        document?.let { applyThemeToLoadedDocument(it, activeContext, theme.toRemoteTheme()) }
      }
    }
    override.applyTo(name, activeContext)
  }

  /**
   * Clears any host override previously configured for [name] via [setVariableOverride].
   *
   * Immediately clears the matching typed override channel on the active context across all
   * supported types (`String`, `Float`, `Int`, `Boolean`, `Long`, `TerminalColor.Rgb`, and
   * `DecodedBitmap`), restores any captured document baseline value (and active theme color for
   * `ColorTheme` variables), and removes [name] from stored overrides so subsequent [load] calls do
   * not re-apply it.
   *
   * @throws IllegalArgumentException if [name] is blank.
   */
  public fun clearVariableOverride(name: String) {
    require(name.isNotBlank()) { "Variable name must not be blank" }
    val removed = variableOverrides.remove(name) ?: return
    val activeContext = context ?: return
    removed.clearFrom(name, activeContext)
    if (removed.channel == OverrideChannel.COLOR) {
      document?.let { applyThemeToLoadedDocument(it, activeContext, theme.toRemoteTheme()) }
    }
  }

  /**
   * Dispatches a pointer [event] into the loaded document, converting cell coordinates to cell
   * centers when sub-cell pixel coordinates are omitted. Returns `false` if no document or viewport
   * is currently configured.
   */
  public fun dispatchPointer(event: TerminalInputEvent.Pointer): Boolean {
    val activeDocument = document ?: return false
    val activeContext = context ?: return false
    val activeMetrics = metrics ?: return false
    return pointerTracker.dispatch(event, activeDocument, activeContext, activeMetrics)
  }

  /**
   * Dispatches a keyboard [event] into the active `TextInputSession` (when editing) or the
   * document's `FocusManager`.
   *
   * Key [codes.ingram.rcli.core.events.KeyEventType.RELEASE] transitions are ignored and return
   * `false`. During an active text input session, unmodified character keys insert Unicode scalar
   * code points at the caret, `Backspace`/`Delete` edit by full code point (handling surrogate
   * pairs cleanly), `Left`/`Right`/`Home`/`End` move the caret, `Up`/`Down`/`PageUp`/`PageDown` are
   * consumed without shifting focus, `Enter` commits single-line inputs or inserts a newline for
   * multi-line inputs, `Escape` ends the session, `Tab` ends the session before advancing focus,
   * and command-modified keys (`Ctrl`/`Alt`/`Meta`) return `false` without mutating focus or editor
   * state. Returns `false` when no document is loaded.
   */
  public fun dispatchKey(event: TerminalInputEvent.Key): Boolean {
    val activeDocument = document ?: return false
    val activeContext = context ?: return false
    return PlayerKeyRouter.dispatchKey(
      event = event,
      document = activeDocument,
      context = activeContext,
      textInput = textInputController,
    )
  }

  /**
   * Measures (when needed), resets the surface and paint context, paints the loaded document for
   * the current [clock] timestamp and [theme], and returns a [RenderResult] containing an isolated
   * frame snapshot and repaint scheduling metadata.
   *
   * @throws IllegalStateException if no document has been loaded or no viewport has been set.
   */
  public fun renderFrame(): RenderResult {
    val activeDocument = checkNotNull(document) { "Cannot renderFrame before load()" }
    val activeContext = checkNotNull(context) { "Cannot renderFrame before load()" }
    val activeMetrics = checkNotNull(metrics) { "Cannot renderFrame before setViewport()" }
    val activeSurface = checkNotNull(surface) { "Cannot renderFrame before setViewport()" }
    val activePaintContext =
      checkNotNull(paintContext) { "Cannot renderFrame before setViewport()" }

    applyViewportGeometry(activeContext, activeMetrics, activeDocument)
    syncClockTime(activeDocument, activeContext)

    val widthPx = activeMetrics.viewportPixelWidth
    val heightPx = activeMetrics.viewportPixelHeight
    val density = activeMetrics.density
    val viewportChanged =
      lastMeasuredWidth != widthPx ||
        lastMeasuredHeight != heightPx ||
        lastMeasuredDensity != density
    val root = activeDocument.rootLayoutComponent
    val forcedMeasure = root != null && (measureNeeded || viewportChanged)
    val prevAnimEnabled = activeContext.isAnimationEnabled
    if (viewportChanged) {
      activeContext.isAnimationEnabled = false
    }
    var rootNeedsRepaintAfterPaint: Boolean
    val remoteTheme = theme.toRemoteTheme()
    try {
      if (root != null && forcedMeasure) {
        root.invalidateMeasure()
      }

      activeSurface.reset()
      activePaintContext.reset()
      activeDocument.paint(activeContext, remoteTheme)
      rootNeedsRepaintAfterPaint =
        if (viewportChanged) {
          settleViewportChangedFrame(
            document = activeDocument,
            context = activeContext,
            surface = activeSurface,
            paintContext = activePaintContext,
            remoteTheme = remoteTheme,
            initialRootNeedsRepaint = root?.doesNeedsRepaint() == true,
          )
        } else {
          root?.doesNeedsRepaint() == true
        }

      lastMeasuredWidth = widthPx
      lastMeasuredHeight = heightPx
      lastMeasuredDensity = density
      measureNeeded = false
    } finally {
      activeContext.isAnimationEnabled = prevAnimEnabled
    }

    val paintRequestedRepaint = activePaintContext.doesNeedsRepaint()
    activePaintContext.clearNeedsRepaint()
    val stateWakeMs = activeContext.updateOps()
    val docRepaint =
      resolveDocumentRepaint(
        document = activeDocument,
        forcedMeasure = forcedMeasure,
        paintRequestedRepaint = paintRequestedRepaint,
        rootNeedsRepaintAfterPaint = rootNeedsRepaintAfterPaint,
      )
    val nextWakeDelayMs =
      resolveNextWakeDelayMs(
        paintRequestedRepaint = paintRequestedRepaint,
        docRepaint = docRepaint,
        stateWakeMs = stateWakeMs,
      )

    return RenderResult(
      frame = activeSurface.buildFrame(),
      needsRepaint = nextWakeDelayMs != null,
      nextWakeDelayMs = nextWakeDelayMs,
    )
  }

  /**
   * Returns the canonical Tier 2 layout tree dump of the loaded document via
   * [DocumentInspector.dumpLayoutTree] (or `""` if the document has no root layout component).
   *
   * @throws IllegalStateException if no document has been loaded.
   */
  public fun dumpLayoutTree(): String {
    val activeDocument = checkNotNull(document) { "Cannot dumpLayoutTree before load()" }
    return DocumentInspector.dumpLayoutTree(activeDocument)
  }

  /**
   * Returns a deterministic snapshot of live tracked state IDs via
   * [TerminalRemoteContext.snapshotState].
   *
   * @throws IllegalStateException if no document has been loaded.
   */
  public fun snapshotState(): Map<Int, Any?> {
    val activeContext = checkNotNull(context) { "Cannot snapshotState before load()" }
    return activeContext.snapshotState()
  }

  private fun wireDocumentCallbacks(targetDocument: CoreDocument) {
    targetDocument.addIdActionListener { id, metadata ->
      onHostAction(HostActionEvent.IdAction(id, metadata ?: ""))
    }
    targetDocument.addActionCallback { name, value ->
      onHostAction(HostActionEvent.NamedAction(name, value))
    }
    targetDocument.setHapticEngine { hapticType -> onHaptic(hapticType) }
  }

  private fun createConfiguredPaintContext(
    targetContext: TerminalRemoteContext,
    targetMetrics: TerminalMetrics,
    targetSurface: MutableTerminalSurface,
  ): PaintContext {
    val created = profile.createPaintContext(targetContext, targetMetrics, targetSurface)
    created.setTextInputSupport(textInputController)
    targetContext.setPaintContext(created)
    return created
  }

  private fun applyViewportGeometry(
    targetContext: TerminalRemoteContext,
    targetMetrics: TerminalMetrics,
    targetDocument: CoreDocument?,
  ) {
    val widthPx = targetMetrics.viewportPixelWidth
    val heightPx = targetMetrics.viewportPixelHeight
    targetContext.mWidth = widthPx
    targetContext.mHeight = heightPx
    targetContext.mViewportWidth = widthPx
    targetContext.mViewportHeight = heightPx
    targetContext.density = targetMetrics.density
    targetContext.loadFloat(RemoteContext.ID_DENSITY, targetMetrics.density)
    targetContext.loadFloat(
      RemoteContext.ID_FONT_SIZE,
      DEFAULT_FONT_SIZE_SP * targetMetrics.density,
    )
    val useNominalWindowSize =
      targetDocument != null &&
        targetDocument.contentSizing == RootContentBehavior.SIZING_SCALE &&
        targetDocument.width > 0 &&
        targetDocument.height > 0
    val windowWidth = if (useNominalWindowSize) targetDocument.width.toFloat() else widthPx
    val windowHeight = if (useNominalWindowSize) targetDocument.height.toFloat() else heightPx
    targetContext.mRemoteComposeState.setWindowWidth(windowWidth)
    targetContext.mRemoteComposeState.setWindowHeight(windowHeight)
  }

  private fun applyPaletteToColorThemes(
    targetDocument: CoreDocument,
    targetContext: TerminalRemoteContext,
    mappedTheme: Int,
  ) {
    val themedColors = targetDocument.themedColors ?: return
    for (colorTheme in themedColors) {
      val light =
        systemColorPalette.resolveGroupColor(colorTheme.mColorGroupName, colorTheme.mLightModeIndex)
      val dark =
        systemColorPalette.resolveGroupColor(colorTheme.mColorGroupName, colorTheme.mDarkModeIndex)
      if (light != null) colorTheme.mLightMode = light
      if (dark != null) colorTheme.mDarkMode = dark
      if ((light != null || dark != null) && mappedTheme == Theme.UNSPECIFIED) {
        colorTheme.apply(targetContext)
      }
    }
  }

  private fun applyThemeToLoadedDocument(
    targetDocument: CoreDocument,
    targetContext: TerminalRemoteContext,
    mappedTheme: Int,
  ) {
    targetContext.theme = mappedTheme
    targetContext.paintTheme = mappedTheme
    val themedColors = targetDocument.themedColors
    if (themedColors != null) {
      for (colorTheme in themedColors) {
        colorTheme.setTheme(targetContext, mappedTheme)
      }
    }
  }

  private fun syncClockTime(targetDocument: CoreDocument, targetContext: TerminalRemoteContext) {
    val nowMs = clock.millis()
    val elapsedSec = (nowMs - targetContext.docLoadTime) / MILLIS_PER_SECOND
    val prevAnimationTime = targetContext.animationTime
    targetContext.currentTime = nowMs
    targetContext.animationTime = elapsedSec
    targetContext.loadFloat(RemoteContext.ID_ANIMATION_TIME, elapsedSec)
    targetContext.loadFloat(RemoteContext.ID_ANIMATION_DELTA_TIME, elapsedSec - prevAnimationTime)
    targetDocument.updateTime(targetContext)
  }

  private fun resetPreviousSessionState() {
    textInputController.endActiveSession()
    pointerTracker.reset()
    document?.focusManager?.reset()
  }

  private companion object {
    private const val MILLIS_PER_SECOND: Float = 1000f
    private const val DEFAULT_FONT_SIZE_SP: Float = 14f
  }
}

private const val MAX_INITIAL_SETTLE_PASSES: Int = 4

@Suppress("LongParameterList") // Internal helper grouping active renderFrame state cleanly.
private fun settleViewportChangedFrame(
  document: CoreDocument,
  context: TerminalRemoteContext,
  surface: MutableTerminalSurface,
  paintContext: PaintContext,
  remoteTheme: Int,
  initialRootNeedsRepaint: Boolean,
): Boolean {
  // ConditionalOperations.paint() evaluates updateVariables() for all children in a pre-pass
  // before calling apply() on each child. When initial layout or viewport geometry updates
  // (e.g., ComponentValue) feed a multi-hop variable chain inside ConditionalOperations,
  // downstream VariableSupport ops remain dirty after Pass 1. Re-paint while animations are
  // still disabled until those conditional variable chains converge (capped at
  // MAX_INITIAL_SETTLE_PASSES) so Frame 1 reflects settled transforms and bounds.
  val root = document.rootLayoutComponent
  var rootNeedsRepaint = initialRootNeedsRepaint
  var previousDirtyOps: Set<Operation>? = null
  var settlePass = 0
  while (settlePass < MAX_INITIAL_SETTLE_PASSES) {
    val currentDirtyOps = collectDirtyConditionalVariableOps(document.operations)
    if (currentDirtyOps.isEmpty() || currentDirtyOps == previousDirtyOps) {
      break
    }
    previousDirtyOps = currentDirtyOps
    surface.reset()
    paintContext.reset()
    paintContext.clearNeedsRepaint()
    document.paint(context, remoteTheme)
    rootNeedsRepaint = root?.doesNeedsRepaint() == true
    settlePass++
  }
  if (root != null && root.needsMeasure()) {
    // DimensionModifierOperation.updateVariables() calls root.invalidateMeasure() when a
    // responsive expression changes mOutValue during paint()'s layout pass. Settle the
    // trailing dirty flag while animations are still disabled so Frame 1 reflects final
    // bounds and subsequent frames do not leak a post-resize animation.
    root.layout(context)
    root.mNeedsRepaint = rootNeedsRepaint
  }
  return rootNeedsRepaint
}

private fun collectDirtyConditionalVariableOps(operations: List<Operation?>?): Set<Operation> {
  if (!hasDirtyConditionalVariableOp(operations, insideConditional = false)) return emptySet()
  val dirty = Collections.newSetFromMap(IdentityHashMap<Operation, Boolean>())
  collectDirtyConditionalVariableOpsInto(operations, insideConditional = false, output = dirty)
  return dirty
}

private fun hasDirtyConditionalVariableOp(
  operations: List<Operation?>?,
  insideConditional: Boolean,
): Boolean {
  if (operations == null) return false
  for (i in operations.indices) {
    val op = operations[i] ?: continue
    if (insideConditional && op is VariableSupport && op.isDirty) {
      return true
    }
    val nextInside = insideConditional || op is ConditionalOperations
    if (op is Container && hasDirtyConditionalVariableOp(op.list, nextInside)) {
      return true
    }
  }
  return false
}

private fun collectDirtyConditionalVariableOpsInto(
  operations: List<Operation?>?,
  insideConditional: Boolean,
  output: MutableSet<Operation>,
) {
  if (operations == null) return
  for (i in operations.indices) {
    val op = operations[i] ?: continue
    if (insideConditional && op is VariableSupport && op.isDirty) {
      output.add(op)
    }
    val nextInside = insideConditional || op is ConditionalOperations
    if (op is Container) {
      collectDirtyConditionalVariableOpsInto(op.list, nextInside, output)
    }
  }
}

private fun resolveDocumentRepaint(
  document: CoreDocument,
  forcedMeasure: Boolean,
  paintRequestedRepaint: Boolean,
  rootNeedsRepaintAfterPaint: Boolean,
): Int {
  val rawRepaint = document.needsRepaint()
  val root = document.rootLayoutComponent
  val spuriousPrePaintMeasureRepaint =
    forcedMeasure &&
      rawRepaint == 1 &&
      !paintRequestedRepaint &&
      !rootNeedsRepaintAfterPaint &&
      root?.needsBoundsAnimation() != true &&
      !document.needsMeasure()
  return if (spuriousPrePaintMeasureRepaint) 0 else rawRepaint
}

private fun resolveNextWakeDelayMs(
  paintRequestedRepaint: Boolean,
  docRepaint: Int,
  stateWakeMs: Int,
): Long? =
  when {
    paintRequestedRepaint || docRepaint == 1 || stateWakeMs in 0..1 -> 0L
    docRepaint > 1 && stateWakeMs > 1 -> minOf(docRepaint, stateWakeMs).toLong()
    docRepaint > 1 -> docRepaint.toLong()
    stateWakeMs > 1 -> stateWakeMs.toLong()
    else -> null
  }

private const val HEADER_VERSION_PREFIX_BYTES: Int = 13
private const val HEADER_MAGIC_THRESHOLD: Int = 0x10000
private const val HEADER_MAJOR_VERSION_MASK: Int = 0xFFFF

private fun validateHeaderPrefix(bytes: ByteArray) {
  require(bytes.size >= HEADER_VERSION_PREFIX_BYTES) {
    "Truncated RemoteCompose header: expected at least $HEADER_VERSION_PREFIX_BYTES bytes, " +
      "got ${bytes.size}"
  }
  val input = DataInputStream(ByteArrayInputStream(bytes))
  val opCode = input.readUnsignedByte()
  require(opCode == Operations.HEADER) {
    "Invalid RemoteCompose header opcode: expected ${Operations.HEADER}, got $opCode"
  }
  val rawMajor = input.readInt()
  val minor = input.readInt()
  val patch = input.readInt()
  val major =
    if (rawMajor < HEADER_MAGIC_THRESHOLD) {
      rawMajor
    } else {
      rawMajor and HEADER_MAJOR_VERSION_MASK
    }
  require(major >= 1 && minor >= 0 && patch >= 0) {
    "Invalid RemoteCompose header version: $major.$minor.$patch"
  }
}

private fun decodeDocument(bytes: ByteArray, clock: RemoteClock): CoreDocument {
  val decodeResult = runCatching {
    validateHeaderPrefix(bytes)
    val header = Header.readDirect(ByteArrayInputStream(bytes))
    val wireBuffer = BoundsCheckedWireBuffer(bytes.copyOf())
    val apiLevel = Header.peekApiLevel(wireBuffer)
    val profiles = if (apiLevel >= REMOTE_COMPOSE_API_LEVEL_V7) header.profiles else 0
    val buffer =
      RemoteComposeBuffer().apply {
        setBuffer(wireBuffer)
        installBoundsCheckedCompanionOperations(apiLevel = apiLevel, profiles = profiles)
      }
    val decoded = CoreDocument(clock).apply { initFromBuffer(buffer) }
    val finalWireBuffer = buffer.buffer
    require(finalWireBuffer.index <= finalWireBuffer.size()) {
      "Truncated RemoteCompose stream: read index ${finalWireBuffer.index} > " +
        "size ${finalWireBuffer.size()}"
    }
    decoded
  }
  val failure = decodeResult.exceptionOrNull()
  if (failure != null) {
    if (failure is Error) throw failure
    throw IllegalArgumentException(
      "Failed to decode RemoteCompose document: ${failure.message}",
      failure,
    )
  }
  val decoded = decodeResult.getOrThrow()
  require(decoded.operations.firstOrNull() is Header) {
    "Invalid RemoteCompose document: missing leading Header operation"
  }
  require(decoded.operations.count { it is Header } == 1) {
    "Invalid RemoteCompose document: unexpected duplicate Header operations"
  }
  return decoded
}

private fun TerminalTheme.toRemoteTheme(): Int =
  when (this) {
    TerminalTheme.LIGHT -> Theme.LIGHT
    TerminalTheme.DARK -> Theme.DARK
    TerminalTheme.UNKNOWN -> Theme.UNSPECIFIED
  }
