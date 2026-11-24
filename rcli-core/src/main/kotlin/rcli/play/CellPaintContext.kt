package rcli.play

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.paint.PaintChangeAdapter
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.util.ArrayDeque
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Paints a document into a character grid and, for path/bitmap/canvas drawing, an offscreen raster.
 * Layout text and flat rectangles land on the grid. Paths, bitmaps, and non-rect shapes are
 * rasterized so a Kitty terminal can place the image.
 */
class CellPaintContext(
    context: HostRemoteContext,
    private val grid: CellGrid,
    val raster: BufferedImage,
    private val cellWidth: Float,
    private val cellHeight: Float,
) : PaintContext(context) {
    private val host = context
    private val graphics: Graphics2D = raster.createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        background = Color(0, 0, 0, 0)
        clearRect(0, 0, raster.width, raster.height)
    }
    private val transformStack = ArrayDeque<AffineTransform>()
    private class SavedClip(val shape: java.awt.Shape?)
    private val clipStack = ArrayDeque<SavedClip>()
    private var transform = AffineTransform()
    private val paintStack = ArrayDeque<PaintState>()
    private var paint = PaintState()
    var rasterWorthy: Boolean = false

    private val changes = object : PaintChangeAdapter() {
        override fun setTextSize(size: Float) {
            paint.textSize = size
        }

        override fun setColor(color: Int) {
            paint.color = color
        }

        override fun setStrokeWidth(width: Float) {
            paint.strokeWidth = width
        }

        override fun setStyle(style: Int) {
            paint.style = style
        }

        override fun setAlpha(a: Float) {
            val rgb = paint.color and 0x00FFFFFF
            val alpha = (a.coerceIn(0f, 1f) * 255f).toInt()
            paint.color = (alpha shl 24) or rgb
        }
    }

    override fun drawBitmap(
        imageId: Int,
        srcLeft: Int,
        srcTop: Int,
        srcRight: Int,
        srcBottom: Int,
        dstLeft: Int,
        dstTop: Int,
        dstRight: Int,
        dstBottom: Int,
        cdId: Int,
    ) {
        blit(
            imageId,
            srcLeft.toFloat(),
            srcTop.toFloat(),
            srcRight.toFloat(),
            srcBottom.toFloat(),
            dstLeft.toFloat(),
            dstTop.toFloat(),
            dstRight.toFloat(),
            dstBottom.toFloat(),
        )
    }

    override fun scale(scaleX: Float, scaleY: Float) {
        transform.scale(scaleX.toDouble(), scaleY.toDouble())
    }

    override fun translate(translateX: Float, translateY: Float) {
        transform.translate(translateX.toDouble(), translateY.toDouble())
    }

    override fun drawArc(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        startAngle: Float,
        sweepAngle: Float,
    ) {
        rasterWorthy = true
        withGraphics {
            paintShape(java.awt.geom.Arc2D.Float(left, top, right - left, bottom - top, startAngle, sweepAngle, java.awt.geom.Arc2D.OPEN))
        }
    }

    override fun drawSector(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        startAngle: Float,
        sweepAngle: Float,
    ) {
        rasterWorthy = true
        withGraphics {
            paintShape(java.awt.geom.Arc2D.Float(left, top, right - left, bottom - top, startAngle, sweepAngle, java.awt.geom.Arc2D.PIE))
        }
    }

    override fun drawBitmap(id: Int, left: Float, top: Float, right: Float, bottom: Float) {
        blit(id, 0f, 0f, -1f, -1f, left, top, right, bottom)
    }

    override fun drawCircle(centerX: Float, centerY: Float, radius: Float) {
        rasterWorthy = true
        val d = radius * 2f
        withGraphics {
            paintShape(java.awt.geom.Ellipse2D.Float(centerX - radius, centerY - radius, d, d))
        }
        fillCells(centerX - radius, centerY - radius, centerX + radius, centerY + radius, paint.color, '●')
    }

    override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) {
        rasterWorthy = true
        withGraphics { paintShape(java.awt.geom.Line2D.Float(x1, y1, x2, y2)) }
    }

    override fun drawOval(left: Float, top: Float, right: Float, bottom: Float) {
        rasterWorthy = true
        withGraphics { paintShape(java.awt.geom.Ellipse2D.Float(left, top, right - left, bottom - top)) }
        fillCells(left, top, right, bottom, paint.color, '●')
    }

    override fun drawPath(id: Int, start: Float, end: Float) {
        val data = host.getPathData(id) ?: return
        rasterWorthy = true
        val path = pathFrom(data)
        withGraphics { paintShape(path) }
    }

    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float) {
        withGraphics { paintShape(Rectangle2D.Float(left, top, right - left, bottom - top)) }
        fillCells(left, top, right, bottom, paint.color, ' ')
    }

    override fun savePaint() {
        paintStack.addLast(paint.copy())
    }

    override fun restorePaint() {
        if (paintStack.isNotEmpty()) {
            paint = paintStack.removeLast()
        }
    }

    override fun replacePaint(paintBundle: PaintBundle) {
        paintBundle.applyPaintChange(this, changes)
    }

    override fun drawRoundRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radiusX: Float,
        radiusY: Float,
    ) {
        rasterWorthy = true
        withGraphics {
            paintShape(
                java.awt.geom.RoundRectangle2D.Float(
                    left,
                    top,
                    right - left,
                    bottom - top,
                    radiusX * 2f,
                    radiusY * 2f,
                ),
            )
        }
        fillCells(left, top, right, bottom, paint.color, ' ')
    }

    override fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) {
        rasterWorthy = true
        val text = getText(textId) ?: return
        val data = host.getPathData(pathId) ?: return
        val path = pathFrom(data)
        withGraphics {
            translate(hOffset.toDouble(), vOffset.toDouble())
            clip(path)
            drawString(text, 0, 0)
        }
    }

    override fun getTextBounds(textId: Int, start: Int, end: Int, flags: Int, bounds: FloatArray) {
        val raw = getText(textId).orEmpty()
        val slice = slice(raw, start, end)
        val metrics = graphics.getFontMetrics(font())
        val width = if (slice.isEmpty()) 0 else metrics.stringWidth(slice)
        bounds[0] = 0f
        bounds[1] = -metrics.ascent.toFloat()
        bounds[2] = width.toFloat()
        bounds[3] = metrics.descent.toFloat()
    }

    override fun layoutComplexText(
        textId: Int,
        start: Int,
        end: Int,
        alignment: Int,
        overflow: Int,
        maxLines: Int,
        maxWidth: Float,
        maxHeight: Float,
        letterSpacing: Float,
        lineHeightAdd: Float,
        lineHeightMultiplier: Float,
        lineBreakStrategy: Int,
        hyphenationFrequency: Int,
        justificationMode: Int,
        useUnderline: Boolean,
        strikethrough: Boolean,
        flags: Int,
    ): RcPlatformServices.ComputedTextLayout? {
        val raw = getText(textId).orEmpty()
        val slice = slice(raw, start, end)
        val metrics = graphics.getFontMetrics(font())
        val widthLimit = if (maxWidth.isFinite() && maxWidth > 0f) maxWidth else metrics.stringWidth(slice).toFloat()
        val lines = wrap(slice, metrics, widthLimit, maxLines)
        val lineHeight = metrics.height * lineHeightMultiplier + lineHeightAdd
        val width = lines.maxOfOrNull { metrics.stringWidth(it) }?.toFloat() ?: 0f
        val height = lines.size * lineHeight
        return SimpleTextLayout(width, height.coerceAtLeast(metrics.height.toFloat()), lines.size)
    }

    override fun drawTextRun(
        textId: Int,
        start: Int,
        end: Int,
        contextStart: Int,
        contextEnd: Int,
        x: Float,
        y: Float,
        rtl: Boolean,
    ) {
        val raw = getText(textId).orEmpty()
        val text = slice(raw, start, end)
        if (text.isEmpty()) return
        val origin = map(x, y)
        val metrics = graphics.getFontMetrics(font())
        var column = floor(origin.x / cellWidth).toInt()
        val row = floor((origin.y - metrics.ascent) / cellHeight).toInt()
        for (ch in text) {
            grid.put(column, row, ch, paint.color)
            column++
        }
    }

    override fun drawComplexText(computedTextLayout: RcPlatformServices.ComputedTextLayout?) {
        // Single-line documents use drawTextRun. Complex layouts are measured for wrap size.
    }

    override fun drawTweenPath(path1Id: Int, path2Id: Int, tween: Float, start: Float, end: Float) {
        drawPath(if (tween < 0.5f) path1Id else path2Id, start, end)
    }

    override fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) {
        val chosen = host.getPathData(if (tween < 0.5f) path1 else path2) ?: return
        host.loadPathData(out, 0, chosen.copyOf())
    }

    override fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) {
        val first = host.getPathData(path1) ?: return
        host.loadPathData(out, 0, first.copyOf())
    }

    override fun applyPaint(paintData: PaintBundle) {
        paintData.applyPaintChange(this, changes)
    }

    override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) {
        transform.translate(centerX.toDouble(), centerY.toDouble())
        transform.scale(scaleX.toDouble(), scaleY.toDouble())
        transform.translate(-centerX.toDouble(), -centerY.toDouble())
    }

    override fun matrixTranslate(translateX: Float, translateY: Float) {
        translate(translateX, translateY)
    }

    override fun matrixSkew(skewX: Float, skewY: Float) {
        transform.shear(skewX.toDouble(), skewY.toDouble())
    }

    override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) {
        transform.rotate(Math.toRadians(rotate.toDouble()), pivotX.toDouble(), pivotY.toDouble())
    }

    override fun matrixSave() {
        transformStack.addLast(AffineTransform(transform))
        clipStack.addLast(SavedClip(deviceClip()))
    }

    override fun matrixRestore() {
        if (transformStack.isNotEmpty()) {
            transform = transformStack.removeLast()
        }
        if (clipStack.isNotEmpty()) {
            setDeviceClip(clipStack.removeLast().shape)
        }
    }

    private fun deviceClip(): java.awt.Shape? {
        val previous = graphics.transform
        graphics.transform = AffineTransform()
        val clip = graphics.clip
        graphics.transform = previous
        return clip
    }

    private fun setDeviceClip(clip: java.awt.Shape?) {
        val previous = graphics.transform
        graphics.transform = AffineTransform()
        graphics.clip = clip
        graphics.transform = previous
    }

    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) {
        withGraphics {
            clip(Rectangle2D.Float(left, top, right - left, bottom - top))
        }
    }

    override fun clipPath(pathId: Int, regionOp: Int) {
        val data = host.getPathData(pathId) ?: return
        withGraphics { clip(pathFrom(data)) }
    }

    override fun roundedClipRect(
        width: Float,
        height: Float,
        topStart: Float,
        topEnd: Float,
        bottomStart: Float,
        bottomEnd: Float,
    ) {
        withGraphics { clip(Rectangle2D.Float(0f, 0f, width, height)) }
    }

    override fun reset() {
        transform = AffineTransform()
        transformStack.clear()
        clipStack.clear()
        paint = PaintState()
        paintStack.clear()
        graphics.transform = AffineTransform()
        graphics.clip = null
    }

    override fun startGraphicsLayer(w: Int, h: Int) {
        matrixSave()
    }

    override fun setGraphicsLayer(attributes: HashMap<Int, Any>) {}

    override fun endGraphicsLayer() {
        matrixRestore()
    }

    override fun getText(id: Int): String? = host.getText(id)

    override fun matrixFromPath(pathId: Int, fraction: Float, vOffset: Float, flags: Int) {}

    override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) {
        rasterWorthy = true
    }

    fun dispose() {
        graphics.dispose()
    }

    private fun blit(
        id: Int,
        srcLeft: Float,
        srcTop: Float,
        srcRight: Float,
        srcBottom: Float,
        dstLeft: Float,
        dstTop: Float,
        dstRight: Float,
        dstBottom: Float,
    ) {
        val image = host.bitmaps[id] ?: return
        rasterWorthy = true
        withGraphics {
            val sx2 = if (srcRight < 0f) image.width.toFloat() else srcRight
            val sy2 = if (srcBottom < 0f) image.height.toFloat() else srcBottom
            drawImage(
                image,
                dstLeft.toInt(),
                dstTop.toInt(),
                dstRight.toInt(),
                dstBottom.toInt(),
                srcLeft.toInt(),
                srcTop.toInt(),
                sx2.toInt(),
                sy2.toInt(),
                null,
            )
        }
        fillCells(dstLeft, dstTop, dstRight, dstBottom, 0xFF335588.toInt(), '▒')
    }

    private fun withGraphics(block: Graphics2D.() -> Unit) {
        val previous = graphics.transform
        graphics.transform = AffineTransform(transform)
        graphics.color = Color(paint.color, true)
        graphics.stroke = BasicStroke(max(1f, paint.strokeWidth))
        graphics.font = font()
        graphics.block()
        graphics.transform = previous
    }

    private fun Graphics2D.paintShape(shape: java.awt.Shape) {
        val style = this@CellPaintContext.paint.style
        if (style == PaintBundle.STYLE_STROKE) {
            draw(shape)
        } else if (style == PaintBundle.STYLE_FILL_AND_STROKE) {
            fill(shape)
            draw(shape)
        } else {
            fill(shape)
        }
    }

    private fun font(): Font {
        val size = paint.textSize.coerceIn(1f, 256f)
        return Font(Font.MONOSPACED, Font.PLAIN, size.toInt())
    }

    private fun map(x: Float, y: Float): java.awt.geom.Point2D.Float {
        val point = java.awt.geom.Point2D.Float(x, y)
        transform.transform(point, point)
        return point
    }

    private fun fillCells(left: Float, top: Float, right: Float, bottom: Float, color: Int, mark: Char) {
        val p0 = map(min(left, right), min(top, bottom))
        val p1 = map(max(left, right), max(top, bottom))
        val c0 = floor(min(p0.x, p1.x) / cellWidth).toInt()
        val c1 = ceil(max(p0.x, p1.x) / cellWidth).toInt()
        val r0 = floor(min(p0.y, p1.y) / cellHeight).toInt()
        val r1 = ceil(max(p0.y, p1.y) / cellHeight).toInt()
        for (row in r0 until r1) {
            for (column in c0 until c1) {
                grid.fill(column, row, color)
                if (mark != ' ') {
                    grid.put(column, row, mark, color)
                }
            }
        }
    }

    private fun slice(text: String, start: Int, end: Int): String {
        if (text.isEmpty()) return ""
        val from = start.coerceIn(0, text.length)
        val to = if (end < 0) text.length else end.coerceIn(from, text.length)
        return text.substring(from, to)
    }

    private fun wrap(text: String, metrics: java.awt.FontMetrics, maxWidth: Float, maxLines: Int): List<String> {
        if (text.isEmpty()) return listOf("")
        val limit = max(1, maxLines)
        val lines = ArrayList<String>()
        var current = StringBuilder()
        for (word in text.split(' ')) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (metrics.stringWidth(candidate) > maxWidth && current.isNotEmpty()) {
                lines += current.toString()
                current = StringBuilder(word)
                if (lines.size >= limit) break
            } else {
                current = StringBuilder(candidate)
            }
        }
        if (lines.size < limit && current.isNotEmpty()) {
            lines += current.toString()
        }
        return lines.ifEmpty { listOf("") }
    }

    /**
     * Remote path floats encode a command as a NaN id, then coordinates.
     * Move is `[cmd, x, y]`. Every other command inserts two unused floats after the command
     * (`[cmd, _, _, ...coords]`), matching [androidx.compose.remote.core.RemotePathBase].
     */
    private fun pathFrom(data: FloatArray): Path2D.Float {
        val path = Path2D.Float()
        var index = 0
        while (index < data.size) {
            val value = data[index]
            if (!value.isNaN()) {
                index++
                continue
            }
            when (Utils.idFromNan(value)) {
                PathData.MOVE -> {
                    if (index + 2 >= data.size) return path
                    path.moveTo(data[index + 1], data[index + 2])
                    index += 3
                }
                PathData.LINE -> {
                    val coords = index + 3
                    if (coords + 1 >= data.size) return path
                    path.lineTo(data[coords], data[coords + 1])
                    index = coords + 2
                }
                PathData.QUADRATIC -> {
                    val coords = index + 3
                    if (coords + 3 >= data.size) return path
                    path.quadTo(data[coords], data[coords + 1], data[coords + 2], data[coords + 3])
                    index = coords + 4
                }
                PathData.CONIC -> {
                    val coords = index + 3
                    if (coords + 3 >= data.size) return path
                    path.quadTo(data[coords], data[coords + 1], data[coords + 2], data[coords + 3])
                    index = coords + 5
                }
                PathData.CUBIC -> {
                    val coords = index + 3
                    if (coords + 5 >= data.size) return path
                    path.curveTo(
                        data[coords],
                        data[coords + 1],
                        data[coords + 2],
                        data[coords + 3],
                        data[coords + 4],
                        data[coords + 5],
                    )
                    index = coords + 6
                }
                PathData.CLOSE -> {
                    path.closePath()
                    index += 1
                }
                PathData.DONE -> return path
                else -> index += 1
            }
        }
        return path
    }

    private data class PaintState(
        var color: Int = 0xFF000000.toInt(),
        var textSize: Float = 16f,
        var strokeWidth: Float = 1f,
        var style: Int = PaintBundle.STYLE_FILL,
    )

    private class SimpleTextLayout(
        private val width: Float,
        private val height: Float,
        private val lines: Int,
    ) : RcPlatformServices.ComputedTextLayout {
        override fun getWidth(): Float = width
        override fun getHeight(): Float = height
        override fun getVisibleLineCount(): Int = lines
        override fun isHyphenatedText(): Boolean = false
    }
}
