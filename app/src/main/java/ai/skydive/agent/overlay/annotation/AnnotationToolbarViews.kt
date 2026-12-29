package ai.skydive.agent.overlay.annotation

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * Goodnotes / Samsung Notes-inspired dark frosted capsule styling tokens.
 */
internal object StudioGlass {
    val CAPSULE_BG = 0xED171A21.toInt()
    val SUB_CAPSULE_BG = 0xE61C2029.toInt()
    val POPOVER_BG = 0xF5191D26.toInt()
    val HAIRLINE = 0x2EFFFFFF
    val DIVIDER = 0x24FFFFFF
    val ACTIVE_BG = 0x3338BDF8
    val ACTIVE_BORDER = 0xCC38BDF8.toInt()
    val ACCENT = 0xFF38BDF8.toInt()
    val ACCENT_GREEN = 0xFF34D399.toInt()
    val ACCENT_AMBER = 0xFFFBBF24.toInt()
    val ACCENT_CORAL = 0xFFFB7185.toInt()
    val TEXT_PRIMARY = 0xFFF1F5F9.toInt()
    val TEXT_MUTED = 0xFF94A3B8.toInt()

    fun capsule(bg: Int, radiusDp: Float, dp: (Float) -> Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp)
            setColor(bg)
            setStroke(dp(0.9f).toInt().coerceAtLeast(1), HAIRLINE)
        }

    fun activeIconPill(active: Boolean, activeTint: Int = ACCENT, dp: (Float) -> Float, radiusDp: Float = 999f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp)
            setColor(if (active) (0x33000000 or (activeTint and 0x00FFFFFF)) else Color.TRANSPARENT)
            if (active) setStroke(dp(1.1f).toInt().coerceAtLeast(1), (0xB8000000.toInt() or (activeTint and 0x00FFFFFF)))
        }

    fun chip(active: Boolean, dp: (Float) -> Float, radiusDp: Float = 999f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp)
            setColor(if (active) ACTIVE_BG else 0x16FFFFFF)
            setStroke(dp(if (active) 1.0f else 0.6f).toInt().coerceAtLeast(1), if (active) ACTIVE_BORDER else 0x22FFFFFF)
        }
}

/**
 * Minimal 44dp floating frosted pencil button shown when the toolbar is collapsed.
 * Keeps drawing functionality live even while collapsed!
 */
@SuppressLint("ViewConstructor")
internal class FloatingPencilButton(context: Context) : View(context) {

    var drawModeActive: Boolean = true
        set(value) { if (field != value) { field = value; invalidate() } }

    var hasAnnotations: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    var activeInkColor: Int = StudioGlass.ACCENT
        set(value) { if (field != value) { field = value; invalidate() } }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val penPath = Path()

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val r = (minOf(width, height) * 0.5f) - dp(3f)

        bgPaint.color = StudioGlass.CAPSULE_BG
        canvas.drawCircle(cx, cy, r, bgPaint)

        rimPaint.color = if (drawModeActive) StudioGlass.ACCENT else 0x55FFFFFF
        rimPaint.strokeWidth = dp(if (drawModeActive) 1.6f else 1.0f)
        canvas.drawCircle(cx, cy, r, rimPaint)

        // Minimal angled pencil glyph
        val s = r * 0.42f
        glyphPaint.strokeWidth = dp(1.75f)
        glyphPaint.color = if (drawModeActive) StudioGlass.TEXT_PRIMARY else StudioGlass.TEXT_MUTED
        penPath.reset()
        penPath.moveTo(cx - s * 0.72f, cy + s * 0.76f)
        penPath.lineTo(cx - s * 0.52f, cy + s * 0.14f)
        penPath.lineTo(cx + s * 0.50f, cy - s * 0.86f)
        penPath.lineTo(cx + s * 0.90f, cy - s * 0.46f)
        penPath.lineTo(cx - s * 0.12f, cy + s * 0.54f)
        penPath.close()
        canvas.drawPath(penPath, glyphPaint)

        // Subtle ink tip color dot
        dotPaint.color = if (drawModeActive) activeInkColor else StudioGlass.ACCENT_AMBER
        if (drawModeActive || hasAnnotations) {
            val dx = cx + r * 0.62f
            val dy = cy - r * 0.62f
            canvas.drawCircle(dx, dy, dp(3.6f), dotPaint)
            rimPaint.color = StudioGlass.CAPSULE_BG
            rimPaint.strokeWidth = dp(1.1f)
            canvas.drawCircle(dx, dy, dp(3.6f), rimPaint)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/**
 * Crisp custom-drawn studio vector icons matching Goodnotes / Samsung Notes minimalist linework.
 */
@SuppressLint("ViewConstructor")
internal class StudioIconView(
    context: Context,
    private val icon: StudioIcon
) : View(context) {

    enum class StudioIcon {
        GRIP, UNDO, REDO, HAND, FOUNTAIN, BALLPOINT, PENCIL, HIGHLIGHTER,
        ERASER, LASSO, SHAPES, MORE, COLLAPSE, SLIDERS,
        LINE, ARROW, RECT, CIRCLE, TRIANGLE, STAR,
        SHOT, PNG, EYE, CLEAR, CLOSE, DUP, DELETE, RESET_ZOOM
    }

    var tintColor: Int = StudioGlass.TEXT_PRIMARY
        set(value) { if (field != value) { field = value; invalidate() } }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val rect = RectF()
    private val dashEffect = DashPathEffect(floatArrayOf(5f, 4f), 0f)

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val r = minOf(width, height) * 0.30f
        stroke.color = tintColor
        stroke.strokeWidth = dp(1.55f)
        stroke.pathEffect = null
        fill.color = tintColor

        when (icon) {
            StudioIcon.GRIP -> {
                val dotR = dp(1.25f)
                for (row in -1..1) {
                    canvas.drawCircle(cx - dp(2.4f), cy + row * dp(4.0f), dotR, fill)
                    canvas.drawCircle(cx + dp(2.4f), cy + row * dp(4.0f), dotR, fill)
                }
            }
            StudioIcon.UNDO -> {
                rect.set(cx - r * 0.2f, cy - r * 0.25f, cx + r * 0.85f, cy + r * 0.78f)
                canvas.drawArc(rect, 270f, 180f, false, stroke)
                canvas.drawLine(cx + r * 0.32f, cy - r * 0.25f, cx - r * 0.78f, cy - r * 0.25f, stroke)
                canvas.drawLine(cx - r * 0.78f, cy - r * 0.25f, cx - r * 0.35f, cy - r * 0.68f, stroke)
                canvas.drawLine(cx - r * 0.78f, cy - r * 0.25f, cx - r * 0.35f, cy + r * 0.18f, stroke)
            }
            StudioIcon.REDO -> {
                rect.set(cx - r * 0.85f, cy - r * 0.25f, cx + r * 0.2f, cy + r * 0.78f)
                canvas.drawArc(rect, 270f, -180f, false, stroke)
                canvas.drawLine(cx - r * 0.32f, cy - r * 0.25f, cx + r * 0.78f, cy - r * 0.25f, stroke)
                canvas.drawLine(cx + r * 0.78f, cy - r * 0.25f, cx + r * 0.35f, cy - r * 0.68f, stroke)
                canvas.drawLine(cx + r * 0.78f, cy - r * 0.25f, cx + r * 0.35f, cy + r * 0.18f, stroke)
            }
            StudioIcon.HAND -> {
                // Clean open-palm / pointer symbol for Tap-Thru mode
                canvas.drawLine(cx - r * 0.45f, cy + r * 0.2f, cx - r * 0.45f, cy - r * 0.45f, stroke)
                canvas.drawLine(cx - r * 0.12f, cy + r * 0.05f, cx - r * 0.12f, cy - r * 0.82f, stroke)
                canvas.drawLine(cx + r * 0.22f, cy + r * 0.1f, cx + r * 0.22f, cy - r * 0.68f, stroke)
                canvas.drawLine(cx + r * 0.55f, cy + r * 0.25f, cx + r * 0.55f, cy - r * 0.35f, stroke)
                rect.set(cx - r * 0.55f, cy + r * 0.05f, cx + r * 0.6f, cy + r * 0.85f)
                canvas.drawArc(rect, 0f, 180f, false, stroke)
            }
            StudioIcon.FOUNTAIN -> {
                // Iconic split fountain pen nib
                path.reset()
                path.moveTo(cx, cy - r * 0.92f)
                path.lineTo(cx + r * 0.62f, cy + r * 0.18f)
                path.lineTo(cx + r * 0.38f, cy + r * 0.82f)
                path.lineTo(cx - r * 0.38f, cy + r * 0.82f)
                path.lineTo(cx - r * 0.62f, cy + r * 0.18f)
                path.close()
                canvas.drawPath(path, stroke)
                canvas.drawLine(cx, cy - r * 0.90f, cx, cy + r * 0.18f, stroke)
                canvas.drawCircle(cx, cy + r * 0.22f, dp(1.4f), fill)
            }
            StudioIcon.BALLPOINT -> {
                // Crisp angled ballpoint pen
                path.reset()
                path.moveTo(cx - r * 0.80f, cy + r * 0.82f)
                path.lineTo(cx - r * 0.60f, cy + r * 0.20f)
                path.lineTo(cx + r * 0.48f, cy - r * 0.88f)
                path.lineTo(cx + r * 0.88f, cy - r * 0.48f)
                path.lineTo(cx - r * 0.20f, cy + r * 0.60f)
                path.close()
                canvas.drawPath(path, stroke)
                canvas.drawLine(cx + r * 0.22f, cy - r * 0.62f, cx + r * 0.62f, cy - r * 0.22f, stroke)
            }
            StudioIcon.PENCIL -> {
                // Fine sharpened graphite pencil with tip hatching
                path.reset()
                path.moveTo(cx - r * 0.82f, cy + r * 0.82f)
                path.lineTo(cx - r * 0.56f, cy + r * 0.14f)
                path.lineTo(cx + r * 0.44f, cy - r * 0.86f)
                path.lineTo(cx + r * 0.86f, cy - r * 0.44f)
                path.lineTo(cx - r * 0.14f, cy + r * 0.56f)
                path.close()
                canvas.drawPath(path, stroke)
                canvas.drawLine(cx - r * 0.56f, cy + r * 0.14f, cx - r * 0.14f, cy + r * 0.56f, stroke)
                canvas.drawLine(cx - r * 0.68f, cy + r * 0.48f, cx - r * 0.48f, cy + r * 0.68f, stroke)
            }
            StudioIcon.HIGHLIGHTER -> {
                // Chisel-tip marker + translucent highlight bar
                path.reset()
                path.moveTo(cx - r * 0.56f, cy + r * 0.34f)
                path.lineTo(cx + r * 0.36f, cy - r * 0.82f)
                path.lineTo(cx + r * 0.88f, cy - r * 0.30f)
                path.lineTo(cx - r * 0.04f, cy + r * 0.80f)
                path.close()
                canvas.drawPath(path, stroke)
                stroke.strokeWidth = dp(2.8f)
                stroke.color = AnnotationPalette.applyAlpha(tintColor, 0.45f)
                canvas.drawLine(cx - r * 0.88f, cy + r * 0.88f, cx + r * 0.72f, cy + r * 0.88f, stroke)
            }
            StudioIcon.ERASER -> {
                path.reset()
                path.moveTo(cx - r * 0.76f, cy + r * 0.16f)
                path.lineTo(cx + r * 0.18f, cy - r * 0.78f)
                path.lineTo(cx + r * 0.88f, cy - r * 0.08f)
                path.lineTo(cx + r * 0.06f, cy + r * 0.74f)
                path.lineTo(cx - r * 0.48f, cy + r * 0.74f)
                path.close()
                canvas.drawPath(path, stroke)
                canvas.drawLine(cx - r * 0.25f, cy - r * 0.30f, cx + r * 0.44f, cy + r * 0.38f, stroke)
            }
            StudioIcon.LASSO -> {
                stroke.pathEffect = dashEffect
                rect.set(cx - r * 0.82f, cy - r * 0.68f, cx + r * 0.82f, cy + r * 0.48f)
                canvas.drawOval(rect, stroke)
                stroke.pathEffect = null
                canvas.drawCircle(cx - r * 0.30f, cy + r * 0.56f, dp(2.2f), stroke)
                canvas.drawLine(cx - r * 0.30f, cy + r * 0.76f, cx - r * 0.30f, cy + r * 0.94f, stroke)
            }
            StudioIcon.SHAPES -> {
                rect.set(cx - r * 0.80f, cy - r * 0.76f, cx + r * 0.10f, cy + r * 0.14f)
                canvas.drawRect(rect, stroke)
                canvas.drawCircle(cx + r * 0.26f, cy + r * 0.26f, r * 0.52f, stroke)
            }
            StudioIcon.MORE -> {
                val dot = dp(1.8f)
                canvas.drawCircle(cx - dp(5.5f), cy, dot, fill)
                canvas.drawCircle(cx, cy, dot, fill)
                canvas.drawCircle(cx + dp(5.5f), cy, dot, fill)
            }
            StudioIcon.COLLAPSE -> {
                canvas.drawLine(cx - r * 0.58f, cy + r * 0.22f, cx, cy - r * 0.32f, stroke)
                canvas.drawLine(cx, cy - r * 0.32f, cx + r * 0.58f, cy + r * 0.22f, stroke)
            }
            StudioIcon.SLIDERS -> {
                val rows = floatArrayOf(-0.48f, 0f, 0.48f)
                val knobs = floatArrayOf(-0.25f, 0.35f, -0.10f)
                rows.forEachIndexed { idx, ry ->
                    val y = cy + r * ry
                    canvas.drawLine(cx - r * 0.82f, y, cx + r * 0.82f, y, stroke)
                    canvas.drawCircle(cx + r * knobs[idx], y, dp(2.1f), fill)
                }
            }
            StudioIcon.LINE -> canvas.drawLine(cx - r * 0.78f, cy + r * 0.72f, cx + r * 0.78f, cy - r * 0.72f, stroke)
            StudioIcon.ARROW -> {
                val sx = cx - r * 0.78f; val sy = cy + r * 0.70f
                val ex = cx + r * 0.78f; val ey = cy - r * 0.70f
                canvas.drawLine(sx, sy, ex, ey, stroke)
                val head = AnnotationGeometry.computeArrowHead(sx, sy, ex, ey, dp(1.6f))
                if (head != null) {
                    canvas.drawLine(ex, ey, head.leftX, head.leftY, stroke)
                    canvas.drawLine(ex, ey, head.rightX, head.rightY, stroke)
                }
            }
            StudioIcon.RECT -> {
                rect.set(cx - r * 0.78f, cy - r * 0.58f, cx + r * 0.78f, cy + r * 0.58f)
                canvas.drawRoundRect(rect, dp(2f), dp(2f), stroke)
            }
            StudioIcon.CIRCLE -> {
                rect.set(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.72f)
                canvas.drawOval(rect, stroke)
            }
            StudioIcon.TRIANGLE -> {
                path.reset()
                path.moveTo(cx, cy - r * 0.74f)
                path.lineTo(cx + r * 0.80f, cy + r * 0.64f)
                path.lineTo(cx - r * 0.80f, cy + r * 0.64f)
                path.close()
                canvas.drawPath(path, stroke)
            }
            StudioIcon.STAR -> {
                val verts = AnnotationGeometry.computeStarPoints(
                    AnnotationGeometry.Bounds(cx - r * 0.82f, cy - r * 0.82f, cx + r * 0.82f, cy + r * 0.82f)
                )
                path.reset()
                path.moveTo(verts[0].first, verts[0].second)
                for (i in 1 until verts.size) path.lineTo(verts[i].first, verts[i].second)
                path.close()
                canvas.drawPath(path, stroke)
            }
            StudioIcon.SHOT -> {
                rect.set(cx - r * 0.82f, cy - r * 0.52f, cx + r * 0.82f, cy + r * 0.68f)
                canvas.drawRoundRect(rect, dp(2.4f), dp(2.4f), stroke)
                canvas.drawCircle(cx, cy + r * 0.08f, r * 0.30f, stroke)
                canvas.drawLine(cx - r * 0.25f, cy - r * 0.52f, cx - r * 0.14f, cy - r * 0.78f, stroke)
                canvas.drawLine(cx + r * 0.25f, cy - r * 0.52f, cx + r * 0.14f, cy - r * 0.78f, stroke)
                canvas.drawLine(cx - r * 0.14f, cy - r * 0.78f, cx + r * 0.14f, cy - r * 0.78f, stroke)
            }
            StudioIcon.PNG -> {
                canvas.drawLine(cx, cy - r * 0.78f, cx, cy + r * 0.28f, stroke)
                canvas.drawLine(cx, cy + r * 0.28f, cx - r * 0.42f, cy - r * 0.14f, stroke)
                canvas.drawLine(cx, cy + r * 0.28f, cx + r * 0.42f, cy - r * 0.14f, stroke)
                canvas.drawLine(cx - r * 0.78f, cy + r * 0.78f, cx + r * 0.78f, cy + r * 0.78f, stroke)
            }
            StudioIcon.EYE -> {
                rect.set(cx - r * 0.85f, cy - r * 0.52f, cx + r * 0.85f, cy + r * 0.52f)
                canvas.drawOval(rect, stroke)
                canvas.drawCircle(cx, cy, r * 0.24f, fill)
            }
            StudioIcon.CLEAR, StudioIcon.DELETE -> {
                canvas.drawLine(cx - r * 0.72f, cy - r * 0.44f, cx + r * 0.72f, cy - r * 0.44f, stroke)
                canvas.drawLine(cx - r * 0.28f, cy - r * 0.72f, cx + r * 0.28f, cy - r * 0.72f, stroke)
                path.reset()
                path.moveTo(cx - r * 0.52f, cy - r * 0.44f)
                path.lineTo(cx - r * 0.40f, cy + r * 0.78f)
                path.lineTo(cx + r * 0.40f, cy + r * 0.78f)
                path.lineTo(cx + r * 0.52f, cy - r * 0.44f)
                canvas.drawPath(path, stroke)
            }
            StudioIcon.DUP -> {
                rect.set(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.28f, cy + r * 0.28f)
                canvas.drawRoundRect(rect, dp(2f), dp(2f), stroke)
                rect.set(cx - r * 0.28f, cy - r * 0.28f, cx + r * 0.72f, cy + r * 0.72f)
                canvas.drawRoundRect(rect, dp(2f), dp(2f), stroke)
            }
            StudioIcon.RESET_ZOOM -> {
                canvas.drawCircle(cx - r * 0.12f, cy - r * 0.12f, r * 0.56f, stroke)
                canvas.drawLine(cx + r * 0.28f, cy + r * 0.28f, cx + r * 0.78f, cy + r * 0.78f, stroke)
            }
            StudioIcon.CLOSE -> {
                canvas.drawLine(cx - r * 0.60f, cy - r * 0.60f, cx + r * 0.60f, cy + r * 0.60f, stroke)
                canvas.drawLine(cx + r * 0.60f, cy - r * 0.60f, cx - r * 0.60f, cy + r * 0.60f, stroke)
            }
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/**
 * Circular color dot with crisp active ring & rainbow wheel icon for custom colors.
 */
@SuppressLint("ViewConstructor")
internal class StudioSwatchView(
    context: Context,
    var swatchColor: Int,
    var isPickerButton: Boolean = false
) : View(context) {

    var swatchSelected: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val oval = RectF()

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val outerR = minOf(width, height) * 0.45f
        if (swatchSelected) {
            ring.color = StudioGlass.ACCENT
            ring.strokeWidth = dp(1.7f)
            canvas.drawCircle(cx, cy, outerR, ring)
        }
        val innerR = outerR - dp(3.0f)
        if (isPickerButton) {
            val segs = 12
            ring.strokeWidth = dp(2.6f)
            oval.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
            for (i in 0 until segs) {
                ring.color = AnnotationPalette.hsvToArgb(i * (360f / segs), 0.9f, 1.0f)
                canvas.drawArc(oval, i * (360f / segs), 360f / segs + 1f, false, ring)
            }
            fill.color = swatchColor
            canvas.drawCircle(cx, cy, (innerR - dp(2.8f)).coerceAtLeast(1f), fill)
        } else {
            fill.color = swatchColor
            canvas.drawCircle(cx, cy, innerR, fill)
            ring.color = 0x55FFFFFF
            ring.strokeWidth = dp(0.9f)
            canvas.drawCircle(cx, cy, innerR, ring)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/**
 * Live S-curve stroke preview showing actual thickness, color, and opacity.
 */
@SuppressLint("ViewConstructor")
internal class StrokeWavePreviewView(context: Context) : View(context) {
    var previewColor: Int = StudioGlass.ACCENT
        set(value) { field = value; invalidate() }
    var previewWidthPx: Float = 6f
        set(value) { field = value; invalidate() }
    var previewOpacity: Float = 1f
        set(value) { field = value; invalidate() }

    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val wavePath = Path()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(6f)
        wavePath.reset()
        wavePath.moveTo(pad, h * 0.65f)
        wavePath.cubicTo(w * 0.30f, h * 0.12f, w * 0.70f, h * 0.90f, w - pad, h * 0.32f)
        wavePaint.color = AnnotationPalette.applyAlpha(previewColor, previewOpacity)
        wavePaint.strokeWidth = previewWidthPx.coerceIn(dp(1.2f), dp(16f))
        canvas.drawPath(wavePath, wavePaint)
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/**
 * Horizontal thickness dash button (inspired by Samsung Notes' sleek 3-line preset pills).
 */
@SuppressLint("ViewConstructor")
internal class ThicknessDashView(
    context: Context,
    private val thicknessFraction: Float
) : View(context) {
    var dashSelected: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var lineColor: Int = StudioGlass.TEXT_PRIMARY
        set(value) { if (field != value) { field = value; invalidate() } }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    override fun onDraw(canvas: Canvas) {
        val cy = height * 0.5f
        val pad = dp(6f)
        paint.strokeWidth = dp(1.5f + thicknessFraction * 4.5f)
        paint.color = if (dashSelected) StudioGlass.ACCENT else AnnotationPalette.applyAlpha(lineColor, 0.8f)
        canvas.drawLine(pad, cy, width - pad, cy, paint)
    }
    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/**
 * Smooth hardware-friendly gradient slider used in the embedded HSV + Opacity custom color picker.
 */
@SuppressLint("ViewConstructor")
internal class ColorGradientSlider(
    context: Context,
    private val onFractionChanged: (Float) -> Unit
) : View(context) {
    var fraction: Float = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }

    private var colors: IntArray = intArrayOf(
        Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED
    )
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barRect = RectF()
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x44FFFFFF
    }
    private val thumbFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val thumbRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC0F172A.toInt()
    }
    private var lastW = 0

    fun setGradientColors(vararg gradientColors: Int) {
        colors = gradientColors
        rebuildShader(width)
        invalidate()
    }

    private fun rebuildShader(w: Int) {
        if (w <= 0) return
        val pad = dp(8f)
        barPaint.shader = LinearGradient(
            pad, 0f, (w - pad).coerceAtLeast(pad + 1f), 0f,
            colors, null, Shader.TileMode.CLAMP
        )
        lastW = w
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShader(w)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val pad = dp(8f)
        val usable = (width - pad * 2f).coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val f = ((event.x - pad) / usable).coerceIn(0f, 1f)
                fraction = f
                onFractionChanged(f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        if (width != lastW) rebuildShader(width)
        val pad = dp(8f)
        val barH = dp(9f)
        val top = (height - barH) * 0.5f
        barRect.set(pad, top, width - pad, top + barH)
        canvas.drawRoundRect(barRect, barH * 0.5f, barH * 0.5f, barPaint)
        borderPaint.strokeWidth = dp(0.7f)
        canvas.drawRoundRect(barRect, barH * 0.5f, barH * 0.5f, borderPaint)

        val thumbX = pad + (width - pad * 2f) * fraction
        val thumbY = height * 0.5f
        val thumbR = dp(6.8f)
        canvas.drawCircle(thumbX, thumbY, thumbR, thumbFill)
        thumbRim.strokeWidth = dp(1.4f)
        canvas.drawCircle(thumbX, thumbY, thumbR, thumbRim)
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/**
 * Redesigned Goodnotes / Samsung Notes double-deck floating capsule toolbar:
 * - Deck 1: Grip | Undo | Redo | Tap-Thru | Fountain | Ballpoint | Pencil | Highlighter | Eraser | Lasso | Shapes | More | Collapse
 * - Deck 2: Context-sensitive capsule (thickness dashes + color swatches + HSV + sliders; OR Eraser Pixel/Stroke;
 *   OR Lasso Select/Dup/Recolor/Delete; OR Shape picker row)
 * - Clean popovers for Custom Colors (HSV + Opacity), Brush Sliders (Thickness, Opacity, Palm Rejection), and More/Export.
 */
@SuppressLint("ViewConstructor")
internal class StudioToolbarView(
    context: Context,
    private val callbacks: Callbacks
) : LinearLayout(context) {

    interface Callbacks {
        fun onSelectTool(tool: AnnotationTool)
        fun onToggleDrawMode()
        fun onSelectColor(colorArgb: Int)
        fun onBrushSizeChanged(dpSize: Float)
        fun onOpacityChanged(opacity: Float)
        fun onEraserModeChanged(mode: EraserMode)
        fun onPalmRejectionChanged(mode: PalmRejectionMode)
        fun onUndo()
        fun onRedo()
        fun onClearAll()
        fun onSelectAll()
        fun onDuplicateSelection()
        fun onDeleteSelection()
        fun onRecolorSelection(colorArgb: Int)
        fun onToggleHideInk()
        fun onResetZoom()
        fun onSaveAnnotatedScreenshot()
        fun onExportTransparentPng()
        fun onCollapseToPencil()
        fun onClose()
    }

    private enum class Popover { NONE, COLOR, BRUSH, MORE }

    val dragGripView: View

    private val undoIcon: StudioIconView
    private val redoIcon: StudioIconView
    private val handBtn: LinearLayout
    private val handIcon: StudioIconView
    private val moreBtn: LinearLayout
    private val mainToolBtns = LinkedHashMap<AnnotationTool, LinearLayout>()
    private val mainToolIcons = LinkedHashMap<AnnotationTool, StudioIconView>()
    private val shapesBtn: LinearLayout
    private val shapesIcon: StudioIconView

    private val subCapsule: LinearLayout
    private val inkRow: LinearLayout
    private val eraserRow: LinearLayout
    private val lassoRow: LinearLayout
    private val shapeStripRow: LinearLayout
    private val subWavePreview: StrokeWavePreviewView
    private val thicknessBtns = ArrayList<Pair<LinearLayout, ThicknessDashView>>()
    private val quickSwatchesContainer: LinearLayout
    private val quickSwatches = ArrayList<StudioSwatchView>()
    private val customPickerBtn: StudioSwatchView
    private val slidersBtn: LinearLayout

    private val eraserPixelBtn: TextView
    private val eraserStrokeBtn: TextView
    private val eraserSizeBtns = ArrayList<Pair<LinearLayout, ThicknessDashView>>()

    private val lassoInfoLabel: TextView
    private val lassoSelectAllBtn: TextView
    private val lassoDupBtn: LinearLayout
    private val lassoDelBtn: LinearLayout
    private val lassoColorRow: LinearLayout

    private val shapeButtons = LinkedHashMap<AnnotationTool, LinearLayout>()
    private val shapeIcons = LinkedHashMap<AnnotationTool, StudioIconView>()

    // Popovers
    private val popoverContainer: LinearLayout
    private val colorPopover: LinearLayout
    private val brushPopover: LinearLayout
    private val morePopover: LinearLayout
    private val hexLabel: TextView
    private val hueSlider: ColorGradientSlider
    private val satSlider: ColorGradientSlider
    private val valSlider: ColorGradientSlider
    private val opacityColorSlider: ColorGradientSlider
    private val brushWavePreview: StrokeWavePreviewView
    private val brushSeekBar: SeekBar
    private val brushSizeLabel: TextView
    private val opacitySeekBar: SeekBar
    private val opacityLabel: TextView
    private val palmButtons = LinkedHashMap<PalmRejectionMode, TextView>()
    private val peekLabel: TextView
    private val zoomResetPill: TextView

    private val statusPill: TextView

    private var activePopover = Popover.NONE
    private var hsv = floatArrayOf(210f, 0.8f, 0.9f)
    private var currentOpacity = 1.0f
    private var currentColor = AnnotationPalette.PRESET_COLORS[1]
    private var currentTool = AnnotationTool.BALLPOINT_PEN
    private var currentBrushDp = 3.5f
    private var lastEmittedColorArgb: Int? = null
    private var lastShapeTool = AnnotationTool.ARROW
    private var currentPaletteIsHighlighter = false

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false
        clipToPadding = false

        // --- DECK 1: Primary Slim Floating Capsule ---
        val deck1Scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            background = StudioGlass.capsule(StudioGlass.CAPSULE_BG, 24f, ::dp)
            elevation = dp(10f)
            setPadding(dp(8f).toInt(), dp(5f).toInt(), dp(8f).toInt(), dp(5f).toInt())
        }
        val deck1 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        dragGripView = wrapIcon(StudioIconView(context, StudioIconView.StudioIcon.GRIP).apply {
            tintColor = StudioGlass.TEXT_MUTED
        }, "Drag toolbar", widthDp = 24f, heightDp = 32f)
        deck1.addView(dragGripView)

        undoIcon = StudioIconView(context, StudioIconView.StudioIcon.UNDO)
        redoIcon = StudioIconView(context, StudioIconView.StudioIcon.REDO)
        deck1.addView(wrapClickableIcon(undoIcon, "Undo") { callbacks.onUndo() })
        deck1.addView(wrapClickableIcon(redoIcon, "Redo") { callbacks.onRedo() })
        deck1.addView(makeVertDivider())

        handIcon = StudioIconView(context, StudioIconView.StudioIcon.HAND)
        handBtn = wrapClickableIcon(handIcon, "Tap-through mode") { callbacks.onToggleDrawMode() }
        deck1.addView(handBtn)

        val primaryTools = listOf(
            AnnotationTool.FOUNTAIN_PEN to StudioIconView.StudioIcon.FOUNTAIN,
            AnnotationTool.BALLPOINT_PEN to StudioIconView.StudioIcon.BALLPOINT,
            AnnotationTool.PENCIL to StudioIconView.StudioIcon.PENCIL,
            AnnotationTool.HIGHLIGHTER to StudioIconView.StudioIcon.HIGHLIGHTER,
            AnnotationTool.ERASER to StudioIconView.StudioIcon.ERASER,
            AnnotationTool.LASSO to StudioIconView.StudioIcon.LASSO
        )
        for ((tool, icon) in primaryTools) {
            val iv = StudioIconView(context, icon)
            val btn = wrapClickableIcon(iv, tool.displayName) {
                activePopover = Popover.NONE
                syncPopovers()
                callbacks.onSelectTool(tool)
            }
            mainToolBtns[tool] = btn
            mainToolIcons[tool] = iv
            deck1.addView(btn)
        }

        shapesIcon = StudioIconView(context, StudioIconView.StudioIcon.SHAPES)
        shapesBtn = wrapClickableIcon(shapesIcon, "Shapes") {
            activePopover = Popover.NONE
            syncPopovers()
            callbacks.onSelectTool(lastShapeTool)
        }
        deck1.addView(shapesBtn)

        deck1.addView(makeVertDivider())
        moreBtn = wrapClickableIcon(StudioIconView(context, StudioIconView.StudioIcon.MORE), "More & export") {
            togglePopover(Popover.MORE)
        }
        deck1.addView(moreBtn)
        deck1.addView(wrapClickableIcon(StudioIconView(context, StudioIconView.StudioIcon.COLLAPSE), "Minimize to pencil") {
            activePopover = Popover.NONE
            syncPopovers()
            callbacks.onCollapseToPencil()
        })

        deck1Scroll.addView(deck1)
        addView(deck1Scroll, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        // --- DECK 2: Compact Contextual Sub-Capsule ---
        subCapsule = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = StudioGlass.capsule(StudioGlass.SUB_CAPSULE_BG, 20f, ::dp)
            elevation = dp(8f)
            setPadding(dp(10f).toInt(), dp(5f).toInt(), dp(10f).toInt(), dp(5f).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f).toInt()
            }
        }

        // Shape picker strip (only visible when a Shape tool is active)
        shapeStripRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
            setPadding(0, 0, 0, dp(4f).toInt())
        }
        val shapeList = listOf(
            AnnotationTool.LINE to StudioIconView.StudioIcon.LINE,
            AnnotationTool.ARROW to StudioIconView.StudioIcon.ARROW,
            AnnotationTool.RECTANGLE to StudioIconView.StudioIcon.RECT,
            AnnotationTool.CIRCLE to StudioIconView.StudioIcon.CIRCLE,
            AnnotationTool.TRIANGLE to StudioIconView.StudioIcon.TRIANGLE,
            AnnotationTool.STAR to StudioIconView.StudioIcon.STAR
        )
        for ((shapeTool, icon) in shapeList) {
            val iv = StudioIconView(context, icon)
            val btn = wrapClickableIcon(iv, shapeTool.displayName, widthDp = 32f, heightDp = 28f) {
                lastShapeTool = shapeTool
                callbacks.onSelectTool(shapeTool)
            }
            shapeButtons[shapeTool] = btn
            shapeIcons[shapeTool] = iv
            shapeStripRow.addView(btn)
        }
        subCapsule.addView(shapeStripRow)

        // Ink & Shape style sub-row (wave preview + 3 thickness dashes + swatches + sliders)
        inkRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        subWavePreview = StrokeWavePreviewView(context).apply {
            layoutParams = LayoutParams(dp(28f).toInt(), dp(22f).toInt()).apply {
                marginEnd = dp(3f).toInt()
            }
        }
        inkRow.addView(subWavePreview)

        for (i in 0..2) {
            val dash = ThicknessDashView(context, i * 0.45f).apply {
                layoutParams = LayoutParams(dp(26f).toInt(), dp(22f).toInt())
            }
            val wrap = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                setPadding(dp(2f).toInt(), dp(2f).toInt(), dp(2f).toInt(), dp(2f).toInt())
                addView(dash)
                setOnClickListener {
                    val preset = currentTool.quickWidthPresetsDp()[i]
                    callbacks.onBrushSizeChanged(preset)
                }
            }
            thicknessBtns.add(wrap to dash)
            inkRow.addView(wrap)
        }

        inkRow.addView(makeVertDivider(heightDp = 16f))

        quickSwatchesContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        inkRow.addView(quickSwatchesContainer)

        customPickerBtn = StudioSwatchView(context, currentColor, isPickerButton = true).apply {
            contentDescription = "Custom color"
            layoutParams = LayoutParams(dp(25f).toInt(), dp(25f).toInt()).apply {
                marginStart = dp(3f).toInt()
            }
            setOnClickListener { togglePopover(Popover.COLOR) }
        }
        inkRow.addView(customPickerBtn)
        inkRow.addView(makeVertDivider(heightDp = 16f))

        slidersBtn = wrapClickableIcon(
            StudioIconView(context, StudioIconView.StudioIcon.SLIDERS),
            "Stroke & opacity",
            widthDp = 30f, heightDp = 28f
        ) { togglePopover(Popover.BRUSH) }
        inkRow.addView(slidersBtn)
        subCapsule.addView(inkRow)

        // Eraser sub-row (Pixel vs Stroke + 3 sizes + Clear)
        eraserRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
        }
        eraserPixelBtn = makeSegmentPill("Pixel") { callbacks.onEraserModeChanged(EraserMode.PIXEL) }
        eraserStrokeBtn = makeSegmentPill("Stroke") { callbacks.onEraserModeChanged(EraserMode.STROKE) }
        eraserRow.addView(eraserPixelBtn)
        eraserRow.addView(eraserStrokeBtn)
        eraserRow.addView(makeVertDivider(heightDp = 16f))
        for (i in 0..2) {
            val dash = ThicknessDashView(context, 0.25f + i * 0.45f).apply {
                layoutParams = LayoutParams(dp(26f).toInt(), dp(22f).toInt())
            }
            val wrap = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                addView(dash)
                setOnClickListener {
                    callbacks.onBrushSizeChanged(AnnotationTool.ERASER.quickWidthPresetsDp()[i])
                }
            }
            eraserSizeBtns.add(wrap to dash)
            eraserRow.addView(wrap)
        }
        eraserRow.addView(makeVertDivider(heightDp = 16f))
        eraserRow.addView(makeSegmentPill("Clear", danger = true) { callbacks.onClearAll() })
        subCapsule.addView(eraserRow)

        // Lasso sub-row (Select All, Duplicate, Recolor, Delete)
        lassoRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
        }
        lassoInfoLabel = TextView(context).apply {
            text = "Loop strokes"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(StudioGlass.TEXT_MUTED)
            setPadding(dp(4f).toInt(), 0, dp(6f).toInt(), 0)
        }
        lassoSelectAllBtn = makeSegmentPill("All") { callbacks.onSelectAll() }
        lassoColorRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
        }
        for (col in listOf(0xFFEF4444.toInt(), 0xFF2563EB.toInt(), 0xFF10B981.toInt(), 0xFFF59E0B.toInt())) {
            val sw = StudioSwatchView(context, col).apply {
                layoutParams = LayoutParams(dp(22f).toInt(), dp(22f).toInt()).apply { marginEnd = dp(3f).toInt() }
                setOnClickListener { callbacks.onRecolorSelection(col) }
            }
            lassoColorRow.addView(sw)
        }
        lassoDupBtn = wrapClickableIcon(StudioIconView(context, StudioIconView.StudioIcon.DUP), "Duplicate", 28f, 26f) {
            callbacks.onDuplicateSelection()
        }
        lassoDelBtn = wrapClickableIcon(
            StudioIconView(context, StudioIconView.StudioIcon.DELETE).apply { tintColor = StudioGlass.ACCENT_CORAL },
            "Delete", 28f, 26f
        ) { callbacks.onDeleteSelection() }
        lassoRow.addView(lassoInfoLabel)
        lassoRow.addView(lassoSelectAllBtn)
        lassoRow.addView(lassoColorRow)
        lassoRow.addView(lassoDupBtn)
        lassoRow.addView(lassoDelBtn)
        subCapsule.addView(lassoRow)

        addView(subCapsule)

        // --- POPOVERS ---
        popoverContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = GONE
            background = StudioGlass.capsule(StudioGlass.POPOVER_BG, 18f, ::dp)
            elevation = dp(12f)
            setPadding(dp(12f).toInt(), dp(10f).toInt(), dp(12f).toInt(), dp(10f).toInt())
            layoutParams = LayoutParams(dp(276f).toInt(), LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f).toInt()
            }
        }

        // Color picker popover
        colorPopover = LinearLayout(context).apply { orientation = VERTICAL; visibility = GONE }
        val colorHeader = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        colorHeader.addView(TextView(context).apply {
            text = "Custom Color & Opacity"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(StudioGlass.TEXT_MUTED)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        })
        hexLabel = TextView(context).apply {
            text = AnnotationPalette.formatHex(currentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setTextColor(StudioGlass.TEXT_PRIMARY)
        }
        colorHeader.addView(hexLabel)
        colorPopover.addView(colorHeader)

        hueSlider = ColorGradientSlider(context) { f -> hsv[0] = f * 360f; emitCustomColor() }
        satSlider = ColorGradientSlider(context) { f -> hsv[1] = f; emitCustomColor() }
        valSlider = ColorGradientSlider(context) { f -> hsv[2] = f; emitCustomColor() }
        opacityColorSlider = ColorGradientSlider(context) { f ->
            currentOpacity = (AnnotationPalette.MIN_OPACITY + f * (1f - AnnotationPalette.MIN_OPACITY)).coerceIn(0.1f, 1f)
            syncColorSliders()
            callbacks.onOpacityChanged(currentOpacity)
        }
        colorPopover.addView(makeLabeledSliderRow("H", hueSlider))
        colorPopover.addView(makeLabeledSliderRow("S", satSlider))
        colorPopover.addView(makeLabeledSliderRow("B", valSlider))
        colorPopover.addView(makeLabeledSliderRow("O", opacityColorSlider))
        popoverContainer.addView(colorPopover)

        // Brush sliders + Palm rejection popover
        brushPopover = LinearLayout(context).apply { orientation = VERTICAL; visibility = GONE }
        brushWavePreview = StrokeWavePreviewView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(36f).toInt()).apply {
                bottomMargin = dp(4f).toInt()
            }
        }
        brushPopover.addView(brushWavePreview)

        val sizeHdr = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sizeHdr.addView(makeMiniLabel("Thickness", 1f))
        brushSizeLabel = makeMiniLabel("3.5dp", 0f, mono = true)
        sizeHdr.addView(brushSizeLabel)
        brushPopover.addView(sizeHdr)

        brushSeekBar = SeekBar(context).apply {
            max = ((AnnotationPalette.MAX_BRUSH_DP - AnnotationPalette.MIN_BRUSH_DP) * 2).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) callbacks.onBrushSizeChanged(AnnotationPalette.MIN_BRUSH_DP + progress * 0.5f)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        brushPopover.addView(brushSeekBar)

        val opHdr = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f).toInt()
            }
        }
        opHdr.addView(makeMiniLabel("Opacity", 1f))
        opacityLabel = makeMiniLabel("100%", 0f, mono = true)
        opHdr.addView(opacityLabel)
        brushPopover.addView(opHdr)

        opacitySeekBar = SeekBar(context).apply {
            max = 90 // 10%..100%
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) callbacks.onOpacityChanged((10 + progress) / 100f)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        brushPopover.addView(opacitySeekBar)

        val palmLabel = makeMiniLabel("Palm Rejection", 0f).apply {
            setPadding(0, dp(8f).toInt(), 0, dp(4f).toInt())
        }
        brushPopover.addView(palmLabel)
        val palmRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        for (mode in PalmRejectionMode.entries) {
            val pill = makeSegmentPill(mode.label) { callbacks.onPalmRejectionChanged(mode) }.apply {
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (mode != PalmRejectionMode.OFF) dp(4f).toInt() else 0
                }
                gravity = Gravity.CENTER
            }
            palmButtons[mode] = pill
            palmRow.addView(pill)
        }
        brushPopover.addView(palmRow)
        popoverContainer.addView(brushPopover)

        // More / Export popover
        morePopover = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER; visibility = GONE }
        morePopover.addView(makePopoverAction(StudioIconView.StudioIcon.SHOT, "Shot") {
            activePopover = Popover.NONE; syncPopovers(); callbacks.onSaveAnnotatedScreenshot()
        })
        morePopover.addView(makePopoverAction(StudioIconView.StudioIcon.PNG, "PNG") {
            activePopover = Popover.NONE; syncPopovers(); callbacks.onExportTransparentPng()
        })
        peekLabel = TextView(context).apply {
            text = "Hide"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            setTextColor(StudioGlass.TEXT_PRIMARY)
            gravity = Gravity.CENTER
        }
        morePopover.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            background = StudioGlass.chip(false, ::dp, 12f)
            setPadding(dp(8f).toInt(), dp(6f).toInt(), dp(8f).toInt(), dp(6f).toInt())
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f).toInt() }
            addView(StudioIconView(context, StudioIconView.StudioIcon.EYE).apply {
                layoutParams = LayoutParams(dp(18f).toInt(), dp(18f).toInt())
            })
            addView(peekLabel)
            setOnClickListener { callbacks.onToggleHideInk() }
        })
        morePopover.addView(makePopoverAction(StudioIconView.StudioIcon.CLEAR, "Clear", danger = true) {
            activePopover = Popover.NONE; syncPopovers(); callbacks.onClearAll()
        })
        morePopover.addView(makePopoverAction(StudioIconView.StudioIcon.CLOSE, "Close", danger = true) {
            callbacks.onClose()
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        popoverContainer.addView(morePopover)

        addView(popoverContainer)

        // Compact zoom badge (only shown when zoomed > 1.03x)
        zoomResetPill = TextView(context).apply {
            visibility = GONE
            text = "1.0× Reset"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setTextColor(StudioGlass.ACCENT)
            background = StudioGlass.capsule(StudioGlass.CAPSULE_BG, 999f, ::dp)
            setPadding(dp(10f).toInt(), dp(4f).toInt(), dp(10f).toInt(), dp(4f).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5f).toInt()
            }
            setOnClickListener { callbacks.onResetZoom() }
        }
        addView(zoomResetPill)

        // Sleek transient status / AI progress pill
        statusPill = TextView(context).apply {
            visibility = GONE
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(StudioGlass.TEXT_PRIMARY)
            background = StudioGlass.capsule(0xE8171A21.toInt(), 999f, ::dp)
            setPadding(dp(12f).toInt(), dp(5f).toInt(), dp(12f).toInt(), dp(5f).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5f).toInt()
            }
        }
        addView(statusPill)

        rebuildQuickSwatches(highlighter = false)
        hsv = AnnotationPalette.argbToHsv(currentColor)
        syncColorSliders()
    }

    fun updateState(
        drawingEnabled: Boolean,
        tool: AnnotationTool,
        colorArgb: Int,
        brushDp: Float,
        opacity: Float,
        eraserMode: EraserMode,
        palmMode: PalmRejectionMode,
        canUndo: Boolean,
        canRedo: Boolean,
        hasContent: Boolean,
        selectionCount: Int,
        hideInk: Boolean,
        zoomScale: Float
    ) {
        currentTool = tool
        currentColor = colorArgb
        currentBrushDp = AnnotationPalette.clampBrushDp(brushDp)
        currentOpacity = AnnotationPalette.clampOpacity(opacity)
        if (tool.isShape) lastShapeTool = tool

        // Deck 1 highlights
        undoIcon.tintColor = if (canUndo) StudioGlass.TEXT_PRIMARY else 0x4DFFFFFF
        undoIcon.isEnabled = canUndo
        redoIcon.tintColor = if (canRedo) StudioGlass.TEXT_PRIMARY else 0x4DFFFFFF
        redoIcon.isEnabled = canRedo

        val tapThru = !drawingEnabled
        handBtn.background = StudioGlass.activeIconPill(tapThru, StudioGlass.ACCENT_AMBER, ::dp)
        handIcon.tintColor = if (tapThru) StudioGlass.ACCENT_AMBER else StudioGlass.TEXT_MUTED

        for ((t, btn) in mainToolBtns) {
            val active = drawingEnabled && t == tool
            btn.background = StudioGlass.activeIconPill(active, StudioGlass.ACCENT, ::dp)
            mainToolIcons[t]?.tintColor = if (active) StudioGlass.ACCENT else StudioGlass.TEXT_PRIMARY
        }
        val shapeActive = drawingEnabled && tool.isShape
        shapesBtn.background = StudioGlass.activeIconPill(shapeActive, StudioGlass.ACCENT, ::dp)
        shapesIcon.tintColor = if (shapeActive) StudioGlass.ACCENT else StudioGlass.TEXT_PRIMARY

        // Deck 2 contextual switch
        val isHighlighter = tool == AnnotationTool.HIGHLIGHTER
        if (isHighlighter != currentPaletteIsHighlighter) {
            rebuildQuickSwatches(isHighlighter)
        }
        shapeStripRow.visibility = if (tool.isShape) VISIBLE else GONE
        inkRow.visibility = if (!tool.isEraser && !tool.isSelection) VISIBLE else GONE
        eraserRow.visibility = if (tool.isEraser) VISIBLE else GONE
        lassoRow.visibility = if (tool.isSelection) VISIBLE else GONE

        if (tool.isShape) {
            for ((st, btn) in shapeButtons) {
                val active = st == tool
                btn.background = StudioGlass.chip(active, ::dp, 10f)
                shapeIcons[st]?.tintColor = if (active) StudioGlass.ACCENT else StudioGlass.TEXT_PRIMARY
            }
        }

        // Ink row sync
        subWavePreview.previewColor = colorArgb
        subWavePreview.previewWidthPx = dp(currentBrushDp).coerceAtMost(dp(11f))
        subWavePreview.previewOpacity = currentOpacity

        val presets = tool.quickWidthPresetsDp()
        thicknessBtns.forEachIndexed { idx, (wrap, dash) ->
            val targetDp = presets[idx]
            val close = kotlin.math.abs(currentBrushDp - targetDp) <= 0.75f
            wrap.background = StudioGlass.chip(close, ::dp, 999f)
            dash.dashSelected = close
            dash.lineColor = StudioGlass.TEXT_PRIMARY
        }

        val rgb = colorArgb and 0x00FFFFFF
        var matched = false
        for (sw in quickSwatches) {
            val hit = (sw.swatchColor and 0x00FFFFFF) == rgb
            sw.swatchSelected = hit
            if (hit) matched = true
        }
        customPickerBtn.swatchColor = colorArgb
        customPickerBtn.swatchSelected = !matched
        customPickerBtn.invalidate()

        // Eraser row sync
        eraserPixelBtn.background = StudioGlass.chip(eraserMode == EraserMode.PIXEL, ::dp)
        eraserPixelBtn.setTextColor(if (eraserMode == EraserMode.PIXEL) StudioGlass.ACCENT else StudioGlass.TEXT_PRIMARY)
        eraserStrokeBtn.background = StudioGlass.chip(eraserMode == EraserMode.STROKE, ::dp)
        eraserStrokeBtn.setTextColor(if (eraserMode == EraserMode.STROKE) StudioGlass.ACCENT else StudioGlass.TEXT_PRIMARY)
        val ePresets = AnnotationTool.ERASER.quickWidthPresetsDp()
        eraserSizeBtns.forEachIndexed { idx, (wrap, dash) ->
            val close = kotlin.math.abs(currentBrushDp - ePresets[idx]) <= 2f
            wrap.background = StudioGlass.chip(close, ::dp, 999f)
            dash.dashSelected = close
        }

        // Lasso row sync
        if (selectionCount > 0) {
            lassoInfoLabel.text = "$selectionCount sel"
            lassoSelectAllBtn.visibility = GONE
            lassoColorRow.visibility = VISIBLE
            lassoDupBtn.visibility = VISIBLE
            lassoDelBtn.visibility = VISIBLE
        } else {
            lassoInfoLabel.text = "Loop to select"
            lassoSelectAllBtn.visibility = if (hasContent) VISIBLE else GONE
            lassoColorRow.visibility = GONE
            lassoDupBtn.visibility = GONE
            lassoDelBtn.visibility = GONE
        }

        // Popovers sync
        if (lastEmittedColorArgb != colorArgb) {
            hsv = AnnotationPalette.argbToHsv(colorArgb)
            lastEmittedColorArgb = null
        }
        syncColorSliders()
        hexLabel.text = "${AnnotationPalette.formatHex(colorArgb)} ${(currentOpacity * 100).toInt()}%"

        brushWavePreview.previewColor = colorArgb
        brushWavePreview.previewWidthPx = dp(currentBrushDp)
        brushWavePreview.previewOpacity = currentOpacity
        val targetProg = ((currentBrushDp - AnnotationPalette.MIN_BRUSH_DP) * 2f).toInt()
        if (brushSeekBar.progress != targetProg) brushSeekBar.progress = targetProg
        brushSizeLabel.text = String.format(java.util.Locale.US, "%.1fdp", currentBrushDp)

        val opProg = ((currentOpacity * 100f).toInt() - 10).coerceIn(0, 90)
        if (opacitySeekBar.progress != opProg) opacitySeekBar.progress = opProg
        opacityLabel.text = "${(currentOpacity * 100f).toInt()}%"

        for ((m, pill) in palmButtons) {
            val active = m == palmMode
            pill.background = StudioGlass.chip(active, ::dp)
            pill.setTextColor(if (active) StudioGlass.ACCENT else StudioGlass.TEXT_PRIMARY)
        }

        peekLabel.text = if (hideInk) "Show" else "Hide"
        if (zoomScale > 1.03f) {
            zoomResetPill.visibility = VISIBLE
            zoomResetPill.text = String.format(java.util.Locale.US, "%.1f× · Reset", zoomScale)
        } else {
            zoomResetPill.visibility = GONE
        }
    }

    fun showStatus(message: String) {
        statusPill.text = message
        statusPill.visibility = if (message.isBlank()) GONE else VISIBLE
    }

    fun closePopovers() {
        if (activePopover != Popover.NONE) {
            activePopover = Popover.NONE
            syncPopovers()
        }
    }

    private fun togglePopover(target: Popover) {
        activePopover = if (activePopover == target) Popover.NONE else target
        syncPopovers()
    }

    private fun syncPopovers() {
        popoverContainer.visibility = if (activePopover == Popover.NONE) GONE else VISIBLE
        colorPopover.visibility = if (activePopover == Popover.COLOR) VISIBLE else GONE
        brushPopover.visibility = if (activePopover == Popover.BRUSH) VISIBLE else GONE
        morePopover.visibility = if (activePopover == Popover.MORE) VISIBLE else GONE
        slidersBtn.background = StudioGlass.activeIconPill(activePopover == Popover.BRUSH, StudioGlass.ACCENT, ::dp)
        moreBtn.background = StudioGlass.activeIconPill(activePopover == Popover.MORE, StudioGlass.ACCENT, ::dp)
    }

    private fun rebuildQuickSwatches(highlighter: Boolean) {
        currentPaletteIsHighlighter = highlighter
        quickSwatchesContainer.removeAllViews()
        quickSwatches.clear()
        val colors = if (highlighter) {
            AnnotationPalette.HIGHLIGHTER_COLORS.take(5)
        } else {
            listOf(
                AnnotationPalette.PRESET_COLORS[0], // Graphite black
                AnnotationPalette.PRESET_COLORS[1], // Cobalt
                AnnotationPalette.PRESET_COLORS[2], // Vermilion
                AnnotationPalette.PRESET_COLORS[3], // Amber
                AnnotationPalette.PRESET_COLORS[7]  // White
            )
        }
        for (col in colors) {
            val sw = StudioSwatchView(context, col).apply {
                layoutParams = LayoutParams(dp(24f).toInt(), dp(24f).toInt()).apply {
                    marginEnd = dp(3f).toInt()
                }
                setOnClickListener { callbacks.onSelectColor(col) }
            }
            quickSwatches.add(sw)
            quickSwatchesContainer.addView(sw)
        }
    }

    private fun emitCustomColor() {
        val next = AnnotationPalette.hsvToArgb(hsv[0], hsv[1], hsv[2], 255)
        lastEmittedColorArgb = next
        syncColorSliders()
        hexLabel.text = "${AnnotationPalette.formatHex(next)} ${(currentOpacity * 100).toInt()}%"
        callbacks.onSelectColor(next)
    }

    private fun syncColorSliders() {
        hueSlider.fraction = hsv[0] / 360f
        satSlider.setGradientColors(
            AnnotationPalette.hsvToArgb(hsv[0], 0f, hsv[2], 255),
            AnnotationPalette.hsvToArgb(hsv[0], 1f, hsv[2], 255)
        )
        satSlider.fraction = hsv[1]
        valSlider.setGradientColors(Color.BLACK, AnnotationPalette.hsvToArgb(hsv[0], hsv[1], 1f, 255))
        valSlider.fraction = hsv[2]
        opacityColorSlider.setGradientColors(
            AnnotationPalette.hsvToArgb(hsv[0], hsv[1], hsv[2], 25),
            AnnotationPalette.hsvToArgb(hsv[0], hsv[1], hsv[2], 255)
        )
        opacityColorSlider.fraction = ((currentOpacity - AnnotationPalette.MIN_OPACITY) / (1f - AnnotationPalette.MIN_OPACITY))
            .coerceIn(0f, 1f)
    }

    private fun wrapIcon(view: View, desc: String, widthDp: Float = 32f, heightDp: Float = 32f): LinearLayout {
        view.layoutParams = LayoutParams(dp(20f).toInt(), dp(20f).toInt())
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER
            contentDescription = desc
            layoutParams = LayoutParams(dp(widthDp).toInt(), dp(heightDp).toInt()).apply {
                marginEnd = dp(1f).toInt()
            }
            addView(view)
        }
    }

    private fun wrapClickableIcon(
        view: View,
        desc: String,
        widthDp: Float = 32f,
        heightDp: Float = 32f,
        onClick: () -> Unit
    ): LinearLayout = wrapIcon(view, desc, widthDp, heightDp).apply {
        setOnClickListener { onClick() }
    }

    private fun makeVertDivider(heightDp: Float = 18f): View = View(context).apply {
        setBackgroundColor(StudioGlass.DIVIDER)
        layoutParams = LayoutParams(dp(0.9f).toInt().coerceAtLeast(1), dp(heightDp).toInt()).apply {
            marginStart = dp(4f).toInt()
            marginEnd = dp(4f).toInt()
        }
    }

    private fun makeSegmentPill(label: String, danger: Boolean = false, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (danger) StudioGlass.ACCENT_CORAL else StudioGlass.TEXT_PRIMARY)
            background = StudioGlass.chip(false, ::dp)
            setPadding(dp(8f).toInt(), dp(4f).toInt(), dp(8f).toInt(), dp(4f).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(4f).toInt()
            }
            setOnClickListener { onClick() }
        }

    private fun makePopoverAction(
        icon: StudioIconView.StudioIcon,
        label: String,
        danger: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        background = StudioGlass.chip(false, ::dp, 12f)
        setPadding(dp(6f).toInt(), dp(6f).toInt(), dp(6f).toInt(), dp(6f).toInt())
        layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f).toInt() }
        addView(StudioIconView(context, icon).apply {
            tintColor = if (danger) StudioGlass.ACCENT_CORAL else StudioGlass.TEXT_PRIMARY
            layoutParams = LayoutParams(dp(18f).toInt(), dp(18f).toInt())
        })
        addView(TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            setTextColor(if (danger) StudioGlass.ACCENT_CORAL else StudioGlass.TEXT_PRIMARY)
        })
        setOnClickListener { onClick() }
    }

    private fun makeLabeledSliderRow(label: String, slider: ColorGradientSlider): LinearLayout =
        LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                typeface = Typeface.MONOSPACE
                setTextColor(StudioGlass.TEXT_MUTED)
                minWidth = dp(14f).toInt()
            })
            addView(slider, LayoutParams(0, dp(22f).toInt(), 1f))
        }

    private fun makeMiniLabel(text: String, weight: Float, mono: Boolean = false): TextView =
        TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextColor(if (mono) StudioGlass.TEXT_PRIMARY else StudioGlass.TEXT_MUTED)
            if (mono) typeface = Typeface.MONOSPACE
            layoutParams = if (weight > 0f) LayoutParams(0, LayoutParams.WRAP_CONTENT, weight)
            else LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}
