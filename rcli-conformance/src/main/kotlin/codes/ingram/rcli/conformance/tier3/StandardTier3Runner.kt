package codes.ingram.rcli.conformance.tier3

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.LayoutComponent
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.layout.managers.TextLayout
import androidx.compose.remote.core.operations.layout.modifiers.BackgroundModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.BorderModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.ClipRectModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.PaddingModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.RoundedClipRectModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.ScrollModifierOperation
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.AnsiColorQuantizer
import codes.ingram.rcli.ansi.emit.QuantizedColor
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.corpus.CuratedFixture
import codes.ingram.rcli.conformance.corpus.SyntheticFixture
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureCatalog
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.conformance.tier1.FixedCellReferencePaintContext
import codes.ingram.rcli.conformance.tier1.ReferenceHeadlessRemoteContext
import codes.ingram.rcli.conformance.tier1.StateTraceRunner
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import java.io.ByteArrayInputStream
import java.util.Collections

/** Configuration driving a Tier 3 Standard ANSI virtual-terminal conformance check. */
data class StandardTier3Config(
  val metrics: TerminalMetrics = StateTraceRunner.DEFAULT_METRICS,
  val theme: TerminalTheme = TerminalTheme.DARK,
  val initialEpochMillis: Long = FakeRemoteClock.DEFAULT_EPOCH_MILLIS,
  val timeOffsetMs: Long = 0L,
  val regionToleranceCells: Int = 1,
  val expectedVisibleTexts: List<String> = emptyList(),
  val expectedAbsentTexts: List<String> = emptyList(),
) {
  init {
    require(timeOffsetMs >= 0L) { "timeOffsetMs must be >= 0, was $timeOffsetMs" }
    require(regionToleranceCells >= 0) {
      "regionToleranceCells must be >= 0, was $regionToleranceCells"
    }
  }
}

/** Tier 3 Standard ANSI conformance result for a single RemoteCompose document. */
data class StandardTier3Result(
  val fixtureId: String,
  val profileId: String,
  val ansiByteCount: Int,
  val malformedSequences: List<String>,
  val outOfBoundsCursorMoves: List<String>,
  val gridMatchesSource: Boolean,
  val missingVisibleTexts: List<String>,
  val unexpectedHiddenTexts: List<String>,
  val regionMismatches: List<String>,
  val plainText: String,
) {
  /** `true` when framing, cursor bounds, round-trip grid, text, and region checks all pass. */
  val passed: Boolean
    get() =
      malformedSequences.isEmpty() &&
        outOfBoundsCursorMoves.isEmpty() &&
        gridMatchesSource &&
        missingVisibleTexts.isEmpty() &&
        unexpectedHiddenTexts.isEmpty() &&
        regionMismatches.isEmpty()

  /** Formats a concise diagnostic summary for assertion failure messages. */
  fun formatSummary(): String = buildString {
    append("Tier 3 Standard [${if (passed) "PASS" else "FAIL"}] fixture='$fixtureId'")
    append(" profile='$profileId' bytes=$ansiByteCount")
    if (malformedSequences.isNotEmpty()) append(" | malformed=$malformedSequences")
    if (outOfBoundsCursorMoves.isNotEmpty()) append(" | oobCursor=$outOfBoundsCursorMoves")
    if (!gridMatchesSource) append(" | gridMismatch=true")
    if (missingVisibleTexts.isNotEmpty()) append(" | missingText=$missingVisibleTexts")
    if (unexpectedHiddenTexts.isNotEmpty()) append(" | hiddenTextLeaked=$unexpectedHiddenTexts")
    if (regionMismatches.isNotEmpty()) append(" | regionMismatches=$regionMismatches")
  }
}

/** Aggregated Tier 3 Standard ANSI conformance results across a corpus of fixtures. */
data class StandardTier3SuiteResult(
  val profileId: String,
  val results: List<StandardTier3Result>,
) {
  val totalCount: Int = results.size
  val passedCount: Int = results.count { it.passed }
  val failedCount: Int = results.count { !it.passed }
  val passed: Boolean = failedCount == 0
  val failures: List<StandardTier3Result> =
    Collections.unmodifiableList(results.filter { !it.passed })
}

/**
 * Tier 3 Standard VT100/ANSI conformance harness rendering `.rc` fixtures through
 * [StandardTerminalProfile] + [StandardFrameEmitter], feeding emitted ANSI bytes into
 * [AnsiVirtualTerminal], and verifying escape-sequence framing, cursor bounds, grid round-trip
 * fidelity, semantic text visibility/order, and background/border region geometry.
 */
object StandardTier3Runner {
  /** Builds a default [StandardTier3Config] sized to [fixture]'s nominal viewport. */
  fun defaultConfigFor(
    fixture: SyntheticFixture,
    regionToleranceCells: Int = 1,
  ): StandardTier3Config =
    StandardTier3Config(
      metrics = StateTraceRunner.metricsForViewport(fixture.width, fixture.height),
      regionToleranceCells = regionToleranceCells,
    )

  /** Runs a Tier 3 Standard ANSI verification on raw `.rc` [bytes]. */
  fun runDocument(
    fixtureId: String,
    bytes: ByteArray,
    profile: TerminalProfile = StandardTerminalProfile(),
    config: StandardTier3Config = StandardTier3Config(),
  ): StandardTier3Result {
    require(fixtureId.isNotBlank()) { "fixtureId must not be blank" }
    require(bytes.isNotEmpty()) { "Document bytes must not be empty" }
    val targetMs = Math.addExact(config.initialEpochMillis, config.timeOffsetMs)
    val clock = FakeRemoteClock(config.initialEpochMillis)
    val player =
      TerminalDocumentPlayer(profile = profile, clock = clock).apply {
        setViewport(config.metrics)
        setTheme(config.theme)
        load(bytes)
      }
    clock.setMillis(targetMs)
    val frame = player.renderFrame().frame
    val ansiLevel = (profile as? StandardTerminalProfile)?.ansiLevel ?: AnsiLevel.TRUECOLOR
    val ansiBytes =
      StandardFrameEmitter(ansiLevel = ansiLevel).emitFull(frame).toByteArray(Charsets.UTF_8)

    val terminal = AnsiVirtualTerminal(config.metrics.columns, config.metrics.rows)
    terminal.feed(ansiBytes)
    val plain = terminal.plainText()
    val expectations = extractExpectations(bytes, config, targetMs)
    val visibleTargets = config.expectedVisibleTexts.ifEmpty { expectations.visibleTexts }
    val absentTargets =
      if (config.expectedAbsentTexts.isNotEmpty()) config.expectedAbsentTexts
      else expectations.hiddenTexts

    return StandardTier3Result(
      fixtureId = fixtureId,
      profileId = profile.id,
      ansiByteCount = ansiBytes.size,
      malformedSequences = terminal.malformedSequences,
      outOfBoundsCursorMoves = terminal.outOfBoundsCursorMoves,
      gridMatchesSource = gridsMatchWire(frame.grid, terminal.snapshot(), ansiLevel),
      missingVisibleTexts = Collections.unmodifiableList(findMissingInOrder(plain, visibleTargets)),
      unexpectedHiddenTexts =
        Collections.unmodifiableList(findLeakedTexts(plain, absentTargets, visibleTargets)),
      regionMismatches =
        Collections.unmodifiableList(
          checkRegionFidelity(terminal, expectations.paintedRegions, config.regionToleranceCells),
        ),
      plainText = plain,
    )
  }

  /** Runs a Tier 3 verification on a [SyntheticFixture]. */
  fun runSyntheticFixture(
    fixture: SyntheticFixture,
    profile: TerminalProfile = StandardTerminalProfile(),
    config: StandardTier3Config = defaultConfigFor(fixture),
  ): StandardTier3Result = runDocument(fixture.id, fixture.buildBytes(), profile, config)

  /** Runs a Tier 3 verification on a [CuratedFixture]. */
  fun runCuratedFixture(
    fixture: CuratedFixture,
    profile: TerminalProfile = StandardTerminalProfile(),
    config: StandardTier3Config = StandardTier3Config(),
  ): StandardTier3Result = runDocument(fixture.id, fixture.bytes(), profile, config)

  /** Runs Tier 3 verification across all curated (25) and synthetic (56) fixtures. */
  fun runFullCorpus(
    profile: TerminalProfile = StandardTerminalProfile(),
    regionToleranceCells: Int = 1,
  ): StandardTier3SuiteResult {
    val curatedCfg = StandardTier3Config(regionToleranceCells = regionToleranceCells)
    val results = buildList {
      CuratedCorpusLoader.loadAll().forEach { add(runCuratedFixture(it, profile, curatedCfg)) }
      SyntheticFixtureCatalog.all.forEach { fixture ->
        add(runSyntheticFixture(fixture, profile, defaultConfigFor(fixture, regionToleranceCells)))
      }
    }
    return StandardTier3SuiteResult(profile.id, Collections.unmodifiableList(results))
  }
}

private data class PaintedRegion(val componentId: Int, val kind: String, val rect: CellRect)

private data class LayoutExpectations(
  val visibleTexts: List<String>,
  val hiddenTexts: List<String>,
  val paintedRegions: List<PaintedRegion>,
)

private data class ModifierState(
  val modRect: PixelRect,
  val clip: PixelRect,
  val scrollX: Float,
  val scrollY: Float,
)

private class ExpectationCollector(
  val ctx: ReferenceHeadlessRemoteContext,
  val metrics: TerminalMetrics,
  val visibleTexts: MutableList<String> = ArrayList(),
  val hiddenTexts: MutableList<String> = ArrayList(),
  val regions: MutableList<PaintedRegion> = ArrayList(),
)

private data class PixelRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
  fun intersect(other: PixelRect): PixelRect =
    PixelRect(
      left = maxOf(left, other.left),
      top = maxOf(top, other.top),
      right = minOf(right, other.right),
      bottom = minOf(bottom, other.bottom),
    )

  fun inset(l: Float, t: Float, r: Float, b: Float): PixelRect =
    PixelRect(left + l, top + t, right - r, bottom - b)

  val isEmpty: Boolean
    get() =
      !left.isFinite() ||
        !top.isFinite() ||
        !right.isFinite() ||
        !bottom.isFinite() ||
        left >= right ||
        top >= bottom
}

private fun extractExpectations(
  bytes: ByteArray,
  config: StandardTier3Config,
  targetMs: Long,
): LayoutExpectations {
  val clock = FakeRemoteClock(config.initialEpochMillis)
  val doc =
    CoreDocument(clock).apply {
      initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes)))
    }
  val ctx = ReferenceHeadlessRemoteContext(clock = clock)
  val paintCtx = FixedCellReferencePaintContext(ctx, config.metrics)
  val theme =
    when (config.theme) {
      TerminalTheme.LIGHT -> Theme.LIGHT
      TerminalTheme.DARK -> Theme.DARK
      TerminalTheme.UNKNOWN -> Theme.UNSPECIFIED
    }
  ctx.setPaintContext(paintCtx)
  applyViewport(ctx, config.metrics)
  ctx.setDocLoadTime()
  ctx.currentTime = clock.millis()
  ctx.animationTime = 0f
  ctx.theme = theme
  ctx.paintTheme = theme
  doc.initializeContext(ctx)
  applyViewport(ctx, config.metrics)
  doc.themedColors?.forEach { it.setTheme(ctx, theme) }
  clock.setMillis(targetMs)
  ctx.currentTime = targetMs
  ctx.animationTime = (targetMs - ctx.docLoadTime) / 1000f
  doc.updateTime(ctx)
  ctx.isAnimationEnabled = false
  doc.rootLayoutComponent?.invalidateMeasure()
  paintCtx.reset()
  doc.paint(ctx, theme)
  doc.rootLayoutComponent?.let { root -> if (root.needsMeasure()) root.layout(ctx) }
  ctx.updateOps()

  val root = doc.rootLayoutComponent
  if (root == null) return LayoutExpectations(emptyList(), emptyList(), emptyList())
  val collector = ExpectationCollector(ctx, config.metrics)
  val viewport =
    PixelRect(0f, 0f, config.metrics.viewportPixelWidth, config.metrics.viewportPixelHeight)
  collectFromComponent(root, 0f, 0f, viewport, ancestorHidden = false, collector = collector)
  return LayoutExpectations(collector.visibleTexts, collector.hiddenTexts, collector.regions)
}

private fun collectFromComponent(
  component: Component,
  parentX: Float,
  parentY: Float,
  clip: PixelRect,
  ancestorHidden: Boolean,
  collector: ExpectationCollector,
) {
  val hidden = ancestorHidden || component.isGone || component.isInvisible
  val absX = parentX + component.x
  val absY = parentY + component.y
  val selfRect = PixelRect(absX, absY, absX + component.width, absY + component.height)
  val modState =
    if (component is LayoutComponent) {
      applyComponentModifiers(component, selfRect, clip, hidden, collector)
    } else {
      ModifierState(selfRect, clip, 0f, 0f)
    }

  collectTextExpectation(component, hidden, modState.modRect.intersect(modState.clip), collector)
  val children = ArrayList<Component>()
  component.getComponents(children)
  for (child in children) {
    collectFromComponent(
      child,
      modState.modRect.left + modState.scrollX,
      modState.modRect.top + modState.scrollY,
      modState.clip,
      hidden,
      collector,
    )
  }
}

private fun applyComponentModifiers(
  component: LayoutComponent,
  initialRect: PixelRect,
  initialClip: PixelRect,
  hidden: Boolean,
  collector: ExpectationCollector,
): ModifierState {
  var modRect = initialRect
  var activeClip = initialClip
  var scrollX = 0f
  var scrollY = 0f
  for (mod in component.componentModifiers.modifiersList) {
    when (mod) {
      is PaddingModifierOperation ->
        modRect = modRect.inset(mod.left, mod.top, mod.right, mod.bottom)
      is ClipRectModifierOperation,
      is RoundedClipRectModifierOperation -> activeClip = activeClip.intersect(modRect)
      is ScrollModifierOperation -> {
        activeClip = activeClip.intersect(modRect)
        scrollX += mod.scrollX
        scrollY += mod.scrollY
      }
      is BackgroundModifierOperation ->
        recordModifierRegion(
          component.componentId,
          "background",
          modRect,
          activeClip,
          hidden,
          collector,
        ) {
          isBackgroundVisible(mod, collector.ctx)
        }
      is BorderModifierOperation ->
        recordModifierRegion(
          component.componentId,
          "border",
          modRect,
          activeClip,
          hidden,
          collector,
        ) {
          isBorderVisible(mod, collector.ctx)
        }
    }
  }
  return ModifierState(modRect, activeClip, scrollX, scrollY)
}

private inline fun recordModifierRegion(
  componentId: Int,
  kind: String,
  modRect: PixelRect,
  activeClip: PixelRect,
  hidden: Boolean,
  collector: ExpectationCollector,
  isVisible: () -> Boolean,
) {
  if (hidden || !isVisible()) return
  val clipped = modRect.intersect(activeClip)
  if (clipped.isEmpty) return
  val cellRect =
    collector.metrics.pxRectToCellRect(clipped.left, clipped.top, clipped.right, clipped.bottom)
  if (!cellRect.isEmpty) collector.regions.add(PaintedRegion(componentId, kind, cellRect))
}

private fun isBackgroundVisible(mod: BackgroundModifierOperation, ctx: RemoteContext): Boolean =
  if (mod.useColorId) ((ctx.getColor(mod.colorId) ushr 24) and 0xFF) > 0 else mod.aId > 0f

private fun isBorderVisible(mod: BorderModifierOperation, ctx: RemoteContext): Boolean {
  val opaque =
    if (mod.useColorId) ((ctx.getColor(mod.colorId) ushr 24) and 0xFF) > 0 else mod.a > 0f
  return opaque && mod.borderWidth > 0f
}

private fun collectTextExpectation(
  component: Component,
  hidden: Boolean,
  clipped: PixelRect,
  collector: ExpectationCollector,
) {
  val textId =
    when (component) {
      is CoreText -> {
        val alpha = (component.colorValue ushr 24) and 0xFF
        if (alpha == 0 && !component.isDynamicColorEnabled) return
        component.textId
      }
      is TextLayout -> component.textId
      else -> null
    } ?: return
  val raw = collector.ctx.getText(textId)?.trim().orEmpty()
  if (raw.isEmpty()) return
  val cellRect =
    if (clipped.isEmpty) {
      CellRect.EMPTY
    } else {
      collector.metrics.pxRectToCellRect(clipped.left, clipped.top, clipped.right, clipped.bottom)
    }
  if (hidden || cellRect.isEmpty) {
    collector.hiddenTexts.add(raw)
    return
  }
  val firstWord = raw.split(Regex("\\s+")).firstOrNull { it.isNotEmpty() }.orEmpty()
  if (firstWord.isNotEmpty() && firstWord.length <= cellRect.width) {
    collector.visibleTexts.add(firstWord)
  }
}

private fun findMissingInOrder(plainText: String, expected: List<String>): List<String> {
  if (expected.isEmpty()) return emptyList()
  val normalized = plainText.replace(Regex("\\s+"), " ")
  val missing = ArrayList<String>()
  var cursor = 0
  for (needle in expected) {
    val target = needle.replace(Regex("\\s+"), " ").trim()
    if (target.isEmpty()) continue
    val idx = normalized.indexOf(target, startIndex = cursor)
    if (idx < 0) missing.add(needle) else cursor = idx + target.length
  }
  return missing
}

private fun findLeakedTexts(
  plainText: String,
  hidden: List<String>,
  visible: List<String>,
): List<String> {
  if (hidden.isEmpty()) return emptyList()
  val normalized = plainText.replace(Regex("\\s+"), " ")
  val visibleNorm = visible.map { it.replace(Regex("\\s+"), " ").trim() }.toSet()
  return hidden.filter { text ->
    val target = text.replace(Regex("\\s+"), " ").trim()
    target.isNotEmpty() && target !in visibleNorm && normalized.contains(target)
  }
}

private fun checkRegionFidelity(
  terminal: AnsiVirtualTerminal,
  regions: List<PaintedRegion>,
  tol: Int,
): List<String> =
  regions
    .filterNot { regionCovered(terminal, it.rect, tol) }
    .map { "${it.kind}(id=${it.componentId}) expected=${it.rect} within ±$tol" }

private fun regionCovered(terminal: AnsiVirtualTerminal, rect: CellRect, tol: Int): Boolean {
  val minC = (rect.left - tol).coerceAtLeast(0)
  val maxC = (rect.right - 1 + tol).coerceAtMost(terminal.columns - 1)
  val minR = (rect.top - tol).coerceAtLeast(0)
  val maxR = (rect.bottom - 1 + tol).coerceAtMost(terminal.rows - 1)
  var foundMinC = Int.MAX_VALUE
  var foundMaxC = Int.MIN_VALUE
  var foundMinR = Int.MAX_VALUE
  var foundMaxR = Int.MIN_VALUE
  for (row in minR..maxR) {
    for (col in minC..maxC) {
      if (isPaintedCell(terminal.cellAt(col, row))) {
        foundMinC = minOf(foundMinC, col)
        foundMaxC = maxOf(foundMaxC, col)
        foundMinR = minOf(foundMinR, row)
        foundMaxR = maxOf(foundMaxR, row)
      }
    }
  }
  return foundMinC <= foundMaxC &&
    foundMinC <= rect.left + tol &&
    foundMaxC >= rect.right - 1 - tol &&
    foundMinR <= rect.top + tol &&
    foundMaxR >= rect.bottom - 1 - tol
}

private fun isPaintedCell(cell: Cell): Boolean =
  cell.bg != TerminalColor.Default || (!cell.isContinuation && cell.grapheme != " ")

private fun gridsMatchWire(
  source: CellGridSnapshot,
  emulated: CellGridSnapshot,
  ansiLevel: AnsiLevel,
): Boolean {
  if (source.columns != emulated.columns || source.rows != emulated.rows) return false
  for (row in 0 until source.rows) {
    for (col in 0 until source.columns) {
      if (!cellsMatchWire(source[col, row], emulated[col, row], ansiLevel)) return false
    }
  }
  return true
}

private fun cellsMatchWire(source: Cell, emulated: Cell, ansiLevel: AnsiLevel): Boolean {
  if (source.isContinuation != emulated.isContinuation) return false
  if (source.isContinuation) return true
  val sa = source.attrs
  val ea = emulated.attrs
  val attrsMatch =
    sa.bold == ea.bold &&
      sa.dim == ea.dim &&
      sa.italic == ea.italic &&
      sa.strikethrough == ea.strikethrough &&
      sa.reverse == ea.reverse &&
      sa.underlineStyle == ea.underlineStyle
  return source.grapheme == emulated.grapheme &&
    quantizeToTerminalColor(source.fg, ansiLevel) == emulated.fg &&
    quantizeToTerminalColor(source.bg, ansiLevel) == emulated.bg &&
    attrsMatch
}

private fun quantizeToTerminalColor(color: TerminalColor, level: AnsiLevel): TerminalColor =
  when (val q = AnsiColorQuantizer.quantize(color, level)) {
    QuantizedColor.Default -> TerminalColor.Default
    is QuantizedColor.TrueColor -> TerminalColor.Rgb.of(q.r, q.g, q.b)
    is QuantizedColor.Ansi16 -> ansi16Color(q.index)
    is QuantizedColor.Ansi256 -> ansi256Color(q.index)
  }

private fun applyViewport(ctx: RemoteContext, metrics: TerminalMetrics) {
  val w = metrics.viewportPixelWidth
  val h = metrics.viewportPixelHeight
  ctx.mWidth = w
  ctx.mHeight = h
  ctx.mViewportWidth = w
  ctx.mViewportHeight = h
  ctx.density = metrics.density
  ctx.loadFloat(RemoteContext.ID_DENSITY, metrics.density)
  ctx.loadFloat(RemoteContext.ID_FONT_SIZE, DEFAULT_FONT_SIZE_SP * metrics.density)
  ctx.mRemoteComposeState.setWindowWidth(w)
  ctx.mRemoteComposeState.setWindowHeight(h)
}

private const val DEFAULT_FONT_SIZE_SP: Float = 14f
