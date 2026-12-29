package ai.skydive.agent.overlay.annotation

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.hypot
import kotlin.random.Random

/**
 * High-craft digital sketching renderer featuring:
 * - Fountain pen calligraphy (velocity + stylus pressure thick/thin modulation)
 * - Ballpoint pen (crisp, uniform low-latency quadratic Bezier ink)
 * - Realistic graphite pencil (reusable 64x64 tileable paper-tooth BitmapShader)
 * - Non-doubling chisel-tip highlighter with adjustable opacity
 * - True PorterDuff.Mode.CLEAR pixel eraser
 * - Shapes: Line, Arrow, Rectangle, Circle, Triangle, Star
 * - Animated dashed Lasso selection loop + resize handle bounds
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

    private val selectionFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x1A38BDF8
    }

    private val selectionDashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF38BDF8.toInt()
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(14f, 9f), 0f)
    }

    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private val handleRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF2563EB.toInt()
        strokeWidth = 3f
    }

    private val path = Path()
    private val shapePath = Path()
    private val rect = RectF()
    private val colorFilterCache = LinkedHashMap<Int, PorterDuffColorFilter>()
    private var grainBitmap: Bitmap? = null
    private var grainShader: BitmapShader? = null

    init {
        ensurePencilGrainShader()
    }

    private fun ensurePencilGrainShader() {
        if (grainShader != null && grainBitmap?.isRecycled == false) return
        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val rng = Random(42_1337)
        val pixels = IntArray(size * size)
        // Subtle anisotropic paper-tooth grain (deterministic so PNG exports match live canvas!)
        for (y in 0 until size) {
            val rowBias = if (y % 3 == 0) -18 else 10
            for (x in 0 until size) {
                val n = rng.nextInt(100, 256) + rowBias + if ((x + y) % 5 == 0) -25 else 0
                val alpha = n.coerceIn(72, 255)
                pixels[y * size + x] = (alpha shl 24) or 0x00FFFFFF
            }
        }
        bmp.setPixels(pixels, 0, size, 0, 0, size, size)
        grainBitmap = bmp
        grainShader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        pencilGrainPaint.shader = grainShader
    }

    fun release() {
        pencilGrainPaint.shader = null
        pencilGrainPaint.colorFilter = null
        grainShader = null
        val old = grainBitmap
        grainBitmap = null
        if (old != null && !old.isRecycled) old.recycle()
        colorFilterCache.clear()
    }

    fun drawAll(
        canvas: Canvas,
        strokes: List<AnnotationStroke>,
        dstWidth: Int,
        dstHeight: Int,
        excludeIds: Set<Long> = emptySet()
    ) {
        for (i in strokes.indices) {
            val s = strokes[i]
            if (excludeIds.isNotEmpty() && s.id in excludeIds) continue
            drawStroke(canvas, s, dstWidth, dstHeight)
        }
    }

    fun drawStroke(canvas: Canvas, stroke: AnnotationStroke, dstWidth: Int, dstHeight: Int) {
        val pts = stroke.points
        if (pts.isEmpty()) return
        val baseW = AnnotationGeometry.remapStrokeWidth(
            stroke.strokeWidthPx, stroke.sourceWidth, stroke.sourceHeight, dstWidth, dstHeight
        ) * stroke.tool.widthMultiplier()
        val effectiveAlpha = stroke.opacity.coerceIn(0.05f, 1f)

        when (stroke.tool) {
            AnnotationTool.ERASER -> drawEraserPath(canvas, stroke, pts, baseW, dstWidth, dstHeight)
            AnnotationTool.FOUNTAIN_PEN -> drawFountainPen(canvas, stroke, pts, baseW, effectiveAlpha, dstWidth, dstHeight)
            AnnotationTool.BALLPOINT_PEN -> drawBallpointPen(canvas, stroke, pts, baseW, effectiveAlpha, dstWidth, dstHeight)
            AnnotationTool.PENCIL -> drawPencil(canvas, stroke, pts, baseW, effectiveAlpha, dstWidth, dstHeight)
            AnnotationTool.HIGHLIGHTER -> drawHighlighter(canvas, stroke, pts, baseW, effectiveAlpha, dstWidth, dstHeight)
            AnnotationTool.LASSO -> drawLassoLoop(canvas, stroke, pts, dstWidth, dstHeight)
            AnnotationTool.LINE -> drawLine(canvas, stroke, pts, baseW, effectiveAlpha, dstWidth, dstHeight)
            AnnotationTool.ARROW -> drawArrow(canvas, stroke, pts, baseW, effectiveAlpha, dstWidth, dstHeight)
            AnnotationTool.RECTANGLE -> drawRectangle(canvas, stroke, pts, baseW, effectiveAlpha, dstWidth, dstHeight)
            AnnotationTool.CIRCLE -> drawOval(canvas, stroke, pts, baseW, effectiveAlpha, dstWidth, dstHeight)
            AnnotationTool.TRIANGLE -> drawTriangle(canvas, stroke, pts, baseW, effectiveAlpha, dstWidth, dstHeight)
            AnnotationTool.STAR -> drawStar(canvas, stroke, pts, baseW, effectiveAlpha, dstWidth, dstHeight)
        }
    }

    fun drawSelectionOverlay(canvas: Canvas, bounds: AnnotationGeometry.Bounds, handleRadiusPx: Float, dashPhasePx: Float) {
        rect.set(bounds.left, bounds.top, bounds.right, bounds.bottom)
        canvas.drawRoundRect(rect, 10f, 10f, selectionFillPaint)
        selectionDashPaint.pathEffect = DashPathEffect(floatArrayOf(14f, 9f), dashPhasePx)
        canvas.drawRoundRect(rect, 10f, 10f, selectionDashPaint)

        val corners = arrayOf(
            bounds.left to bounds.top,
            bounds.right to bounds.top,
            bounds.left to bounds.bottom,
            bounds.right to bounds.bottom
        )
        for ((cx, cy) in corners) {
            canvas.drawCircle(cx, cy, handleRadiusPx, handleFillPaint)
            canvas.drawCircle(cx, cy, handleRadiusPx, handleRimPaint)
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

    private fun drawHighlighter(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        opacity: Float,
        dstW: Int,
        dstH: Int
    ) {
        strokePaint.color = AnnotationPalette.applyAlpha(stroke.colorArgb, opacity)
        strokePaint.strokeWidth = effectiveWidth
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeJoin = Paint.Join.ROUND
        if (pts.size == 1) {
            val (x, y) = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            val half = effectiveWidth * 0.45f
            canvas.drawLine(x - half, y, x + half, y, strokePaint)
        } else {
            buildSmoothPath(pts, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            canvas.drawPath(path, strokePaint)
        }
        strokePaint.strokeCap = Paint.Cap.ROUND
    }

    private fun drawFountainPen(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        opacity: Float,
        dstW: Int,
        dstH: Int
    ) {
        val inkColor = AnnotationPalette.applyAlpha(stroke.colorArgb, opacity)
        if (pts.size == 1) {
            val (x, y) = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            val r = (effectiveWidth * pts[0].pressure.coerceIn(0.4f, 1.6f) * 0.5f).coerceAtLeast(1f)
            dotFillPaint.color = inkColor
            canvas.drawCircle(x, y, r, dotFillPaint)
            return
        }
        strokePaint.color = inkColor
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND

        var prev = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        var prevT = pts[0].timestampMs
        var smoothedW = effectiveWidth * if (pts[0].isStylus) pts[0].pressure.coerceIn(0.4f, 1.5f) else 0.9f

        for (i in 1 until pts.size) {
            val p = pts[i]
            val cur = AnnotationGeometry.remapPoint(p.x, p.y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            val dist = hypot((cur.first - prev.first).toDouble(), (cur.second - prev.second).toDouble()).toFloat()
            val dt = (p.timestampMs - prevT).coerceAtLeast(1L).toFloat()
            val vel = if (p.timestampMs > 0L && prevT > 0L) dist / dt else 0.6f
            val targetW = AnnotationGeometry.computeFountainWidth(
                effectiveWidth,
                (pts[i - 1].pressure + p.pressure) * 0.5f,
                vel,
                isStylus = p.isStylus
            )
            // Taper end tips gracefully on fast release
            val endTaper = if (pts.size >= 6 && i == pts.lastIndex) 0.55f else 1.0f
            smoothedW = smoothedW * 0.58f + targetW * 0.42f
            strokePaint.strokeWidth = (smoothedW * endTaper).coerceAtLeast(0.8f)
            canvas.drawLine(prev.first, prev.second, cur.first, cur.second, strokePaint)
            prev = cur
            prevT = p.timestampMs
        }
    }

    private fun drawBallpointPen(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        opacity: Float,
        dstW: Int,
        dstH: Int
    ) {
        val inkColor = AnnotationPalette.applyAlpha(stroke.colorArgb, opacity)
        if (pts.size == 1) {
            val (x, y) = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            dotFillPaint.color = inkColor
            canvas.drawCircle(x, y, (effectiveWidth * 0.5f).coerceAtLeast(1f), dotFillPaint)
            return
        }
        val hasStylus = pts.any { it.isStylus }
        if (hasStylus) {
            strokePaint.color = inkColor
            strokePaint.strokeCap = Paint.Cap.ROUND
            strokePaint.strokeJoin = Paint.Join.ROUND
            var prev = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            for (i in 1 until pts.size) {
                val cur = AnnotationGeometry.remapPoint(pts[i].x, pts[i].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
                val p = ((pts[i - 1].pressure + pts[i].pressure) * 0.5f).coerceIn(0.65f, 1.35f)
                strokePaint.strokeWidth = (effectiveWidth * p).coerceAtLeast(0.9f)
                canvas.drawLine(prev.first, prev.second, cur.first, cur.second, strokePaint)
                prev = cur
            }
            return
        }
        buildSmoothPath(pts, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        strokePaint.color = inkColor
        strokePaint.strokeWidth = effectiveWidth
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(path, strokePaint)
    }

    private fun drawPencil(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        opacity: Float,
        dstW: Int,
        dstH: Int
    ) {
        ensurePencilGrainShader()
        val mainColor = AnnotationPalette.applyAlpha(stroke.colorArgb, opacity * 0.85f)
        val filter = colorFilterCache.getOrPut(mainColor) {
            if (colorFilterCache.size > 24) colorFilterCache.clear()
            PorterDuffColorFilter(mainColor, PorterDuff.Mode.SRC_IN)
        }
        pencilGrainPaint.colorFilter = filter
        pencilGrainPaint.color = mainColor

        if (pts.size == 1) {
            val (x, y) = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            pencilGrainPaint.style = Paint.Style.FILL
            canvas.drawCircle(x, y, (effectiveWidth * 0.55f).coerceAtLeast(1f), pencilGrainPaint)
            pencilGrainPaint.style = Paint.Style.STROKE
            return
        }

        val hasStylus = pts.any { it.isStylus }
        if (hasStylus) {
            var prev = AnnotationGeometry.remapPoint(pts[0].x, pts[0].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
            for (i in 1 until pts.size) {
                val cur = AnnotationGeometry.remapPoint(pts[i].x, pts[i].y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
                val pressure = ((pts[i - 1].pressure + pts[i].pressure) * 0.5f).coerceIn(0.35f, 1.5f)
                val tiltSpread = 1f + (pts[i].tiltRad.coerceIn(0f, 1.1f) * 0.65f)
                pencilGrainPaint.strokeWidth = (effectiveWidth * pressure * tiltSpread).coerceAtLeast(1f)
                canvas.drawLine(prev.first, prev.second, cur.first, cur.second, pencilGrainPaint)
                prev = cur
            }
            return
        }

        buildSmoothPath(pts, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        // Soft wide tooth grain pass + crisp textured graphite core
        pencilGrainPaint.strokeWidth = effectiveWidth * 1.45f
        canvas.drawPath(path, pencilGrainPaint)
        strokePaint.color = AnnotationPalette.applyAlpha(stroke.colorArgb, opacity * 0.34f)
        strokePaint.strokeWidth = (effectiveWidth * 0.62f).coerceAtLeast(0.8f)
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(path, strokePaint)
    }

    private fun drawLassoLoop(canvas: Canvas, stroke: AnnotationStroke, pts: List<StrokePoint>, dstW: Int, dstH: Int) {
        if (pts.size < 2) return
        buildSmoothPath(pts, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        selectionDashPaint.pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
        canvas.drawPath(path, selectionFillPaint)
        canvas.drawPath(path, selectionDashPaint)
    }

    private fun drawLine(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        opacity: Float,
        dstW: Int,
        dstH: Int
    ) {
        val start = AnnotationGeometry.remapPoint(pts.first().x, pts.first().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val end = AnnotationGeometry.remapPoint(pts.last().x, pts.last().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        strokePaint.color = AnnotationPalette.applyAlpha(stroke.colorArgb, opacity)
        strokePaint.strokeWidth = effectiveWidth
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(start.first, start.second, end.first, end.second, strokePaint)
    }

    private fun drawArrow(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        opacity: Float,
        dstW: Int,
        dstH: Int
    ) {
        val color = AnnotationPalette.applyAlpha(stroke.colorArgb, opacity)
        val start = AnnotationGeometry.remapPoint(pts.first().x, pts.first().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val end = AnnotationGeometry.remapPoint(pts.last().x, pts.last().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        strokePaint.color = color
        strokePaint.strokeWidth = effectiveWidth
        strokePaint.strokeCap = Paint.Cap.ROUND

        val head = AnnotationGeometry.computeArrowHead(start.first, start.second, end.first, end.second, effectiveWidth)
        if (head == null) {
            canvas.drawLine(start.first, start.second, end.first, end.second, strokePaint)
            return
        }
        val baseMidX = (head.leftX + head.rightX) * 0.5f
        val baseMidY = (head.leftY + head.rightY) * 0.5f
        canvas.drawLine(start.first, start.second, baseMidX, baseMidY, strokePaint)

        arrowFillPaint.color = color
        shapePath.reset()
        shapePath.moveTo(end.first, end.second)
        shapePath.lineTo(head.leftX, head.leftY)
        shapePath.lineTo(head.rightX, head.rightY)
        shapePath.close()
        canvas.drawPath(shapePath, arrowFillPaint)
    }

    private fun drawRectangle(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        opacity: Float,
        dstW: Int,
        dstH: Int
    ) {
        val s = AnnotationGeometry.remapPoint(pts.first().x, pts.first().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val e = AnnotationGeometry.remapPoint(pts.last().x, pts.last().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val b = AnnotationGeometry.normalizeBounds(s.first, s.second, e.first, e.second)
        rect.set(b.left, b.top, b.right, b.bottom)
        strokePaint.color = AnnotationPalette.applyAlpha(stroke.colorArgb, opacity)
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
        opacity: Float,
        dstW: Int,
        dstH: Int
    ) {
        val s = AnnotationGeometry.remapPoint(pts.first().x, pts.first().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val e = AnnotationGeometry.remapPoint(pts.last().x, pts.last().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val b = AnnotationGeometry.normalizeBounds(s.first, s.second, e.first, e.second)
        rect.set(b.left, b.top, b.right, b.bottom)
        strokePaint.color = AnnotationPalette.applyAlpha(stroke.colorArgb, opacity)
        strokePaint.strokeWidth = effectiveWidth
        canvas.drawOval(rect, strokePaint)
    }

    private fun drawTriangle(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        opacity: Float,
        dstW: Int,
        dstH: Int
    ) {
        val s = AnnotationGeometry.remapPoint(pts.first().x, pts.first().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val e = AnnotationGeometry.remapPoint(pts.last().x, pts.last().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val verts = AnnotationGeometry.computeTrianglePoints(AnnotationGeometry.normalizeBounds(s.first, s.second, e.first, e.second))
        shapePath.reset()
        shapePath.moveTo(verts[0].first, verts[0].second)
        shapePath.lineTo(verts[1].first, verts[1].second)
        shapePath.lineTo(verts[2].first, verts[2].second)
        shapePath.close()
        strokePaint.color = AnnotationPalette.applyAlpha(stroke.colorArgb, opacity)
        strokePaint.strokeWidth = effectiveWidth
        strokePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(shapePath, strokePaint)
    }

    private fun drawStar(
        canvas: Canvas,
        stroke: AnnotationStroke,
        pts: List<StrokePoint>,
        effectiveWidth: Float,
        opacity: Float,
        dstW: Int,
        dstH: Int
    ) {
        val s = AnnotationGeometry.remapPoint(pts.first().x, pts.first().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val e = AnnotationGeometry.remapPoint(pts.last().x, pts.last().y, stroke.sourceWidth, stroke.sourceHeight, dstW, dstH)
        val verts = AnnotationGeometry.computeStarPoints(AnnotationGeometry.normalizeBounds(s.first, s.second, e.first, e.second))
        shapePath.reset()
        shapePath.moveTo(verts[0].first, verts[0].second)
        for (i in 1 until verts.size) {
            shapePath.lineTo(verts[i].first, verts[i].second)
        }
        shapePath.close()
        strokePaint.color = AnnotationPalette.applyAlpha(stroke.colorArgb, opacity)
        strokePaint.strokeWidth = effectiveWidth
        strokePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(shapePath, strokePaint)
    }

    private fun buildSmoothPath(pts: List<StrokePoint>, srcW: Int, srcH: Int, dstW: Int, dstH: Int) {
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
            val renderer = AnnotationRenderer()
            try {
                renderer.drawAll(canvas, strokes, safeW, safeH)
            } finally {
                renderer.release()
            }
            return bitmap
        }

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
