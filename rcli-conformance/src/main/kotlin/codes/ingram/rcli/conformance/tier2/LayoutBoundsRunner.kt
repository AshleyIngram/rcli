package codes.ingram.rcli.conformance.tier2

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.Theme
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.corpus.CuratedFixture
import codes.ingram.rcli.conformance.corpus.SyntheticFixture
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureCatalog
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.conformance.tier1.FixedCellReferencePaintContext
import codes.ingram.rcli.conformance.tier1.ReferenceHeadlessRemoteContext
import codes.ingram.rcli.conformance.tier1.StateTraceRunner
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import java.io.ByteArrayInputStream
import java.util.Collections

/** Verification outcome for a single Tier 2 layout-bounds comparison. */
enum class LayoutBoundsStatus {
  /** Candidate matches Skiko reference structurally and geometrically within `tolerancePx`. */
  EXACT_MATCH,
  /**
   * Profile approximates text, matches Skiko structurally (finite, non-zero), matches fixed-cell.
   */
  APPROXIMATED_TEXT_MATCH,
  /** Structural divergence, unexpected bounds divergence, `0x0` text collapse, or NaN/Inf. */
  FAILED,
}

/** Configuration driving a Tier 2 layout-bounds comparison. */
class LayoutBoundsConfig(
  val metrics: TerminalMetrics = StateTraceRunner.DEFAULT_METRICS,
  val theme: TerminalTheme = TerminalTheme.UNKNOWN,
  val initialEpochMillis: Long = FakeRemoteClock.DEFAULT_EPOCH_MILLIS,
  initialOverrides: Map<String, Any> = emptyMap(),
  val timeOffsetMs: Long = 0L,
  tolerancePx: Float = LayoutTreeDumper.DEFAULT_TOLERANCE_PX,
  val allowApproximatedTextMetrics: Boolean = true,
) {
  /** Immutable validated snapshot of named variable overrides. */
  val initialOverrides: Map<String, Any> =
    Collections.unmodifiableMap(LinkedHashMap(initialOverrides))

  /** Maximum allowed coordinate delta in pixels (`-0.0f` normalized to `0.0f`). */
  val tolerancePx: Float = if (tolerancePx == 0f) 0f else tolerancePx

  init {
    require(timeOffsetMs >= 0L) { "timeOffsetMs must be >= 0, was $timeOffsetMs" }
    require(this.tolerancePx.isFinite() && this.tolerancePx >= 0f) {
      "tolerancePx must be finite and >= 0, was $tolerancePx"
    }
    this.initialOverrides.forEach { (name, value) -> applyOrValidateOverride(null, name, value) }
  }

  /** Returns a copy with specified fields overridden, snapshotted, and validated. */
  fun copy(
    metrics: TerminalMetrics = this.metrics,
    theme: TerminalTheme = this.theme,
    initialEpochMillis: Long = this.initialEpochMillis,
    initialOverrides: Map<String, Any> = this.initialOverrides,
    timeOffsetMs: Long = this.timeOffsetMs,
    tolerancePx: Float = this.tolerancePx,
    allowApproximatedTextMetrics: Boolean = this.allowApproximatedTextMetrics,
  ): LayoutBoundsConfig =
    LayoutBoundsConfig(
      metrics,
      theme,
      initialEpochMillis,
      initialOverrides,
      timeOffsetMs,
      tolerancePx,
      allowApproximatedTextMetrics,
    )

  override fun equals(other: Any?): Boolean =
    this === other || (other is LayoutBoundsConfig && fields() == other.fields())

  override fun hashCode(): Int = fields().hashCode()

  override fun toString(): String =
    "LayoutBoundsConfig(metrics=$metrics, theme=$theme, " +
      "initialEpochMillis=$initialEpochMillis, initialOverrides=$initialOverrides, " +
      "timeOffsetMs=$timeOffsetMs, tolerancePx=$tolerancePx, " +
      "allowApproximatedTextMetrics=$allowApproximatedTextMetrics)"

  private fun fields(): List<Any> =
    listOf(
      metrics,
      theme,
      initialEpochMillis,
      initialOverrides,
      timeOffsetMs,
      tolerancePx,
      allowApproximatedTextMetrics,
    )
}

/** Tier 2 layout-bounds comparison result for a single RemoteCompose document. */
data class LayoutBoundsResult(
  val fixtureId: String,
  val profileId: String,
  val status: LayoutBoundsStatus,
  val hasLayoutTree: Boolean,
  val nodeCount: Int,
  val referenceDump: String,
  val candidateDump: String,
  val skikoDiffs: List<LayoutDiffEntry>,
  val fixedCellDiffs: List<LayoutDiffEntry>?,
  /** Paths of layout-occupying (`VISIBLE`/`INVISIBLE`) text nodes collapsed on a positive axis. */
  val zeroSizedVisibleTextPaths: List<String>,
) {
  /** `true` unless [status] is [LayoutBoundsStatus.FAILED]. */
  val passed: Boolean
    get() = status != LayoutBoundsStatus.FAILED

  /** Formats a concise diagnostic summary including status, node count, and any diffs. */
  fun formatSummary(): String = buildString {
    val tag = if (status == LayoutBoundsStatus.FAILED) "FAIL" else status.name
    append("Tier 2 Layout Bounds [$tag] fixture='$fixtureId' profile='$profileId' nodes=$nodeCount")
    if (zeroSizedVisibleTextPaths.isNotEmpty()) {
      append(" | zeroSizedVisibleText=$zeroSizedVisibleTextPaths")
    }
    if (skikoDiffs.isNotEmpty()) append(" | skikoDiffs=$skikoDiffs")
    if (!fixedCellDiffs.isNullOrEmpty()) append(" | fixedCellDiffs=$fixedCellDiffs")
  }
}

/** Aggregated Tier 2 layout-bounds conformance results across a corpus of fixtures. */
data class LayoutBoundsSuiteResult(
  /** Identifier of the [TerminalProfile] evaluated across this suite. */
  val profileId: String,
  /** Unmodifiable ordered list of per-fixture layout-bounds results. */
  val results: List<LayoutBoundsResult>,
) {
  /** Total number of fixtures evaluated. */
  val totalCount: Int = results.size
  /** Number of fixtures containing a non-empty RemoteCompose layout tree. */
  val layoutDocumentCount: Int = results.count { it.hasLayoutTree }
  /** Number of fixtures passing via exact match or approximated text match. */
  val passedCount: Int = results.count { it.passed }
  /** Number of fixtures matching Skiko exactly within `tolerancePx`. */
  val exactMatchCount: Int = results.count { it.status == LayoutBoundsStatus.EXACT_MATCH }
  /** Number of fixtures passing via capability-gated fixed-cell text approximation. */
  val approximatedTextMatchCount: Int = results.count {
    it.status == LayoutBoundsStatus.APPROXIMATED_TEXT_MATCH
  }
  /** Number of fixtures with status [LayoutBoundsStatus.FAILED]. */
  val failedCount: Int = results.count { it.status == LayoutBoundsStatus.FAILED }
  /** `true` when every evaluated fixture passed (`failedCount == 0`). */
  val passed: Boolean = failedCount == 0
  /** Unmodifiable list of fixtures whose status is [LayoutBoundsStatus.FAILED]. */
  val failures: List<LayoutBoundsResult> =
    Collections.unmodifiableList(results.filter { it.status == LayoutBoundsStatus.FAILED })
}

/**
 * Tier 2 layout-bounds conformance harness comparing [TerminalDocumentPlayer.dumpLayoutTree]
 * against [SkikoReferencePaintContext] (`DejaVuSansMono.ttf`), with capability-gated fallback
 * verification against [FixedCellReferencePaintContext] for approximated-text profiles.
 */
object LayoutBoundsRunner {
  /** Builds a default [LayoutBoundsConfig] sized to [fixture]'s nominal viewport. */
  fun defaultConfigFor(
    fixture: SyntheticFixture,
    tolerancePx: Float = LayoutTreeDumper.DEFAULT_TOLERANCE_PX,
    allowApproximatedTextMetrics: Boolean = true,
  ): LayoutBoundsConfig =
    LayoutBoundsConfig(
      metrics = StateTraceRunner.metricsForViewport(fixture.width, fixture.height),
      tolerancePx = tolerancePx,
      allowApproximatedTextMetrics = allowApproximatedTextMetrics,
    )

  /** Runs a Tier 2 layout-bounds comparison on raw `.rc` [bytes]. */
  fun runDocument(
    fixtureId: String,
    bytes: ByteArray,
    profile: TerminalProfile = StandardTerminalProfile(),
    config: LayoutBoundsConfig = LayoutBoundsConfig(),
  ): LayoutBoundsResult {
    require(fixtureId.isNotBlank()) { "fixtureId must not be blank" }
    require(bytes.isNotEmpty()) { "Document bytes must not be empty" }
    val targetMs = Math.addExact(config.initialEpochMillis, config.timeOffsetMs)
    val run = RunSpec(bytes, config, targetMs)

    val candDump = measureCandidateDocument(run, profile)
    val skikoDump = measureReferenceDocument(run, ::SkikoReferencePaintContext)
    val skikoTree = LayoutTreeDumper.parse(skikoDump)
    val candTree = LayoutTreeDumper.parse(candDump)
    val skikoNodes = flattenNodes(skikoTree)
    val candNodes = flattenNodes(candTree)
    val skikoDiffs = LayoutTreeDumper.diff(skikoTree, candTree, config.tolerancePx)
    val zeroPaths = collectZeroSizedVisibleTextPaths(skikoTree, candTree)
    val canApprox = canUseApproxText(config, profile, skikoNodes, candNodes, skikoDiffs, zeroPaths)
    val fixedDiffs =
      if (canApprox) {
        val fixedDump =
          measureReferenceDocument(run) { FixedCellReferencePaintContext(it, config.metrics) }
        LayoutTreeDumper.diff(LayoutTreeDumper.parse(fixedDump), candTree, config.tolerancePx)
      } else {
        null
      }
    val status =
      when {
        skikoDiffs.isEmpty() && zeroPaths.isEmpty() -> LayoutBoundsStatus.EXACT_MATCH
        canApprox && fixedDiffs != null && fixedDiffs.isEmpty() ->
          LayoutBoundsStatus.APPROXIMATED_TEXT_MATCH
        else -> LayoutBoundsStatus.FAILED
      }
    return LayoutBoundsResult(
      fixtureId = fixtureId,
      profileId = profile.id,
      status = status,
      hasLayoutTree = skikoTree != null,
      nodeCount = skikoNodes.size,
      referenceDump = skikoDump,
      candidateDump = candDump,
      skikoDiffs = Collections.unmodifiableList(skikoDiffs.toList()),
      fixedCellDiffs = fixedDiffs?.let { Collections.unmodifiableList(it.toList()) },
      zeroSizedVisibleTextPaths = Collections.unmodifiableList(zeroPaths),
    )
  }

  /** Runs a Tier 2 layout-bounds comparison on a [SyntheticFixture]. */
  fun runSyntheticFixture(
    fixture: SyntheticFixture,
    profile: TerminalProfile = StandardTerminalProfile(),
    config: LayoutBoundsConfig = defaultConfigFor(fixture),
  ): LayoutBoundsResult = runDocument(fixture.id, fixture.buildBytes(), profile, config)

  /** Runs a Tier 2 layout-bounds comparison on a [CuratedFixture]. */
  fun runCuratedFixture(
    fixture: CuratedFixture,
    profile: TerminalProfile = StandardTerminalProfile(),
    config: LayoutBoundsConfig = LayoutBoundsConfig(),
  ): LayoutBoundsResult = runDocument(fixture.id, fixture.bytes(), profile, config)

  /** Runs Tier 2 layout-bounds comparisons across all curated (25) and synthetic (56) fixtures. */
  fun runFullCorpus(
    profile: TerminalProfile = StandardTerminalProfile(),
    tolerancePx: Float = LayoutTreeDumper.DEFAULT_TOLERANCE_PX,
    allowApproximatedTextMetrics: Boolean = true,
  ): LayoutBoundsSuiteResult {
    val allow = allowApproximatedTextMetrics
    val curatedCfg =
      LayoutBoundsConfig(tolerancePx = tolerancePx, allowApproximatedTextMetrics = allow)
    val results = buildList {
      CuratedCorpusLoader.loadAll().forEach { add(runCuratedFixture(it, profile, curatedCfg)) }
      SyntheticFixtureCatalog.all.forEach { fixture ->
        add(runSyntheticFixture(fixture, profile, defaultConfigFor(fixture, tolerancePx, allow)))
      }
    }
    return LayoutBoundsSuiteResult(profile.id, Collections.unmodifiableList(results))
  }
}

private const val MILLIS_PER_SECOND: Float = 1000f

private class RunSpec(val bytes: ByteArray, val config: LayoutBoundsConfig, val targetMs: Long)

private fun canUseApproxText(
  config: LayoutBoundsConfig,
  profile: TerminalProfile,
  skikoNodes: List<LayoutNode>,
  candNodes: List<LayoutNode>,
  skikoDiffs: List<LayoutDiffEntry>,
  zeroPaths: List<String>,
): Boolean {
  val measuredTextNodes = skikoNodes.filter(::isMeasuredTextNode)
  val approxProfile =
    measuredTextNodes.isNotEmpty() &&
      measuredTextNodes.all { node ->
        textComponentOpcode(node.type)?.let(profile::opcodeSupport) == SupportLevel.APPROXIMATED
      }
  val boundsOnly =
    skikoDiffs.isNotEmpty() &&
      skikoDiffs.all { it.kind == LayoutDiffKind.BOUNDS_EXCEEDED_TOLERANCE }
  val finite =
    skikoNodes.all(LayoutNode::hasFiniteBounds) && candNodes.all(LayoutNode::hasFiniteBounds)
  return config.allowApproximatedTextMetrics &&
    approxProfile &&
    boundsOnly &&
    finite &&
    zeroPaths.isEmpty()
}

private fun measureCandidateDocument(run: RunSpec, profile: TerminalProfile): String {
  val clock = FakeRemoteClock(run.config.initialEpochMillis)
  val player =
    TerminalDocumentPlayer(profile = profile, clock = clock).apply {
      setViewport(run.config.metrics)
      setTheme(run.config.theme)
      run.config.initialOverrides.forEach(::setVariableOverride)
      load(run.bytes)
    }
  clock.setMillis(run.targetMs)
  player.renderFrame()
  return player.dumpLayoutTree()
}

private fun measureReferenceDocument(
  run: RunSpec,
  paintContextFactory: (RemoteContext) -> PaintContext,
): String {
  val clock = FakeRemoteClock(run.config.initialEpochMillis)
  val doc =
    CoreDocument(clock).apply {
      initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(run.bytes)))
    }
  val ctx = ReferenceHeadlessRemoteContext(clock = clock)
  val paintCtx = paintContextFactory(ctx)
  val theme =
    when (run.config.theme) {
      TerminalTheme.LIGHT -> Theme.LIGHT
      TerminalTheme.DARK -> Theme.DARK
      TerminalTheme.UNKNOWN -> Theme.UNSPECIFIED
    }
  ctx.setPaintContext(paintCtx)
  ctx.applyViewport(run.config.metrics)
  ctx.setDocLoadTime()
  ctx.currentTime = clock.millis()
  ctx.animationTime = 0f
  ctx.theme = theme
  ctx.paintTheme = theme
  run.config.initialOverrides.forEach { (name, value) -> applyOrValidateOverride(ctx, name, value) }
  doc.initializeContext(ctx)
  ctx.applyViewport(run.config.metrics)
  ctx.theme = theme
  ctx.paintTheme = theme
  doc.themedColors?.forEach { it.setTheme(ctx, theme) }

  clock.setMillis(run.targetMs)
  ctx.applyViewport(run.config.metrics)
  val nowMs = clock.millis()
  val elapsedSec = (nowMs - ctx.docLoadTime) / MILLIS_PER_SECOND
  val prevAnim = ctx.animationTime
  ctx.currentTime = nowMs
  ctx.animationTime = elapsedSec
  ctx.loadFloat(RemoteContext.ID_ANIMATION_TIME, elapsedSec)
  ctx.loadFloat(RemoteContext.ID_ANIMATION_DELTA_TIME, elapsedSec - prevAnim)
  doc.updateTime(ctx)

  val root = doc.rootLayoutComponent
  val prevAnimEnabled = ctx.isAnimationEnabled
  ctx.isAnimationEnabled = false
  try {
    root?.invalidateMeasure()
    paintCtx.reset()
    doc.paint(ctx, theme)
    val rootNeedsRepaint = root?.doesNeedsRepaint() == true
    if (root != null && root.needsMeasure()) {
      root.layout(ctx)
      root.mNeedsRepaint = rootNeedsRepaint
    }
  } finally {
    ctx.isAnimationEnabled = prevAnimEnabled
  }
  ctx.updateOps()
  return LayoutTreeDumper.dump(doc)
}

private fun RemoteContext.applyViewport(metrics: TerminalMetrics) {
  val w = metrics.viewportPixelWidth
  val h = metrics.viewportPixelHeight
  mWidth = w
  mHeight = h
  mViewportWidth = w
  mViewportHeight = h
  density = metrics.density
  loadFloat(RemoteContext.ID_DENSITY, metrics.density)
  loadFloat(RemoteContext.ID_FONT_SIZE, DEFAULT_FONT_SIZE_SP * metrics.density)
  mRemoteComposeState.setWindowWidth(w)
  mRemoteComposeState.setWindowHeight(h)
}

private const val DEFAULT_FONT_SIZE_SP: Float = 14f

private fun applyOrValidateOverride(
  ctx: ReferenceHeadlessRemoteContext?,
  name: String,
  value: Any,
) {
  require(name.isNotBlank()) { "Override variable name must not be blank" }
  when (value) {
    is String -> ctx?.setNamedStringOverride(name, value)
    is Float -> ctx?.setNamedFloatOverride(name, value)
    is Int -> ctx?.setNamedIntegerOverride(name, value)
    is Boolean -> ctx?.setNamedBooleanOverride(name, value)
    is Long -> ctx?.setNamedLong(name, value)
    is TerminalColor.Rgb -> ctx?.setNamedColorOverride(name, value.argb)
    else ->
      throw IllegalArgumentException("Unsupported override '$name': ${value::class.qualifiedName}")
  }
}

private fun collectZeroSizedVisibleTextPaths(ref: LayoutNode?, cand: LayoutNode?): List<String> {
  if (ref == null || cand == null) return emptyList()
  val paths = ArrayList<String>()
  val stack =
    ArrayDeque<Triple<LayoutNode, LayoutNode, String>>().apply { addLast(Triple(ref, cand, "/")) }
  while (stack.isNotEmpty()) {
    val (r, c, path) = stack.removeLast()
    if (isCollapsedMeasuredText(r, c)) paths.add(path)
    for (i in minOf(r.children.size, c.children.size) - 1 downTo 0) {
      stack.addLast(Triple(r.children[i], c.children[i], if (path == "/") "/$i" else "$path/$i"))
    }
  }
  return paths
}

private fun isCollapsedMeasuredText(ref: LayoutNode, cand: LayoutNode): Boolean {
  val sameText =
    ref.visibility != LayoutVisibility.GONE &&
      isMeasuredTextNode(ref) &&
      cand.visibility == ref.visibility &&
      cand.type == ref.type
  val collapsed =
    (ref.width > 0f && isNonPositiveFinite(cand.width)) ||
      (ref.height > 0f && isNonPositiveFinite(cand.height))
  return sameText && collapsed
}

private fun isNonPositiveFinite(value: Float): Boolean = value.isFinite() && value <= 0f

private fun LayoutNode.hasFiniteBounds(): Boolean =
  x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite()

private fun textComponentOpcode(type: String): Int? =
  when (type) {
    "CoreText" -> Operations.CORE_TEXT
    "TextLayout" -> Operations.LAYOUT_TEXT
    else -> null
  }

private fun isMeasuredTextNode(node: LayoutNode): Boolean =
  textComponentOpcode(node.type) != null &&
    node.hasFiniteBounds() &&
    (node.width > 0f || node.height > 0f)

private fun flattenNodes(root: LayoutNode?): List<LayoutNode> {
  if (root == null) return emptyList()
  val nodes = ArrayList<LayoutNode>()
  val stack = ArrayDeque<LayoutNode>().apply { addLast(root) }
  while (stack.isNotEmpty()) {
    val node = stack.removeLast()
    nodes.add(node)
    node.children.forEach(stack::addLast)
  }
  return nodes
}
