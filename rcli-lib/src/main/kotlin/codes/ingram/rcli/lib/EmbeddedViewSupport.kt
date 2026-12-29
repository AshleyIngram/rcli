package codes.ingram.rcli.lib

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import kotlin.math.nextDown

internal class LoadMutationFrame(val themeGenerationBeforeLoad: Long) {
  val mutatedNames: LinkedHashSet<String> = LinkedHashSet()
  var appliedToNewContext: Map<String, Any>? = null
  var createPaintContextDepth: Int = 0
  var paintContextReady: Boolean = false
}

internal class LoadTrackingTerminalProfile(
  private val delegate: TerminalProfile,
  private val tracker: LoadVariableTracker,
) : TerminalProfile by delegate {
  override fun createPaintContext(
    context: RemoteContext,
    metrics: TerminalMetrics,
    surface: TerminalSurfaceWriter,
  ): PaintContext = tracker.withCreatePaintContext {
    delegate.createPaintContext(context, metrics, surface)
  }
}

internal class LoadVariableTracker {
  private val activeOverrides: LinkedHashMap<String, Any> = LinkedHashMap()
  private val activeLoadFrames: ArrayDeque<LoadMutationFrame> = ArrayDeque()

  fun pushFrame(themeGenerationBeforeLoad: Long): LoadMutationFrame {
    val frame = LoadMutationFrame(themeGenerationBeforeLoad = themeGenerationBeforeLoad)
    activeLoadFrames.addLast(frame)
    return frame
  }

  fun popFrame() {
    if (activeLoadFrames.isNotEmpty()) {
      activeLoadFrames.removeLast()
    }
  }

  fun <T> withCreatePaintContext(block: () -> T): T {
    val frame = activeLoadFrames.lastOrNull()
    val trackingFrame = if (frame != null && !frame.paintContextReady) frame else null
    if (trackingFrame != null) {
      trackingFrame.createPaintContextDepth += 1
    }
    var succeeded = false
    try {
      val result = block()
      succeeded = true
      return result
    } finally {
      if (trackingFrame != null) {
        trackingFrame.createPaintContextDepth -= 1
        if (succeeded && trackingFrame.createPaintContextDepth == 0) {
          trackingFrame.paintContextReady = true
        }
      }
    }
  }

  fun markDocumentCallbacksEntered() {
    val currentFrame = activeLoadFrames.lastOrNull() ?: return
    if (
      currentFrame.paintContextReady &&
        currentFrame.createPaintContextDepth == 0 &&
        currentFrame.appliedToNewContext == null
    ) {
      currentFrame.appliedToNewContext = LinkedHashMap(activeOverrides)
    }
  }

  fun recordSet(name: String, value: Any) {
    activeOverrides[name] = value
    for (frame in activeLoadFrames) {
      frame.mutatedNames.add(name)
    }
  }

  fun recordClear(name: String) {
    val removed = activeOverrides.remove(name)
    if (removed != null) {
      for (frame in activeLoadFrames) {
        frame.mutatedNames.add(name)
      }
    }
  }

  fun reconcileOnto(player: TerminalDocumentPlayer, frame: LoadMutationFrame) {
    val applied = frame.appliedToNewContext ?: return
    if (frame.mutatedNames.isEmpty()) return
    // Pass 1: prime-and-clear only channels that were actually applied to newContext before
    // initializeContext callbacks ran and were later removed or replaced with a different type.
    for ((name, appliedValue) in applied) {
      val current = activeOverrides[name]
      if (current == null || current.javaClass != appliedValue.javaClass) {
        player.setVariableOverride(name, appliedValue)
        player.clearVariableOverride(name)
      }
    }
    // Pass 2: apply current active overrides for all names mutated while this load was active.
    for (name in frame.mutatedNames) {
      val current = activeOverrides[name]
      if (current != null) {
        player.setVariableOverride(name, current)
      }
    }
  }

  fun clearAll() {
    activeOverrides.clear()
  }
}

internal class PlayerViewportTracker(initialMetrics: TerminalMetrics) {
  var fieldMetrics: TerminalMetrics = initialMetrics
    private set

  var surfaceMetrics: TerminalMetrics = initialMetrics
    private set

  var contextDetached: Boolean = false
    private set

  fun isSyncedWith(targetMetrics: TerminalMetrics): Boolean =
    !contextDetached && surfaceMetrics == targetMetrics && fieldMetrics == targetMetrics

  fun recordLoadCommitted(loadMetrics: TerminalMetrics) {
    surfaceMetrics = loadMetrics
    contextDetached = false
  }

  fun applyPlayerViewport(
    player: TerminalDocumentPlayer,
    targetMetrics: TerminalMetrics,
    documentGeneration: () -> Long,
  ): Boolean {
    val genBefore = documentGeneration()
    player.setViewport(targetMetrics)
    fieldMetrics = targetMetrics
    surfaceMetrics = targetMetrics
    val detached = documentGeneration() != genBefore
    contextDetached = detached
    return !detached
  }

  fun reconcile(
    player: TerminalDocumentPlayer,
    maxRetries: Int,
    isClosed: () -> Boolean,
    currentMetrics: () -> TerminalMetrics,
    documentGeneration: () -> Long,
  ) {
    if (isClosed() || isSyncedWith(currentMetrics())) return
    var playerMutated = false
    AutoCloseable {
      if (playerMutated && !isClosed() && !isSyncedWith(currentMetrics())) {
        applyPlayerViewport(player, currentMetrics(), documentGeneration)
      }
    }
      .use {
        var retries = 0
        while (!isClosed() && !isSyncedWith(currentMetrics())) {
          retries += 1
          check(retries <= maxRetries) {
            "Viewport reconciliation did not stabilize after $maxRetries retries"
          }
          applyPlayerViewport(player, currentMetrics(), documentGeneration)
          playerMutated = true
        }
      }
  }
}

internal class TranslatedPointer(
  val event: TerminalInputEvent.Pointer,
  val inBounds: Boolean,
)

internal class TranslatedAxis(val localPx: Float, val inBounds: Boolean)

internal fun translatePointer(
  event: TerminalInputEvent.Pointer,
  viewport: EmbeddedViewport,
  viewportRelative: Boolean,
): TranslatedPointer? {
  val originCol = if (viewportRelative) 0 else viewport.originCol
  val originRow = if (viewportRelative) 0 else viewport.originRow
  val localColLong = event.col.toLong() - originCol.toLong()
  val localRowLong = event.row.toLong() - originRow.toLong()
  val localCol = localColLong.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
  val localRow = localRowLong.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

  val metrics = viewport.metrics
  val pixelX = event.pixelX
  val pixelY = event.pixelY
  if (pixelX != null && pixelY != null) {
    val axisX =
      translatePixelAxis(
        rawPx = pixelX,
        originPx = metrics.colToPx(originCol),
        endPx = metrics.colToPx(originCol + metrics.columns),
        viewportPx = metrics.viewportPixelWidth,
      )
    val axisY =
      translatePixelAxis(
        rawPx = pixelY,
        originPx = metrics.rowToPx(originRow),
        endPx = metrics.rowToPx(originRow + metrics.rows),
        viewportPx = metrics.viewportPixelHeight,
      )
    return if (axisX == null || axisY == null) {
      null
    } else {
      TranslatedPointer(
        event =
          event.copy(
            col = localCol,
            row = localRow,
            pixelX = axisX.localPx,
            pixelY = axisY.localPx,
          ),
        inBounds = axisX.inBounds && axisY.inBounds,
      )
    }
  }
  val hasFiniteCenter =
    metrics.cellCenterX(localCol).isFinite() && metrics.cellCenterY(localRow).isFinite()
  if (!hasFiniteCenter) return null
  val inCellBounds =
    localColLong in 0L until viewport.columns.toLong() &&
      localRowLong in 0L until viewport.rows.toLong()
  return TranslatedPointer(
    event = event.copy(col = localCol, row = localRow),
    inBounds = inCellBounds,
  )
}

internal fun translatePixelAxis(
  rawPx: Float,
  originPx: Float,
  endPx: Float,
  viewportPx: Float,
): TranslatedAxis? {
  if (!originPx.isFinite()) return null
  val rawLocalPx = (rawPx.toDouble() - originPx.toDouble()).toFloat()
  if (!rawLocalPx.isFinite()) return null
  val inBounds =
    if (endPx.isFinite()) {
      rawPx >= originPx && rawPx < endPx
    } else {
      rawLocalPx >= 0f && rawLocalPx < viewportPx
    }
  val clampedLocalPx =
    if (inBounds && rawLocalPx >= viewportPx) viewportPx.nextDown() else rawLocalPx
  return TranslatedAxis(localPx = clampedLocalPx, inBounds = inBounds)
}

internal fun hasFiniteScrollDelta(
  scrollEvent: TerminalInputEvent.Pointer,
  metrics: TerminalMetrics,
): Boolean {
  if (scrollEvent.scrollDeltaY == 0) return false
  val baseY = scrollEvent.pixelY ?: metrics.cellCenterY(scrollEvent.row)
  val deltaY = -(scrollEvent.scrollDeltaY.toDouble() * metrics.cellPixelHeight.toDouble()).toFloat()
  val endY = baseY + deltaY
  return deltaY.isFinite() && endY.isFinite()
}
