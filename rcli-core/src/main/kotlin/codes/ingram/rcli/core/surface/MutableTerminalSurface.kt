package codes.ingram.rcli.core.surface

/**
 * Default mutable [TerminalSurfaceWriter] implementation owning a [CellGrid], frame-scoped
 * [GraphicsLayer] list, and optional [CursorState].
 *
 * Call [reset] between frames to clear prior frame state and [buildFrame] to capture a defensively
 * isolated [TerminalFrame] snapshot unaffected by subsequent writes or resets.
 */
public class MutableTerminalSurface(columns: Int, rows: Int) : TerminalSurfaceWriter {
  override val grid: CellGrid = CellGrid(columns, rows)

  private val graphicsLayers: MutableList<GraphicsLayer> = mutableListOf()
  private var cursor: CursorState? = null

  /** Appends an offscreen RGBA [layer] to the current frame. */
  override fun addGraphicsLayer(layer: GraphicsLayer) {
    graphicsLayers.add(layer)
  }

  /** Sets the desired terminal [cursor] state for the current frame, or `null` for default. */
  override fun setCursor(cursor: CursorState?) {
    this.cursor = cursor
  }

  /**
   * Resets [grid] with [fill], clears all accumulated graphics layers, and clears the cursor state.
   *
   * Validates and resets [grid] before clearing layers or cursor so an invalid [fill] cell leaves
   * all existing surface state unmodified.
   */
  public fun reset(fill: Cell = Cell.EMPTY) {
    grid.reset(fill)
    graphicsLayers.clear()
    cursor = null
  }

  /**
   * Finalizes the current surface state into an immutable [TerminalFrame] defensively isolated from
   * later mutations or [reset] calls.
   */
  override fun buildFrame(): TerminalFrame =
    TerminalFrame(grid = grid.snapshot(), graphicsLayers = graphicsLayers.toList(), cursor = cursor)
}
