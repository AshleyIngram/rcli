package rcli.play

import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.Operation
import androidx.compose.remote.core.operations.layout.ClickModifierOperation
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.Container
import androidx.compose.remote.core.operations.layout.modifiers.ComponentModifiers
import rcli.document.RcDocument
import rcli.profile.Capability
import rcli.profile.CliProfile
import rcli.profile.DocumentCheck
import rcli.profile.classify
import rcli.profile.eachOperation
import java.awt.image.BufferedImage
import kotlin.math.roundToInt

data class PlayFrame(
    val plain: String,
    val ansi: String,
    val notices: List<String>,
    val raster: BufferedImage?,
    val placeOnKitty: Boolean,
    val hostActions: List<String>,
    val focusedIndex: Int,
    val clickableCount: Int,
)

/**
 * Lays out a profile-clean document on the host and paints it to a character grid.
 * Keyboard focus walks clickable components. Activating one runs its actions through remote-core.
 */
class CellPlayer(
    val document: RcDocument,
    val profile: CliProfile,
    val columns: Int = 80,
    val rows: Int = 24,
    private val kittySupported: Boolean = false,
) {
    val cellWidth = 8f
    val cellHeight = 16f
    private val widthPx = columns * cellWidth
    private val heightPx = rows * cellHeight
    private val grid = CellGrid(columns, rows)
    private val context = HostRemoteContext()
    private var focus = 0
    private var ready = false

    val check = DocumentCheck.check(document, profile)

    fun frame(): PlayFrame {
        ensureReady()
        paint()
        return snapshot()
    }

    fun focusNext() {
        val count = clickables().size
        if (count == 0) return
        focus = (focus + 1) % count
    }

    fun focusPrevious() {
        val count = clickables().size
        if (count == 0) return
        focus = (focus - 1 + count) % count
    }

    fun activateFocused(): Boolean {
        ensureReady()
        val target = clickables().getOrNull(focus) ?: return false
        val handled = target.onClick(context, document.document, -1f, -1f)
        if (handled) {
            document.document.invalidateMeasure()
        }
        return handled
    }

    /** Click in terminal cell coordinates (0-based). */
    fun clickCell(column: Int, row: Int): Boolean {
        ensureReady()
        val root = document.document.rootLayoutComponent ?: return false
        val x = column * cellWidth + cellWidth / 2f
        val y = row * cellHeight + cellHeight / 2f
        val handled = root.onClick(context, document.document, x, y)
        if (handled) {
            document.document.invalidateMeasure()
            val hits = clickables()
            val index = hits.indexOfFirst { component ->
                val loc = location(component)
                val c0 = (loc[0] / cellWidth).toInt()
                val r0 = (loc[1] / cellHeight).toInt()
                val c1 = ((loc[0] + component.width) / cellWidth).roundToInt().coerceAtLeast(c0 + 1)
                val r1 = ((loc[1] + component.height) / cellHeight).roundToInt().coerceAtLeast(r0 + 1)
                column in c0 until c1 && row in r0 until r1
            }
            if (index >= 0) focus = index
        }
        return handled
    }

    private fun ensureReady() {
        if (ready) return
        if (!check.passed) {
            ready = true
            return
        }
        val density = document.document.density
        if (density.isFinite() && density > 0f) {
            context.density = density
        } else {
            context.density = 1f
        }
        context.mWidth = widthPx
        context.mHeight = heightPx
        document.document.initializeContext(context)
        // Ripples are pointer chrome. They paint a circle through the same cell grid as text,
        // so a click would cover the label. Actions still run.
        context.setAnimationEnabled(false)
        ready = true
    }

    private fun paint() {
        grid.clear()
        if (!check.passed) return
        val raster = BufferedImage(widthPx.toInt(), heightPx.toInt(), BufferedImage.TYPE_INT_ARGB)
        val paint = CellPaintContext(context, grid, raster, cellWidth, cellHeight)
        context.setPaintContext(paint)
        context.mWidth = widthPx
        context.mHeight = heightPx
        document.document.paint(context, Theme.UNSPECIFIED)
        markFocus()
        lastRaster = if (paint.rasterWorthy) raster else null
        paint.dispose()
    }

    private var lastRaster: BufferedImage? = null

    private fun snapshot(): PlayFrame {
        val notices = ArrayList<String>()
        if (!check.passed) {
            notices += "profile ${profile.id} rejected this document; nothing was played"
            notices += check.report(document.sourceName)
        } else if (profile == CliProfile.CLI_KITTY && wantsRaster() && !kittySupported) {
            notices += KITTY_UNAVAILABLE
        } else if (profile == CliProfile.CLI_KITTY && wantsRaster() && kittySupported) {
            notices += "cli-kitty: raster placed with the Kitty graphics protocol"
        }
        val clicks = clickables()
        val place = profile == CliProfile.CLI_KITTY && kittySupported && lastRaster != null
        return PlayFrame(
            plain = grid.plain(),
            ansi = grid.ansi(),
            notices = notices,
            raster = lastRaster,
            placeOnKitty = place,
            hostActions = context.hostActions.toList(),
            focusedIndex = if (clicks.isEmpty()) -1 else focus.coerceIn(0, clicks.lastIndex),
            clickableCount = clicks.size,
        )
    }

    private fun wantsRaster(): Boolean {
        if (lastRaster != null) return true
        var found = false
        eachOperation(document.document.operations) { op ->
            val fact = classify(op) ?: return@eachOperation
            if (fact.capability == Capability.PATH ||
                fact.capability == Capability.BITMAP ||
                fact.capability == Capability.CANVAS_PAINT
            ) {
                found = true
            }
        }
        return found
    }

    private fun markFocus() {
        val target = clickables().getOrNull(focus) ?: return
        val loc = location(target)
        val c0 = (loc[0] / cellWidth).toInt()
        val r0 = (loc[1] / cellHeight).toInt()
        val c1 = ((loc[0] + target.width) / cellWidth).roundToInt().coerceAtLeast(c0)
        val r1 = ((loc[1] + target.height) / cellHeight).roundToInt().coerceAtLeast(r0)
        for (row in r0..r1) {
            for (column in c0..c1) {
                grid.reverse(column, row)
            }
        }
    }

    private fun clickables(): List<Component> {
        val root = document.document.rootLayoutComponent ?: return emptyList()
        val found = ArrayList<Component>()
        fun walk(component: Component) {
            if (component.mList.any { hasClick(it) }) {
                found += component
            }
            for (child in component.mList) {
                if (child is Component) walk(child)
            }
        }
        walk(root)
        return found.sortedWith(compareBy({ location(it)[1] }, { location(it)[0] }))
    }

    private fun hasClick(op: Operation): Boolean {
        if (op is ClickModifierOperation) return true
        val children = when (op) {
            is ComponentModifiers -> op.list
            is Container -> if (op is Component) return false else op.list
            else -> return false
        }
        return children.any { hasClick(it) }
    }

    private fun location(component: Component): FloatArray {
        val loc = FloatArray(2)
        if (ready && check.passed) {
            component.getLocationInWindow(context, loc)
        }
        if (loc[0] == 0f && loc[1] == 0f) {
            loc[0] = component.x
            loc[1] = component.y
        }
        return loc
    }

    companion object {
        const val KITTY_UNAVAILABLE: String =
            "cli-kitty: this terminal does not support the Kitty graphics protocol; " +
                "path, bitmap, and canvas paint were not placed. The cell layout is still shown."
    }
}
