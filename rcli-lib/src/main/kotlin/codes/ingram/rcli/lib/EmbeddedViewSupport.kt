package codes.ingram.rcli.lib

import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import kotlin.math.nextDown

internal class LoadMutationFrame(val themeGenerationBeforeLoad: Long) {
  val mutatedNames: LinkedHashSet<String> = LinkedHashSet()
  val staleValuesByName: LinkedHashMap<String, LinkedHashMap<Class<*>, Any>> = LinkedHashMap()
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

  fun recordSet(name: String, value: Any) {
    val previous = activeOverrides.put(name, value)
    for (frame in activeLoadFrames) {
      frame.mutatedNames.add(name)
      if (previous != null) {
        frame.staleValuesByName.getOrPut(name) { LinkedHashMap() }[previous.javaClass] = previous
      }
    }
  }

  fun recordClear(name: String) {
    val removed = activeOverrides.remove(name)
    if (removed != null) {
      for (frame in activeLoadFrames) {
        frame.mutatedNames.add(name)
        frame.staleValuesByName.getOrPut(name) { LinkedHashMap() }[removed.javaClass] = removed
      }
    }
  }

  fun reconcileOnto(player: TerminalDocumentPlayer, frame: LoadMutationFrame) {
    if (frame.mutatedNames.isEmpty()) return
    // Pass 1: prime-and-clear any variable channels removed or replaced by a different type so
    // TerminalDocumentPlayer.clearVariableOverride unlocks and restores baselines on the new
    // context before Pass 2 re-applies active overrides.
    for (name in frame.mutatedNames) {
      val staleByType = frame.staleValuesByName[name]
      if (staleByType != null) {
        clearStaleOverrides(player, name, activeOverrides[name], staleByType)
      }
    }
    // Pass 2: re-apply current values for all mutated names onto the newly committed context.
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

  private fun clearStaleOverrides(
    player: TerminalDocumentPlayer,
    name: String,
    current: Any?,
    staleByType: Map<Class<*>, Any>,
  ) {
    for ((staleClass, staleValue) in staleByType) {
      if (current == null || staleClass != current.javaClass) {
        player.setVariableOverride(name, staleValue)
        player.clearVariableOverride(name)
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
