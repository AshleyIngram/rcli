package codes.ingram.rcli.lib

import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import kotlin.math.nextDown

internal class LoadMutationFrame(val themeGenerationBeforeLoad: Long) {
  val mutatedNames: LinkedHashSet<String> = LinkedHashSet()
  var appliedToNewContext: Map<String, Any>? = null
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

  fun markDocumentCallbacksEntered() {
    val currentFrame = activeLoadFrames.lastOrNull() ?: return
    if (currentFrame.appliedToNewContext == null) {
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
