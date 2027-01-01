package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.Theme
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.corpus.CuratedFixture
import codes.ingram.rcli.conformance.corpus.SyntheticFixture
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureCatalog
import codes.ingram.rcli.conformance.tier2.SkikoReferencePaintContext
import codes.ingram.rcli.core.context.SystemColorPalette
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import java.io.ByteArrayInputStream
import java.util.Arrays
import java.util.Collections
import java.util.Objects
import kotlin.math.ceil

/** Text measurement model used by the Tier 1 reference [PaintContext]. */
enum class ReferenceTextMetrics {
  /** Fixed monospace cell-grid metrics (`metrics.cellPixelWidth x metrics.cellPixelHeight`). */
  FIXED_CELL,

  /** Skiko `DejaVuSansMono.ttf` glyph metrics matching Skia-backed profiles (e.g., Kitty). */
  SKIKO,
}

/** Deterministic action applied to both reference and candidate engines before a frame render. */
sealed interface TraceStepAction {
  /**
   * Applies a named override (`String`, `Float`, `Int`, `Boolean`, `Long`, or [TerminalColor.Rgb]).
   */
  data class SetOverride(val name: String, val value: Any) : TraceStepAction {
    init {
      validateOverrideEntry(name, value)
    }
  }

  /** Clears a previously configured named variable override on both engines. */
  data class ClearOverride(val name: String) : TraceStepAction {
    init {
      require(name.isNotBlank()) { "Override variable name must not be blank" }
    }
  }

  /** Switches active theme polarity on both engines. */
  data class SetTheme(val theme: TerminalTheme) : TraceStepAction

  /** Dispatches a primary click (`touchDown`, `touchUp`, `onClick`) at `(pixelX, pixelY)`. */
  data class Click(val pixelX: Float, val pixelY: Float) : TraceStepAction {
    init {
      require(pixelX.isFinite() && pixelY.isFinite()) {
        "Click coordinates must be finite, were ($pixelX, $pixelY)"
      }
    }
  }
}

/** Single timestamped playback frame in a [StateTraceConfig] schedule. */
data class TraceFrameStep(
  val timeOffsetMs: Long,
  val actions: List<TraceStepAction> = emptyList(),
) {
  init {
    require(timeOffsetMs >= 0L) { "timeOffsetMs must be >= 0, was $timeOffsetMs" }
  }
}

/** Configuration driving a multi-frame Tier 1 differential state-trace run. */
data class StateTraceConfig(
  val metrics: TerminalMetrics = StateTraceRunner.DEFAULT_METRICS,
  val theme: TerminalTheme = TerminalTheme.UNKNOWN,
  val initialEpochMillis: Long = FakeRemoteClock.DEFAULT_EPOCH_MILLIS,
  val initialOverrides: Map<String, Any> = emptyMap(),
  val frames: List<TraceFrameStep> = StateTraceRunner.DEFAULT_FRAMES,
  val referenceTextMetrics: ReferenceTextMetrics = ReferenceTextMetrics.FIXED_CELL,
) {
  init {
    require(frames.isNotEmpty()) { "frames must not be empty" }
    for (i in 1 until frames.size) {
      require(frames[i].timeOffsetMs >= frames[i - 1].timeOffsetMs) {
        "frames timeOffsetMs must be non-decreasing: " +
          "frame ${i - 1}=${frames[i - 1].timeOffsetMs}, frame $i=${frames[i].timeOffsetMs}"
      }
    }
    initialOverrides.forEach(::validateOverrideEntry)
  }
}

/** Per-frame divergence between reference and candidate canonical state traces. */
data class FrameTraceDiff(
  val frameIndex: Int,
  val timeOffsetMs: Long,
  val referenceTrace: String,
  val candidateTrace: String,
  val detail: String,
)

/** Differential Tier 1 comparison result for a single RemoteCompose document. */
data class StateTraceResult(
  val fixtureId: String,
  val profileId: String,
  val frameCount: Int,
  val referenceTraces: List<String>,
  val candidateTraces: List<String>,
  val referenceHostActions: List<HostActionEvent>,
  val candidateHostActions: List<HostActionEvent>,
  val referenceHaptics: List<Int>,
  val candidateHaptics: List<Int>,
  val diffs: List<FrameTraceDiff>,
) {
  /** `true` if every frame's state trace, chronological host action list, and haptics matched. */
  val passed: Boolean
    get() =
      diffs.isEmpty() &&
        hostActionsEqual(referenceHostActions, candidateHostActions) &&
        referenceHaptics == candidateHaptics

  /** Formats a concise diagnostic summary including trace, host-action, and haptic divergences. */
  fun formatSummary(): String = buildString {
    val status = if (passed) "PASS" else "FAIL"
    append("Tier 1 State Trace [$status] fixture='$fixtureId' ")
    append("profile='$profileId' frames=$frameCount")
    if (diffs.isNotEmpty()) append(" | traceDiffs=$diffs")
    if (!hostActionsEqual(referenceHostActions, candidateHostActions)) {
      append(" | hostActions(ref=${formatHostActions(referenceHostActions)}, ")
      append("cand=${formatHostActions(candidateHostActions)})")
    }
    if (referenceHaptics != candidateHaptics) {
      append(" | haptics(ref=$referenceHaptics, cand=$candidateHaptics)")
    }
  }
}

/** Aggregated Tier 1 differential conformance results across a corpus of fixtures. */
data class StateTraceSuiteResult(val profileId: String, val results: List<StateTraceResult>) {
  /** Total number of fixtures evaluated in this suite. */
  val totalCount: Int
    get() = results.size

  /** Number of fixtures that passed all state-trace, host-action, and haptic assertions. */
  val passedCount: Int
    get() = results.count { it.passed }

  /** `true` if every evaluated fixture in [results] passed. */
  val passed: Boolean
    get() = passedCount == totalCount

  /** Subset of [results] whose differential verification failed. */
  val failures: List<StateTraceResult>
    get() = results.filterNot { it.passed }
}

/**
 * Tier 1 differential state-trace harness comparing [TerminalDocumentPlayer] against the headless
 * oracle ([ReferenceHeadlessRemoteContext] paired with [FixedCellReferencePaintContext] or
 * [SkikoReferencePaintContext]) under identical clocks, viewports, themes, overrides, and clicks.
 */
object StateTraceRunner {
  /** Default 400x400 px viewport matching `CuratedCorpusLoaderTest` fallback dimensions. */
  val DEFAULT_METRICS: TerminalMetrics = TerminalMetrics(columns = 50, rows = 25)

  /**
   * Default five-frame timeline (`0, 16, 33, 100, 1000 ms`) exercising animations and clock ticks.
   */
  val DEFAULT_FRAMES: List<TraceFrameStep> =
    Collections.unmodifiableList(listOf(0L, 16L, 33L, 100L, 1000L).map(::TraceFrameStep))

  /**
   * Header system variable IDs (`ID_WINDOW_WIDTH = 5`, `ID_WINDOW_HEIGHT = 6`) written by
   * `ReferenceHeadlessRemoteContext.header(...)` that `TerminalRemoteContext` does not track in
   * `snapshotState()` because `TerminalDocumentPlayer` updates viewport dimensions directly via
   * `mRemoteComposeState.setWindowWidth/Height`. Expressions reading `FLOAT_WINDOW_WIDTH` or
   * `FLOAT_WINDOW_HEIGHT` still materialize their computed results into tracked variable IDs.
   */
  internal val UNTRACKED_PLAYER_HEADER_SYSTEM_IDS: Set<Int> =
    setOf(RemoteContext.ID_WINDOW_WIDTH, RemoteContext.ID_WINDOW_HEIGHT)

  /** Returns [TerminalMetrics] whose cell grid covers at least `widthPx x heightPx` pixels. */
  fun metricsForViewport(widthPx: Int, heightPx: Int): TerminalMetrics {
    require(widthPx > 0) { "widthPx must be > 0, was $widthPx" }
    require(heightPx > 0) { "heightPx must be > 0, was $heightPx" }
    val cols = ceil(widthPx.toDouble() / TerminalMetrics.DEFAULT_CELL_PIXEL_WIDTH).toInt()
    val rows = ceil(heightPx.toDouble() / TerminalMetrics.DEFAULT_CELL_PIXEL_HEIGHT).toInt()
    return TerminalMetrics(columns = cols, rows = rows)
  }

  /** Builds a default [StateTraceConfig] sized to [fixture]'s nominal viewport. */
  fun defaultConfigFor(fixture: SyntheticFixture): StateTraceConfig =
    StateTraceConfig(metrics = metricsForViewport(fixture.width, fixture.height))

  /** Runs a multi-frame differential state-trace comparison on raw `.rc` [bytes]. */
  fun runDocument(
    fixtureId: String,
    bytes: ByteArray,
    profile: TerminalProfile = StandardTerminalProfile(),
    config: StateTraceConfig = StateTraceConfig(),
  ): StateTraceResult {
    require(fixtureId.isNotBlank()) { "fixtureId must not be blank" }
    require(bytes.isNotEmpty()) { "Document bytes must not be empty" }

    val candidateClock = FakeRemoteClock(config.initialEpochMillis)
    val candidateHostActions = ArrayList<HostActionEvent>()
    val candidateHaptics = ArrayList<Int>()
    val player =
      TerminalDocumentPlayer(
          profile = profile,
          clock = candidateClock,
          onHostAction = candidateHostActions::add,
          onHaptic = candidateHaptics::add,
          systemColorPalette = SystemColorPalette.NONE,
        )
        .apply {
          setViewport(config.metrics)
          setTheme(config.theme)
          config.initialOverrides.forEach(::setVariableOverride)
          load(bytes)
        }

    val reference = ReferenceSession(bytes, config)
    val referenceTraces = ArrayList<String>(config.frames.size)
    val candidateTraces = ArrayList<String>(config.frames.size)
    val diffs = ArrayList<FrameTraceDiff>()

    config.frames.forEachIndexed { frameIndex, step ->
      val frameEpochMs = Math.addExact(config.initialEpochMillis, step.timeOffsetMs)
      candidateClock.setMillis(frameEpochMs)
      reference.setClockMillis(frameEpochMs)
      for (action in step.actions) {
        applyActionToCandidate(player, config.metrics, action)
        reference.applyAction(action)
      }
      player.renderFrame()
      reference.renderFrame(frameIndex)

      val (refTrace, refColorIds) = filterReferenceTrace(reference.formatTrace(frameIndex))
      val candTrace = formatCandidateTrace(frameIndex, player.snapshotState(), refColorIds)
      referenceTraces.add(refTrace)
      candidateTraces.add(candTrace)
      if (refTrace != candTrace) {
        diffs.add(
          FrameTraceDiff(
            frameIndex,
            step.timeOffsetMs,
            refTrace,
            candTrace,
            describeTokenDiff(refTrace, candTrace),
          ),
        )
      }
    }

    return StateTraceResult(
      fixtureId = fixtureId,
      profileId = profile.id,
      frameCount = config.frames.size,
      referenceTraces = Collections.unmodifiableList(referenceTraces),
      candidateTraces = Collections.unmodifiableList(candidateTraces),
      referenceHostActions = Collections.unmodifiableList(reference.hostActions()),
      candidateHostActions = Collections.unmodifiableList(candidateHostActions.toList()),
      referenceHaptics = Collections.unmodifiableList(reference.haptics()),
      candidateHaptics = Collections.unmodifiableList(candidateHaptics.toList()),
      diffs = Collections.unmodifiableList(diffs),
    )
  }

  /** Runs a Tier 1 comparison on a [SyntheticFixture]. */
  fun runSyntheticFixture(
    fixture: SyntheticFixture,
    profile: TerminalProfile = StandardTerminalProfile(),
    config: StateTraceConfig = defaultConfigFor(fixture),
  ): StateTraceResult = runDocument(fixture.id, fixture.buildBytes(), profile, config)

  /** Runs a Tier 1 comparison on a [CuratedFixture]. */
  fun runCuratedFixture(
    fixture: CuratedFixture,
    profile: TerminalProfile = StandardTerminalProfile(),
    config: StateTraceConfig = StateTraceConfig(),
  ): StateTraceResult = runDocument(fixture.id, fixture.bytes(), profile, config)

  /** Runs Tier 1 comparisons across all curated (25) and synthetic (56) fixtures (81 total). */
  fun runFullCorpus(
    profile: TerminalProfile = StandardTerminalProfile(),
  ): StateTraceSuiteResult {
    val results = buildList {
      CuratedCorpusLoader.loadAll().forEach { add(runCuratedFixture(it, profile)) }
      SyntheticFixtureCatalog.all.forEach { add(runSyntheticFixture(it, profile)) }
    }
    return StateTraceSuiteResult(profile.id, Collections.unmodifiableList(results))
  }
}

private enum class ReferenceOverrideChannel {
  STRING,
  FLOAT,
  INT,
  BOOLEAN,
  LONG,
  COLOR,
}

private class ReferenceSession(bytes: ByteArray, private val config: StateTraceConfig) {
  private val clock = FakeRemoteClock(config.initialEpochMillis)
  private val document: CoreDocument =
    CoreDocument(clock).apply {
      initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes)))
    }
  private val chronologicalHostActions = ArrayList<HostActionEvent>()
  private val chronologicalHaptics = ArrayList<Int>()
  private val context =
    ReferenceHeadlessRemoteContext(
      clock = clock,
      onHostAction = { chronologicalHostActions.add(HostActionEvent.IdAction(it.id, it.metadata)) },
      onNamedAction = { action ->
        action.name?.let {
          chronologicalHostActions.add(HostActionEvent.NamedAction(it, action.value))
        }
      },
      onHaptic = chronologicalHaptics::add,
    )
  private val paintContext: PaintContext =
    when (config.referenceTextMetrics) {
      ReferenceTextMetrics.FIXED_CELL -> FixedCellReferencePaintContext(context, config.metrics)
      ReferenceTextMetrics.SKIKO -> SkikoReferencePaintContext(context)
    }
  private val activeOverrides = LinkedHashMap<String, ReferenceOverrideChannel>()
  private var mappedTheme: Int = mapTheme(config.theme)

  init {
    // Attach IdActionListener for ClickArea hits; do NOT attach addActionCallback because
    // ReferenceHeadlessRemoteContext.runNamedAction already notifies onNamedAction before
    // forwarding to document.runNamedAction (which would double-count named actions).
    document.addIdActionListener { id, metadata ->
      chronologicalHostActions.add(HostActionEvent.IdAction(id, metadata ?: ""))
    }
    document.setHapticEngine(chronologicalHaptics::add)
    context.setPaintContext(paintContext)
    applyViewportGeometry()
    context.setDocLoadTime()
    context.currentTime = clock.millis()
    context.animationTime = 0f
    context.theme = mappedTheme
    context.paintTheme = mappedTheme
    config.initialOverrides.forEach(::setOverride)
    document.initializeContext(context)
    // Header.apply resets window width/height to the header's nominal 0x0; re-apply viewport.
    applyViewportGeometry()
    applyThemeToDocument(mappedTheme)
  }

  fun setClockMillis(epochMillis: Long) = clock.setMillis(epochMillis)

  fun applyAction(action: TraceStepAction) {
    when (action) {
      is TraceStepAction.SetOverride -> setOverride(action.name, action.value)
      is TraceStepAction.ClearOverride -> clearOverride(action.name)
      is TraceStepAction.SetTheme -> {
        mappedTheme = mapTheme(action.theme)
        applyThemeToDocument(mappedTheme)
      }
      is TraceStepAction.Click -> {
        document.touchDown(context, action.pixelX, action.pixelY)
        document.touchUp(context, action.pixelX, action.pixelY, 0f, 0f)
        document.onClick(context, action.pixelX, action.pixelY)
      }
    }
  }

  fun renderFrame(frameIndex: Int) {
    applyViewportGeometry()
    syncClockTime()
    val root = document.rootLayoutComponent
    if (frameIndex == 0) {
      val prevAnimEnabled = context.isAnimationEnabled
      context.isAnimationEnabled = false
      try {
        root?.invalidateMeasure()
        paintContext.reset()
        document.paint(context, mappedTheme)
        val rootNeedsRepaint = root?.doesNeedsRepaint() == true
        if (root != null && root.needsMeasure()) {
          root.layout(context)
          root.mNeedsRepaint = rootNeedsRepaint
        }
      } finally {
        context.isAnimationEnabled = prevAnimEnabled
      }
    } else {
      paintContext.reset()
      document.paint(context, mappedTheme)
    }
    context.updateOps()
  }

  fun formatTrace(frameIndex: Int): String = context.formatStateTrace(frameIndex)

  fun hostActions(): List<HostActionEvent> = chronologicalHostActions.toList()

  fun haptics(): List<Int> = chronologicalHaptics.toList()

  private fun setOverride(name: String, value: Any) {
    val channel = overrideChannelFor(name, value)
    val previous = activeOverrides[name]
    if (previous != null && previous != channel) clearChannel(name, previous)
    activeOverrides[name] = channel
    when (value) {
      is String -> context.setNamedStringOverride(name, value)
      is Float -> context.setNamedFloatOverride(name, value)
      is Int -> context.setNamedIntegerOverride(name, value)
      is Boolean -> context.setNamedBooleanOverride(name, value)
      is Long -> context.setNamedLong(name, value)
      is TerminalColor.Rgb -> context.setNamedColorOverride(name, value.argb)
    }
  }

  private fun clearOverride(name: String) {
    val previous = activeOverrides.remove(name) ?: return
    clearChannel(name, previous)
  }

  private fun clearChannel(name: String, channel: ReferenceOverrideChannel) {
    when (channel) {
      ReferenceOverrideChannel.STRING -> context.clearNamedStringOverride(name)
      ReferenceOverrideChannel.FLOAT -> context.clearNamedFloatOverride(name)
      ReferenceOverrideChannel.INT -> context.clearNamedIntegerOverride(name)
      ReferenceOverrideChannel.BOOLEAN -> context.clearNamedBooleanOverride(name)
      ReferenceOverrideChannel.LONG,
      ReferenceOverrideChannel.COLOR ->
        throw IllegalArgumentException(
          "ReferenceHeadlessRemoteContext does not support clearing $channel override '$name'",
        )
    }
  }

  private fun applyViewportGeometry() {
    val w = config.metrics.viewportPixelWidth
    val h = config.metrics.viewportPixelHeight
    context.mWidth = w
    context.mHeight = h
    context.mViewportWidth = w
    context.mViewportHeight = h
    context.density = config.metrics.density
    context.loadFloat(RemoteContext.ID_DENSITY, config.metrics.density)
    context.loadFloat(RemoteContext.ID_FONT_SIZE, DEFAULT_FONT_SIZE_SP * config.metrics.density)
    context.mRemoteComposeState.setWindowWidth(w)
    context.mRemoteComposeState.setWindowHeight(h)
  }

  private fun applyThemeToDocument(theme: Int) {
    context.theme = theme
    context.paintTheme = theme
    document.themedColors?.forEach { it.setTheme(context, theme) }
  }

  private fun syncClockTime() {
    val nowMs = clock.millis()
    val elapsedSec = (nowMs - context.docLoadTime) / MILLIS_PER_SECOND
    val prevAnimationTime = context.animationTime
    context.currentTime = nowMs
    context.animationTime = elapsedSec
    context.loadFloat(RemoteContext.ID_ANIMATION_TIME, elapsedSec)
    context.loadFloat(RemoteContext.ID_ANIMATION_DELTA_TIME, elapsedSec - prevAnimationTime)
    document.updateTime(context)
  }

  private fun mapTheme(theme: TerminalTheme): Int =
    when (theme) {
      TerminalTheme.LIGHT -> Theme.LIGHT
      TerminalTheme.DARK -> Theme.DARK
      TerminalTheme.UNKNOWN -> Theme.UNSPECIFIED
    }
}

private const val MILLIS_PER_SECOND: Float = 1000f
private const val DEFAULT_FONT_SIZE_SP: Float = 14f

private fun validateOverrideEntry(name: String, value: Any) {
  require(name.isNotBlank()) { "Override variable name must not be blank" }
  overrideChannelFor(name, value)
}

private fun overrideChannelFor(name: String, value: Any): ReferenceOverrideChannel =
  when (value) {
    is String -> ReferenceOverrideChannel.STRING
    is Float -> ReferenceOverrideChannel.FLOAT
    is Int -> ReferenceOverrideChannel.INT
    is Boolean -> ReferenceOverrideChannel.BOOLEAN
    is Long -> ReferenceOverrideChannel.LONG
    is TerminalColor.Rgb -> ReferenceOverrideChannel.COLOR
    else ->
      throw IllegalArgumentException(
        "Unsupported override value for '$name': ${value::class.qualifiedName}",
      )
  }

private fun applyActionToCandidate(
  player: TerminalDocumentPlayer,
  metrics: TerminalMetrics,
  action: TraceStepAction,
) {
  when (action) {
    is TraceStepAction.SetOverride -> player.setVariableOverride(action.name, action.value)
    is TraceStepAction.ClearOverride -> player.clearVariableOverride(action.name)
    is TraceStepAction.SetTheme -> player.setTheme(action.theme)
    is TraceStepAction.Click -> {
      val col = metrics.pxToCol(action.pixelX)
      val row = metrics.pxToRow(action.pixelY)
      for (kind in listOf(PointerKind.DOWN, PointerKind.UP)) {
        player.dispatchPointer(
          TerminalInputEvent.Pointer(
            kind = kind,
            col = col,
            row = row,
            button = MouseButton.LEFT,
            pixelX = action.pixelX,
            pixelY = action.pixelY,
          ),
        )
      }
    }
  }
}

internal fun filterReferenceTrace(rawTrace: String): Pair<String, Set<Int>> {
  val tokens = tokenizeTrace(rawTrace)
  val kept = ArrayList<String>(tokens.size)
  val colorIds = LinkedHashSet<Int>()
  for (token in tokens) {
    if (token.startsWith("var:")) {
      val id = token.substringAfter("var:").substringBefore('=').toIntOrNull()
      if (id in StateTraceRunner.UNTRACKED_PLAYER_HEADER_SYSTEM_IDS) continue
    } else if (token.startsWith("color:")) {
      token.substringAfter("color:").substringBefore('=').toIntOrNull()?.let(colorIds::add)
    }
    kept.add(token)
  }
  return kept.joinToString(" ") to colorIds
}

private fun formatCandidateTrace(
  frameIndex: Int,
  snapshot: Map<Int, Any?>,
  referenceColorIds: Set<Int>,
): String {
  val variables = LinkedHashMap<Int, Number>()
  val texts = LinkedHashMap<Int, String>()
  val colors = LinkedHashMap<Int, Int>()
  for ((id, value) in snapshot) {
    when (value) {
      is String -> texts[id] = value
      is Float ->
        if (id !in StateTraceRunner.UNTRACKED_PLAYER_HEADER_SYSTEM_IDS) {
          variables[id] = StateTraceFormatter.canonicalFloat(value)
        }
      is Long -> variables[id] = value
      // TerminalRemoteContext.snapshotState(): Map<Int, Any?> (`:rcli-core` contract) boxes both
      // COLOR and INTEGER channels as Kotlin Int, so we disambiguate using referenceColorIds.
      is Int -> if (id in referenceColorIds) colors[id] = value else variables[id] = value
    }
  }
  return StateTraceFormatter.formatStateTrace(frameIndex, variables, texts, colors)
}

internal fun tokenizeTrace(trace: String): List<String> {
  val tokens = ArrayList<String>()
  val current = StringBuilder()
  var inQuotes = false
  var escaped = false
  for (ch in trace) {
    when {
      escaped -> {
        current.append(ch)
        escaped = false
      }
      inQuotes && ch == '\\' -> {
        current.append(ch)
        escaped = true
      }
      ch == '"' -> {
        inQuotes = !inQuotes
        current.append(ch)
      }
      ch == ' ' && !inQuotes -> {
        if (current.isNotEmpty()) {
          tokens.add(current.toString())
          current.setLength(0)
        }
      }
      else -> current.append(ch)
    }
  }
  if (current.isNotEmpty()) tokens.add(current.toString())
  return tokens
}

private fun describeTokenDiff(referenceTrace: String, candidateTrace: String): String {
  val refTokens = tokenizeTrace(referenceTrace)
  val candTokens = tokenizeTrace(candidateTrace)
  val refSet = refTokens.toSet()
  val candSet = candTokens.toSet()
  val missing = refTokens.filter { it !in candSet }
  val extra = candTokens.filter { it !in refSet }
  return "missing=$missing, extra=$extra"
}

private fun hostActionsEqual(a: List<HostActionEvent>, b: List<HostActionEvent>): Boolean {
  if (a.size != b.size) return false
  for (i in a.indices) {
    val left = a[i]
    val right = b[i]
    val matches =
      when {
        left is HostActionEvent.IdAction && right is HostActionEvent.IdAction ->
          left.id == right.id && left.metadata == right.metadata
        left is HostActionEvent.NamedAction && right is HostActionEvent.NamedAction ->
          left.name == right.name && Objects.deepEquals(left.value, right.value)
        else -> false
      }
    if (!matches) return false
  }
  return true
}

private fun formatHostActions(actions: List<HostActionEvent>): String =
  actions.joinToString(prefix = "[", postfix = "]") { action ->
    when (action) {
      is HostActionEvent.IdAction -> "IdAction(id=${action.id}, metadata=${action.metadata})"
      is HostActionEvent.NamedAction -> {
        val formattedValue = Arrays.deepToString(arrayOf(action.value)).removeSurrounding("[", "]")
        "NamedAction(name=${action.name}, value=$formattedValue)"
      }
    }
  }
