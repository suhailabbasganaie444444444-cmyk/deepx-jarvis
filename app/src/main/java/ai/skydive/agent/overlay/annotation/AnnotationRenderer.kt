package ai.skydive.agent.overlay.annotation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF

/**
 * Reusable zero-churn Canvas renderer shared by the live overlay view, rotation rebuilds,
 * transparent PNG export, and annotated screenshot compositing.
 */
class AnnotationRenderer {

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val pencilGrainPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val eraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.TRANSPARENT
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    private val arrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        strokeJoin = Paint.Join.ROUND
    }

    private val dotFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val path = Path()
    private val arrowPath = Path()
    private val rect = RectF()

    /**
     * Draws a complete stroke list onto [canvas] sized [dstWidth] x [dstHeight].
     */
    fun drawAll(canvas: Canvas, strokes: List<AnnotationStroke>, dstWidth: Int, dstHeight: Int) {
        for (i in strokes.indices) {
            drawStroke(canvas, strokes[i], dstWidth, dstHeight)
        }
    }

    /**
     * Draws a single committed or live-preview stroke onto [canvas], remapping proportionally
     * when the display rotates or exports to a different bitmap size.
     */
    fun drawStroke(canvas: Canvas, stroke: AnnotationStroke, dstWidth: Int, dstHeight: Int) {
        val pts = stroke.points
        if (pts.isEmpty()) return

        val width = AnnotationGeometry.remapStrokeWidth(
            stroke.strokeWidthPx,
            stroke.sourceWidth,
            stroke.sourceHeight,
            dstWidth,
            dstHeight
        )

        val effectiveWidth = width * stroke.tool.widthMultiplier()

        when (stroke.tool) {
            AnnotationTool.ERASER -> drawEraserPath(canvas, stroke, pts, effectiveWidth, dstWidth, dstHeight)
            AnnotationTool.PEN -> drawFreehandPath(canvas, stroke, pts, effectiveWidth, dstWidth, dstHeight, isPencil = false)
            AnnotationTool.PENCIL -> drawFreehandPath(canvas, stroke, pts, effectiveWidth, dstWidth, dstHeight, isPencil = true)
            AnnotationTool.HIGHLIGHTER -> drawHighlighterPath(canvas, stroke, pts, effectiveWidth, dstWidth, dstHeight)
            AnnotationTool.LINE -> drawLine(canvas, stroke, pts, effectiveWidth, dstWidth, dstHeight)
            AnnotationTool.ARROW -> drawArrow(canvas, stroke, pts, effectiveWidth, dstWidth, dstHeight)
            AnnotationTool.RECTANGLE -> drawRectangle(canvas, stroke, pts, effectiveWidth, dstWidth, dstHeight)
            AnnotationTool.CIRCLE -> drawOval(canvas, stroke, pts, effectiveWidth, dstWidth, dstHeight)
        }
    }

    private fun drawEraserPath(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        dstW: Int,
        dstH: Int
    ) {
        eraserPaint.strokeWidth = effectiveWidth
        if (pts.size == 1) {
            val (x, y) = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            eraserPaint.style = Paint.Style.FILL
            canvas.drawCircle(x, y, effectiveWidth * 0.5f, eraserPaint)
            eraserPaint.style = Paint.Style.STROKE
            return
        }
        buildSmoothPath(pts, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        canvas.drawPath(path, eraserPaint)
    }

    private fun drawHighlighterPath(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        dstW: Int,
        dstH: Int
    ) {
        strokePaint.color = AnnotationPalette.applyAlpha(stroke.colorArgb, stroke.tool.defaultAlphaMultiplier())
        strokePaint.strokeWidth = effectiveWidth
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeJoin = Paint.Join.ROUND
        if (pts.size == 1) {
            val (x, y) = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            val half = effectiveWidth * 0.5f
            canvas.drawLine(x - half * 0.45f, y, x + half * 0.45f, y, strokePaint)
        } else {
            buildSmoothPath(pts, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            canvas.drawPath(path, strokePaint)
        }
        strokePaint.strokeCap = Paint.Cap.ROUND
    }

    private fun drawFreehandPath(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        dstW: Int,
        dstH: Int,
        isPencil: Boolean
    ) {
        val alphaMult = stroke.tool.defaultAlphaMultiplier()
        val mainColor = AnnotationPalette.applyAlpha(stroke.colorArgb, alphaMult)
        val hasStylusPressure = pts.any { it.isStylus }

        if (pts.size == 1) {
            val (x, y) = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            val r = (effectiveWidth * pts[0].pressure.coerceIn(0.35f, 1.5f) * 0.5f).coerceAtLeast(1f)
            dotFillPaint.color = mainColor
            canvas.drawCircle(x, y, r, dotFillPaint)
            return
        }

        if (hasStylusPressure) {
            // Smooth variable-width pressure segments for stylus input
            strokePaint.color = mainColor
            strokePaint.strokeCap = Paint.Cap.ROUND
            strokePaint.strokeJoin = Paint.Join.ROUND
            if (isPencil) {
                pencilGrainPaint.color = AnnotationPalette.applyAlpha(stroke.colorArgb, 0.24f)
            }
            var prev = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            for (i in 1 until pts.size) {
                val cur = AnnotationGeometry.remapPoint(pts[i].x, pts[i].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
                val segPressure = ((pts[i - 1].pressure + pts[i].pressure) * 0.5f).coerceIn(0.30f, 1.55f)
                val segW = (effectiveWidth * segPressure).coerceAtLeast(1f)
                strokePaint.strokeWidth = segW
                if (isPencil) {
                    pencilGrainPaint.strokeWidth = segW * 1.45f
                    canvas.drawLine(prev.first, prev.second, cur.first, cur.second, pencilGrainPaint)
                }
                canvas.drawLine(prev.first, prev.second, cur.first, cur.second, strokePaint)
                prev = cur
            }
            return
        }

        buildSmoothPath(pts, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        if (isPencil) {
            // Dual-pass graphite look: soft wider tooth layer + crisp darker core (zero BlurMaskFilter issues)
            pencilGrainPaint.color = AnnotationPalette.applyAlpha(stroke.colorArgb, 0.24f)
            pencilGrainPaint.strokeWidth = effectiveWidth * 1.55f
            canvas.drawPath(path, pencilGrainPaint)
        }
        strokePaint.color = mainColor
        strokePaint.strokeWidth = effectiveWidth
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(path, strokePaint)
    }

    private fun drawLine(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        dstW: Int,
        dstH: Int
    ) {
        val start = AnnotationGeometry.remapPoint(pts.first().x, pts.first().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val end = AnnotationGeometry.remapPoint(pts.last().x, pts.last().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        strokePaint.color = stroke.colorArgb
        strokePaint.strokeWidth = effectiveWidth
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(start.first, start.second, end.first, end.second, strokePaint)
    }

    private fun drawArrow(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        dstW: Int,
        dstH: Int
    ) {
        val start = AnnotationGeometry.remapPoint(pts.first().x, pts.first().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val end = AnnotationGeometry.remapPoint(pts.last().x, pts.last().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        strokePaint.color = stroke.colorArgb
        strokePaint.strokeWidth = effectiveWidth
        strokePaint.strokeCap = Paint.Cap.ROUND

        val head = AnnotationGeometry.computeArrowHead(
            start.first, start.second, end.first, end.second, effectiveWidth
        )
        if (head == null) {
            canvas.drawLine(start.first, start.second, end.first, end.second, strokePaint)
            return
        }
        // Shorten shaft slightly into triangle base so rounded cap doesn't poke past the crisp tip
        val baseMidX = (head.leftX + head.rightX) * 0.5f
        val baseMidY = (head.leftY + head.rightY) * 0.5f
        canvas.drawLine(start.first, start.second, baseMidX, baseMidY, strokePaint)

        arrowFillPaint.color = stroke.colorArgb
        arrowPath.reset()
        arrowPath.moveTo(end.first, end.second)
        arrowPath.lineTo(head.leftX, head.leftY)
        arrowPath.lineTo(head.rightX, head.rightY)
        arrowPath.close()
        canvas.drawPath(arrowPath, arrowFillPaint)
    }

    private fun drawRectangle(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        dstW: Int,
        dstH: Int
    ) {
        val s = AnnotationGeometry.remapPoint(pts.first().x, pts.first().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val e = AnnotationGeometry.remapPoint(pts.last().x, pts.last().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val b = AnnotationGeometry.normalizeBounds(s.first, s.second, e.first, e.second)
        rect.set(b.left, b.top, b.right, b.bottom)
        strokePaint.color = stroke.colorArgb
        strokePaint.strokeWidth = effectiveWidth
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        val corner = minOf(rect.width(), rect.height()) * 0.08f
        if (corner >= 2f) {
            canvas.drawRoundRect(rect, minOf(corner, 16f), minOf(corner, 16f), strokePaint)
        } else {
            canvas.drawRect(rect, strokePaint)
        }
    }

    private fun drawOval(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        dstW: Int,
        dstH: Int
    ) {
        val s = AnnotationGeometry.remapPoint(pts.first().x, pts.first().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val e = AnnotationGeometry.remapPoint(pts.last().x, pts.last().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val b = AnnotationGeometry.normalizeBounds(s.first, s.second, e.first, e.second)
        rect.set(b.left, b.top, b.right, b.bottom)
        strokePaint.color = stroke.colorArgb
        strokePaint.strokeWidth = effectiveWidth
        canvas.drawOval(rect, strokePaint)
    }

    private fun buildSmoothPath(
        pts: List<StrokePoint>,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int
    ) {
        path.reset()
        val first = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, srcW, srcH, dstW, dstH)
        path.moveTo(first.first, first.second)
        if (pts.size == 2) {
            val second = AnnotationGeometry.remapPoint(pts[1].x, pts[1].y, srcW, srcH, dstW, dstH)
            path.lineTo(second.first, second.second)
            return
        }
        var prevX = first.first
        var prevY = first.second
        for (i in 1 until pts.size) {
            val cur = AnnotationGeometry.remapPoint(pts[i].x, pts[i].y, srcW, srcH, dstW, dstH)
            val midX = (prevX + cur.first) * 0.5f
            val midY = (prevY + cur.second) * 0.5f
            path.quadTo(prevX, prevY, midX, midY)
            prevX = cur.first
            prevY = cur.second
        }
        path.lineTo(prevX, prevY)
    }

    companion object {
        private const val MAX_EXPORT_DIM = 4096

        /**
         * Renders an immutable stroke snapshot onto a brand-new transparent ARGB_8888 Bitmap.
         * Safe to invoke from a background dispatcher.
         */
        fun renderTransparentBitmap(
            strokes: List<AnnotationStroke>,
            width: Int,
            height: Int
        ): Bitmap {
            val safeW = width.coerceIn(1, MAX_EXPORT_DIM)
            val safeH = height.coerceIn(1, MAX_EXPORT_DIM)
            val bitmap = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            AnnotationRenderer().drawAll(canvas, strokes, safeW, safeH)
            return bitmap
        }

        /**
         * Composites [strokes] cleanly over [background] into a new ARGB_8888 Bitmap without mutating [background].
         * Renders strokes onto a transparent layer first so ERASER strokes never punch holes through [background]!
         */
        fun compositeOverBackground(
            background: Bitmap,
            strokes: List<AnnotationStroke>
        ): Bitmap {
            val dstW = background.width.coerceIn(1, MAX_EXPORT_DIM)
            val dstH = background.height.coerceIn(1, MAX_EXPORT_DIM)
            val composite = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
            val compositeCanvas = Canvas(composite)
            val srcRect = android.graphics.Rect(0, 0, background.width, background.height)
            val dstRect = android.graphics.Rect(0, 0, dstW, dstH)
            compositeCanvas.drawBitmap(background, srcRect, dstRect, null)

            if (strokes.isNotEmpty()) {
                val inkLayer = renderTransparentBitmap(strokes, dstW, dstH)
                try {
                    compositeCanvas.drawBitmap(inkLayer, 0f, 0f, null)
                } finally {
                    inkLayer.recycle()
                }
            }
            return composite
        }
    }
}
