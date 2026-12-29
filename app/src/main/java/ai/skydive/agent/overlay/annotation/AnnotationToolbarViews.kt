package ai.skydive.agent.overlay.annotation

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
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
 * Styling tokens matching DeepX Jarvis's Midnight Sapphire + Ice Cyan glassmorphism aesthetic.
 */
internal object AnnotationGlassStyle {
    val GLASS_TOP = 0xE6141E2B.toInt()
    val GLASS_BOT = 0xEC0C131D.toInt()
    val GLASS_BORDER = 0x55BAE6FD
    val GLASS_INNER_FILL = 0x1FFFFFFF
    val GLASS_ACTIVE_FILL = 0x3338BDF8
    val GLASS_ACTIVE_BORDER = 0xCC38BDF8.toInt()
    val ACCENT_CYAN = 0xFF38BDF8.toInt()
    val ACCENT_GREEN = 0xFF34D399.toInt()
    val ACCENT_CORAL = 0xFFFB7185.toInt()
    val TEXT_PRIMARY = 0xFFF1F5F9.toInt()
    val TEXT_MUTED = 0xFF94A3B8.toInt()

    fun panelBackground(dp: (Float) -> Float): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(GLASS_TOP, GLASS_BOT)
    ).apply {
        cornerRadius = dp(22f)
        setStroke(dp(1.1f).toInt().coerceAtLeast(1), GLASS_BORDER)
    }

    fun chipBackground(active: Boolean, dp: (Float) -> Float, radiusDp: Float = 12f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp)
            setColor(if (active) GLASS_ACTIVE_FILL else GLASS_INNER_FILL)
            setStroke(
                dp(if (active) 1.2f else 0.7f).toInt().coerceAtLeast(1),
                if (active) GLASS_ACTIVE_BORDER else 0x26FFFFFF
            )
        }

    fun pillBackground(active: Boolean, activeColor: Int, dp: (Float) -> Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999f)
            setColor(if (active) (0x38000000 or (activeColor and 0x00FFFFFF)) else GLASS_INNER_FILL)
            setStroke(
                dp(1.1f).toInt().coerceAtLeast(1),
                if (active) activeColor else 0x33FFFFFF
            )
        }
}

/**
 * Compact draggable frosted-glass bubble icon (52dp) displaying a crisp vector pen/draw glyph
 * and live active status halo when annotation mode is ON.
 */
@SuppressLint("ViewConstructor")
internal class AnnotationBubbleView(context: Context) : View(context) {

    var drawModeActive: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var hasAnnotations: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val penPath = Path()
    private var lastW = 0
    private var lastH = 0

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != lastW || h != lastH) {
            lastW = w
            lastH = h
            bgPaint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                AnnotationGlassStyle.GLASS_TOP,
                AnnotationGlassStyle.GLASS_BOT,
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val pad = dp(4f)
        val r = (minOf(width, height) * 0.5f) - pad

        if (drawModeActive) {
            glowPaint.color = 0x5538BDF8
            glowPaint.strokeWidth = dp(3.5f)
            canvas.drawCircle(cx, cy, r + dp(1.5f), glowPaint)
        }

        canvas.drawCircle(cx, cy, r, bgPaint)

        // Inner top specular rim sheen
        rimPaint.color = if (drawModeActive) AnnotationGlassStyle.ACCENT_CYAN else 0x80BAE6FD.toInt()
        rimPaint.strokeWidth = dp(if (drawModeActive) 1.8f else 1.2f)
        canvas.drawCircle(cx, cy, r, rimPaint)

        // Crisp vector diagonal pen + ink swoosh
        val s = r * 0.44f
        iconPaint.strokeWidth = dp(2.0f)
        iconPaint.color = if (drawModeActive) AnnotationGlassStyle.ACCENT_CYAN else AnnotationGlassStyle.TEXT_PRIMARY
        penPath.reset()
        penPath.moveTo(cx - s * 0.65f, cy + s * 0.85f)
        penPath.lineTo(cx - s * 0.45f, cy + s * 0.25f)
        penPath.lineTo(cx + s * 0.55f, cy - s * 0.75f)
        penPath.lineTo(cx + s * 0.90f, cy - s * 0.40f)
        penPath.lineTo(cx - s * 0.10f, cy + s * 0.60f)
        penPath.close()
        canvas.drawPath(penPath, iconPaint)

        // Small ink flourish line
        iconPaint.strokeWidth = dp(1.8f)
        canvas.drawLine(cx - s * 0.80f, cy + s * 0.92f, cx + s * 0.55f, cy + s * 0.92f, iconPaint)

        // Live dot indicator (green = draw active, amber = drawings present while paused)
        if (drawModeActive || hasAnnotations) {
            dotPaint.color = if (drawModeActive) AnnotationGlassStyle.ACCENT_GREEN else 0xFFFBBF24.toInt()
            canvas.drawCircle(cx + r * 0.62f, cy - r * 0.62f, dp(4.2f), dotPaint)
            rimPaint.color = 0xCC0C131D.toInt()
            rimPaint.strokeWidth = dp(1.2f)
            canvas.drawCircle(cx + r * 0.62f, cy - r * 0.62f, dp(4.2f), rimPaint)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/**
 * Custom crisp vector glyph view for each tool & toolbar action (zero emoji rendering differences).
 */
@SuppressLint("ViewConstructor")
internal class VectorGlyphView(
    context: Context,
    private val glyph: Glyph
) : View(context) {

    enum class Glyph {
        PEN, HIGHLIGHTER, PENCIL, ERASER, LINE, ARROW, RECTANGLE, CIRCLE,
        UNDO, REDO, CLEAR, SHOT, PNG, MINIMIZE, CLOSE
    }

    var tintColor: Int = AnnotationGlassStyle.TEXT_PRIMARY
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var activeSelected: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f
        val r = minOf(w, h) * 0.28f
        val sw = dp(1.8f)
        stroke.color = tintColor
        stroke.strokeWidth = sw
        fill.color = tintColor

        when (glyph) {
            Glyph.PEN -> {
                path.reset()
                path.moveTo(cx - r * 0.85f, cy + r * 0.85f)
                path.lineTo(cx - r * 0.65f, cy + r * 0.15f)
                path.lineTo(cx + r * 0.45f, cy - r * 0.90f)
                path.lineTo(cx + r * 0.90f, cy - r * 0.45f)
                path.lineTo(cx - r * 0.15f, cy + r * 0.65f)
                path.close()
                canvas.drawPath(path, stroke)
            }
            Glyph.HIGHLIGHTER -> {
                path.reset()
                path.moveTo(cx - r * 0.6f, cy + r * 0.35f)
                path.lineTo(cx + r * 0.35f, cy - r * 0.85f)
                path.lineTo(cx + r * 0.9f, cy - r * 0.35f)
                path.lineTo(cx - r * 0.05f, cy + r * 0.85f)
                path.close()
                canvas.drawPath(path, stroke)
                stroke.strokeWidth = sw * 1.4f
                stroke.color = AnnotationPalette.applyAlpha(tintColor, 0.45f)
                canvas.drawLine(cx - r * 0.95f, cy + r * 0.92f, cx + r * 0.7f, cy + r * 0.92f, stroke)
            }
            Glyph.PENCIL -> {
                canvas.drawLine(cx - r * 0.75f, cy + r * 0.75f, cx + r * 0.65f, cy - r * 0.65f, stroke)
                canvas.drawCircle(cx + r * 0.75f, cy - r * 0.75f, dp(1.5f), fill)
                stroke.strokeWidth = dp(1.2f)
                canvas.drawLine(cx - r * 0.85f, cy + r * 0.9f, cx - r * 0.45f, cy + r * 0.8f, stroke)
                canvas.drawLine(cx - r * 0.85f, cy + r * 0.9f, cx - r * 0.75f, cy + r * 0.5f, stroke)
            }
            Glyph.ERASER -> {
                path.reset()
                path.moveTo(cx - r * 0.75f, cy + r * 0.1f)
                path.lineTo(cx + r * 0.15f, cy - r * 0.8f)
                path.lineTo(cx + r * 0.9f, cy - r * 0.05f)
                path.lineTo(cx + r * 0.1f, cy + r * 0.75f)
                path.lineTo(cx - r * 0.45f, cy + r * 0.75f)
                path.close()
                canvas.drawPath(path, stroke)
                canvas.drawLine(cx - r * 0.5f, cy + r * 0.75f, cx + r * 0.85f, cy + r * 0.75f, stroke)
            }
            Glyph.LINE -> {
                canvas.drawLine(cx - r * 0.85f, cy + r * 0.8f, cx + r * 0.85f, cy - r * 0.8f, stroke)
            }
            Glyph.ARROW -> {
                val sx = cx - r * 0.85f
                val sy = cy + r * 0.75f
                val ex = cx + r * 0.85f
                val ey = cy - r * 0.75f
                canvas.drawLine(sx, sy, ex, ey, stroke)
                val head = AnnotationGeometry.computeArrowHead(sx, sy, ex, ey, dp(1.8f))
                if (head != null) {
                    canvas.drawLine(ex, ey, head.leftX, head.leftY, stroke)
                    canvas.drawLine(ex, ey, head.rightX, head.rightY, stroke)
                }
            }
            Glyph.RECTANGLE -> {
                rect.set(cx - r * 0.85f, cy - r * 0.65f, cx + r * 0.85f, cy + r * 0.65f)
                canvas.drawRoundRect(rect, dp(2.5f), dp(2.5f), stroke)
            }
            Glyph.CIRCLE -> {
                rect.set(cx - r * 0.8f, cy - r * 0.8f, cx + r * 0.8f, cy + r * 0.8f)
                canvas.drawOval(rect, stroke)
            }
            Glyph.UNDO -> {
                rect.set(cx - r * 0.35f, cy - r * 0.3f, cx + r * 0.85f, cy + r * 0.8f)
                canvas.drawArc(rect, 270f, 180f, false, stroke)
                canvas.drawLine(cx + r * 0.25f, cy - r * 0.3f, cx - r * 0.75f, cy - r * 0.3f, stroke)
                canvas.drawLine(cx - r * 0.75f, cy - r * 0.3f, cx - r * 0.3f, cy - r * 0.75f, stroke)
                canvas.drawLine(cx - r * 0.75f, cy - r * 0.3f, cx - r * 0.3f, cy + r * 0.15f, stroke)
            }
            Glyph.REDO -> {
                rect.set(cx - r * 0.85f, cy - r * 0.3f, cx + r * 0.35f, cy + r * 0.8f)
                canvas.drawArc(rect, 270f, -180f, false, stroke)
                canvas.drawLine(cx - r * 0.25f, cy - r * 0.3f, cx + r * 0.75f, cy - r * 0.3f, stroke)
                canvas.drawLine(cx + r * 0.75f, cy - r * 0.3f, cx + r * 0.3f, cy - r * 0.75f, stroke)
                canvas.drawLine(cx + r * 0.75f, cy - r * 0.3f, cx + r * 0.3f, cy + r * 0.15f, stroke)
            }
            Glyph.CLEAR -> {
                canvas.drawLine(cx - r * 0.75f, cy - r * 0.45f, cx + r * 0.75f, cy - r * 0.45f, stroke)
                canvas.drawLine(cx - r * 0.3f, cy - r * 0.75f, cx + r * 0.3f, cy - r * 0.75f, stroke)
                path.reset()
                path.moveTo(cx - r * 0.55f, cy - r * 0.45f)
                path.lineTo(cx - r * 0.42f, cy + r * 0.82f)
                path.lineTo(cx + r * 0.42f, cy + r * 0.82f)
                path.lineTo(cx + r * 0.55f, cy - r * 0.45f)
                canvas.drawPath(path, stroke)
            }
            Glyph.SHOT -> {
                rect.set(cx - r * 0.85f, cy - r * 0.55f, cx + r * 0.85f, cy + r * 0.7f)
                canvas.drawRoundRect(rect, dp(2.5f), dp(2.5f), stroke)
                canvas.drawCircle(cx, cy + r * 0.08f, r * 0.32f, stroke)
                canvas.drawLine(cx - r * 0.3f, cy - r * 0.55f, cx - r * 0.15f, cy - r * 0.82f, stroke)
                canvas.drawLine(cx + r * 0.3f, cy - r * 0.55f, cx + r * 0.15f, cy - r * 0.82f, stroke)
                canvas.drawLine(cx - r * 0.15f, cy - r * 0.82f, cx + r * 0.15f, cy - r * 0.82f, stroke)
            }
            Glyph.PNG -> {
                canvas.drawLine(cx, cy - r * 0.8f, cx, cy + r * 0.3f, stroke)
                canvas.drawLine(cx, cy + r * 0.3f, cx - r * 0.45f, cy - r * 0.15f, stroke)
                canvas.drawLine(cx, cy + r * 0.3f, cx + r * 0.45f, cy - r * 0.15f, stroke)
                canvas.drawLine(cx - r * 0.8f, cy + r * 0.8f, cx + r * 0.8f, cy + r * 0.8f, stroke)
            }
            Glyph.MINIMIZE -> {
                canvas.drawLine(cx - r * 0.7f, cy + r * 0.1f, cx + r * 0.7f, cy + r * 0.1f, stroke)
            }
            Glyph.CLOSE -> {
                canvas.drawLine(cx - r * 0.65f, cy - r * 0.65f, cx + r * 0.65f, cy + r * 0.65f, stroke)
                canvas.drawLine(cx + r * 0.65f, cy - r * 0.65f, cx - r * 0.65f, cy + r * 0.65f, stroke)
            }
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/**
 * Circular color swatch with selection ring and subtle border so white/black swatches stay visible.
 */
@SuppressLint("ViewConstructor")
internal class ColorSwatchView(
    context: Context,
    var swatchColor: Int
) : View(context) {

    var swatchSelected: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isPickerButton: Boolean = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val oval = RectF()

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val outerR = minOf(width, height) * 0.46f

        if (swatchSelected) {
            ring.color = AnnotationGlassStyle.ACCENT_CYAN
            ring.strokeWidth = dp(2.0f)
            canvas.drawCircle(cx, cy, outerR, ring)
        }

        val innerR = outerR - dp(3.5f)
        if (isPickerButton) {
            // Subtle rainbow wheel ring indicating custom HSV picker
            val segs = 12
            ring.strokeWidth = dp(3.2f)
            oval.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
            for (i in 0 until segs) {
                ring.color = AnnotationPalette.hsvToArgb(i * (360f / segs), 0.9f, 1.0f)
                canvas.drawArc(oval, i * (360f / segs), 360f / segs + 1f, false, ring)
            }
            fill.color = swatchColor
            canvas.drawCircle(cx, cy, innerR - dp(3.2f), fill)
            ring.color = AnnotationGlassStyle.TEXT_PRIMARY
            ring.strokeWidth = dp(1.5f)
            canvas.drawLine(cx - dp(3.5f), cy, cx + dp(3.5f), cy, ring)
            canvas.drawLine(cx, cy - dp(3.5f), cx, cy + dp(3.5f), ring)
        } else {
            fill.color = swatchColor
            canvas.drawCircle(cx, cy, innerR, fill)
            ring.color = 0x55FFFFFF
            ring.strokeWidth = dp(1.0f)
            canvas.drawCircle(cx, cy, innerR, ring)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/**
 * Live circular brush-size preview dot reflecting the exact active tool width & color.
 */
@SuppressLint("ViewConstructor")
internal class BrushPreviewView(context: Context) : View(context) {
    var previewColor: Int = AnnotationGlassStyle.ACCENT_CYAN
        set(value) { field = value; invalidate() }
    var previewRadiusPx: Float = 8f
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x55FFFFFF
        strokeWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1f, resources.displayMetrics)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val maxR = minOf(width, height) * 0.44f
        val drawR = previewRadiusPx.coerceIn(2f, maxR)
        fill.color = previewColor
        canvas.drawCircle(cx, cy, drawR, fill)
        canvas.drawCircle(cx, cy, drawR, rim)
    }
}

/**
 * Smooth hardware-friendly gradient slider used inside the embedded HSV + Alpha custom color picker.
 */
@SuppressLint("ViewConstructor")
internal class ColorGradientSlider(
    context: Context,
    private val onFractionChanged: (Float) -> Unit
) : View(context) {

    var fraction: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private var colors: IntArray = intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED)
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
        val barH = dp(10f)
        val top = (height - barH) * 0.5f
        barRect.set(pad, top, width - pad, top + barH)
        canvas.drawRoundRect(barRect, barH * 0.5f, barH * 0.5f, barPaint)
        borderPaint.strokeWidth = dp(0.8f)
        canvas.drawRoundRect(barRect, barH * 0.5f, barH * 0.5f, borderPaint)

        val thumbX = pad + (width - pad * 2f) * fraction
        val thumbY = height * 0.5f
        val thumbR = dp(7.5f)
        canvas.drawCircle(thumbX, thumbY, thumbR, thumbFill)
        thumbRim.strokeWidth = dp(1.6f)
        canvas.drawCircle(thumbX, thumbY, thumbR, thumbRim)
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/**
 * Expandable Glassmorphism Floating Control Panel hosting all 8 tools, undo/redo/clear,
 * save screenshot / transparent PNG export, color swatches, embedded HSV+Alpha custom color picker,
 * brush-size slider + presets, Draw/Pass-Through toggle, Minimize, and Close.
 */
@SuppressLint("ViewConstructor")
internal class AnnotationToolbarPanel(
    context: Context,
    private val callbacks: Callbacks
) : LinearLayout(context) {

    interface Callbacks {
        fun onToggleDrawMode()
        fun onSelectTool(tool: AnnotationTool)
        fun onSelectColor(colorArgb: Int)
        fun onBrushSizeChanged(dpSize: Float)
        fun onUndo()
        fun onRedo()
        fun onClearAll()
        fun onSaveAnnotatedScreenshot()
        fun onExportTransparentPng()
        fun onMinimize()
        fun onClose()
    }

    private val toolButtons = LinkedHashMap<AnnotationTool, View>()
    private val toolGlyphs = LinkedHashMap<AnnotationTool, VectorGlyphView>()
    private val swatchViews = ArrayList<ColorSwatchView>()
    private val customPickerContainer: LinearLayout
    private val pickerButton: ColorSwatchView
    private val drawToggleBtn: TextView
    private val undoBtn: VectorGlyphView
    private val redoBtn: VectorGlyphView
    private val clearBtn: VectorGlyphView
    private val brushPreview: BrushPreviewView
    private val brushSizeLabel: TextView
    private val brushSeekBar: SeekBar
    private val hexLabel: TextView
    private val hueSlider: ColorGradientSlider
    private val satSlider: ColorGradientSlider
    private val valSlider: ColorGradientSlider
    private val alphaSlider: ColorGradientSlider
    private val toastLabel: TextView

    private var hsv = FloatArray(3)
    private var alphaChannel = 255
    private var lastEmittedColorArgb: Int? = null
    private var currentTool = AnnotationTool.PEN
    private var currentColor = AnnotationPalette.PRESET_COLORS[0]
    private var currentBrushDp = AnnotationPalette.DEFAULT_BRUSH_DP
    private var pickerVisible = false

    init {
        orientation = VERTICAL
        background = AnnotationGlassStyle.panelBackground(::dp)
        elevation = dp(12f)
        setPadding(dp(12f).toInt(), dp(10f).toInt(), dp(12f).toInt(), dp(10f).toInt())

        val initialHsv = AnnotationPalette.argbToHsv(currentColor)
        hsv = initialHsv

        // 1. Header: Title + Draw/Pass-Through Toggle + Minimize + Close
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        val title = TextView(context).apply {
            text = "DeepX Draw"
            setTextColor(AnnotationGlassStyle.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        drawToggleBtn = TextView(context).apply {
            text = "DRAW ON"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10f).toInt(), dp(5f).toInt(), dp(10f).toInt(), dp(5f).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6f).toInt()
            }
            setOnClickListener { callbacks.onToggleDrawMode() }
        }
        val minBtn = makeHeaderIconButton(VectorGlyphView.Glyph.MINIMIZE, AnnotationGlassStyle.TEXT_PRIMARY) {
            callbacks.onMinimize()
        }
        val closeBtn = makeHeaderIconButton(VectorGlyphView.Glyph.CLOSE, AnnotationGlassStyle.ACCENT_CORAL) {
            callbacks.onClose()
        }
        header.addView(title)
        header.addView(drawToggleBtn)
        header.addView(minBtn)
        header.addView(closeBtn)
        addView(header)

        addView(makeDivider())

        // 2. Scrollable Tool Row (all 8 tools)
        val toolScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        val toolRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (tool in AnnotationTool.entries) {
            val glyph = when (tool) {
                AnnotationTool.PEN -> VectorGlyphView.Glyph.PEN
                AnnotationTool.HIGHLIGHTER -> VectorGlyphView.Glyph.HIGHLIGHTER
                AnnotationTool.PENCIL -> VectorGlyphView.Glyph.PENCIL
                AnnotationTool.ERASER -> VectorGlyphView.Glyph.ERASER
                AnnotationTool.LINE -> VectorGlyphView.Glyph.LINE
                AnnotationTool.ARROW -> VectorGlyphView.Glyph.ARROW
                AnnotationTool.RECTANGLE -> VectorGlyphView.Glyph.RECTANGLE
                AnnotationTool.CIRCLE -> VectorGlyphView.Glyph.CIRCLE
            }
            val glyphView = VectorGlyphView(context, glyph).apply {
                layoutParams = LayoutParams(dp(22f).toInt(), dp(22f).toInt())
            }
            val cell = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                minimumWidth = dp(40f).toInt()
                minimumHeight = dp(38f).toInt()
                setPadding(dp(4f).toInt(), dp(3f).toInt(), dp(4f).toInt(), dp(3f).toInt())
                contentDescription = tool.displayName
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(4f).toInt()
                }
                addView(glyphView)
                setOnClickListener { callbacks.onSelectTool(tool) }
            }
            toolButtons[tool] = cell
            toolGlyphs[tool] = glyphView
            toolRow.addView(cell)
        }
        toolScroll.addView(toolRow)
        addView(toolScroll)

        // 3. Action Row: Undo / Redo / Clear / Save Shot / Export PNG
        val actionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(7f).toInt()
            }
        }
        undoBtn = VectorGlyphView(context, VectorGlyphView.Glyph.UNDO)
        redoBtn = VectorGlyphView(context, VectorGlyphView.Glyph.REDO)
        clearBtn = VectorGlyphView(context, VectorGlyphView.Glyph.CLEAR)
        actionRow.addView(wrapActionIcon(undoBtn, "Undo") { callbacks.onUndo() })
        actionRow.addView(wrapActionIcon(redoBtn, "Redo") { callbacks.onRedo() })
        actionRow.addView(wrapActionIcon(clearBtn, "Clear All") { callbacks.onClearAll() })

        val spacer = View(context).apply { layoutParams = LayoutParams(0, 1, 1f) }
        actionRow.addView(spacer)

        actionRow.addView(makeLabeledPill(VectorGlyphView.Glyph.SHOT, "Shot") {
            callbacks.onSaveAnnotatedScreenshot()
        }.apply {
            (layoutParams as LayoutParams).marginEnd = dp(5f).toInt()
        })
        actionRow.addView(makeLabeledPill(VectorGlyphView.Glyph.PNG, "PNG") {
            callbacks.onExportTransparentPng()
        })
        addView(actionRow)

        addView(makeDivider())

        // 4. Color Swatch Row + Custom Picker Trigger
        val colorScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        val colorRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (color in AnnotationPalette.PRESET_COLORS) {
            val swatch = ColorSwatchView(context, color).apply {
                layoutParams = LayoutParams(dp(28f).toInt(), dp(28f).toInt()).apply {
                    marginEnd = dp(5f).toInt()
                }
                setOnClickListener {
                    callbacks.onSelectColor(color)
                }
            }
            swatchViews.add(swatch)
            colorRow.addView(swatch)
        }
        pickerButton = ColorSwatchView(context, currentColor).apply {
            isPickerButton = true
            contentDescription = "Custom color picker"
            layoutParams = LayoutParams(dp(28f).toInt(), dp(28f).toInt())
            setOnClickListener {
                pickerVisible = !pickerVisible
                customPickerContainer.visibility = if (pickerVisible) VISIBLE else GONE
            }
        }
        colorRow.addView(pickerButton)
        colorScroll.addView(colorRow)
        addView(colorScroll)

        // 5. Embedded Custom HSV + Alpha Color Picker (collapsible)
        customPickerContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = GONE
            background = AnnotationGlassStyle.chipBackground(false, ::dp, radiusDp = 14f)
            setPadding(dp(10f).toInt(), dp(8f).toInt(), dp(10f).toInt(), dp(8f).toInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f).toInt()
            }
        }
        val pickerHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val pickerTitle = TextView(context).apply {
            text = "Custom Color"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(AnnotationGlassStyle.TEXT_MUTED)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        hexLabel = TextView(context).apply {
            text = AnnotationPalette.formatHex(currentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.MONOSPACE
            setTextColor(AnnotationGlassStyle.TEXT_PRIMARY)
        }
        pickerHeader.addView(pickerTitle)
        pickerHeader.addView(hexLabel)
        customPickerContainer.addView(pickerHeader)

        hueSlider = ColorGradientSlider(context) { f ->
            hsv[0] = f * 360f
            emitCustomColor()
        }.apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(24f).toInt())
        }
        satSlider = ColorGradientSlider(context) { f ->
            hsv[1] = f
            emitCustomColor()
        }.apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(24f).toInt())
        }
        valSlider = ColorGradientSlider(context) { f ->
            hsv[2] = f
            emitCustomColor()
        }.apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(24f).toInt())
        }
        alphaSlider = ColorGradientSlider(context) { f ->
            alphaChannel = (f * 255f).toInt().coerceIn(25, 255)
            emitCustomColor()
        }.apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(24f).toInt())
        }
        customPickerContainer.addView(makeSliderRow("H", hueSlider))
        customPickerContainer.addView(makeSliderRow("S", satSlider))
        customPickerContainer.addView(makeSliderRow("B", valSlider))
        customPickerContainer.addView(makeSliderRow("A", alphaSlider))
        addView(customPickerContainer)

        // 6. Brush Size Selector (Live Preview Dot + Slider + Value + Quick Presets)
        val brushRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f).toInt()
            }
        }
        brushPreview = BrushPreviewView(context).apply {
            layoutParams = LayoutParams(dp(26f).toInt(), dp(26f).toInt()).apply {
                marginEnd = dp(6f).toInt()
            }
        }
        val maxSlider = (AnnotationPalette.MAX_BRUSH_DP - AnnotationPalette.MIN_BRUSH_DP).toInt()
        brushSeekBar = SeekBar(context).apply {
            max = maxSlider
            progress = (currentBrushDp - AnnotationPalette.MIN_BRUSH_DP).toInt()
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val size = AnnotationPalette.MIN_BRUSH_DP + progress.toFloat()
                        callbacks.onBrushSizeChanged(size)
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        brushSizeLabel = TextView(context).apply {
            text = "${currentBrushDp.toInt()}dp"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.MONOSPACE
            setTextColor(AnnotationGlassStyle.TEXT_PRIMARY)
            minWidth = dp(34f).toInt()
            gravity = Gravity.END
        }
        brushRow.addView(brushPreview)
        brushRow.addView(brushSeekBar)
        brushRow.addView(brushSizeLabel)
        addView(brushRow)

        val presetRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4f).toInt()
            }
        }
        val labels = arrayOf("S", "M", "L", "XL")
        AnnotationPalette.BRUSH_PRESETS_DP.forEachIndexed { idx, presetDp ->
            val btn = TextView(context).apply {
                text = labels[idx]
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(AnnotationGlassStyle.TEXT_PRIMARY)
                gravity = Gravity.CENTER
                background = AnnotationGlassStyle.chipBackground(false, ::dp, radiusDp = 8f)
                setPadding(dp(8f).toInt(), dp(3f).toInt(), dp(8f).toInt(), dp(3f).toInt())
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < labels.lastIndex) marginEnd = dp(4f).toInt()
                }
                setOnClickListener { callbacks.onBrushSizeChanged(presetDp) }
            }
            presetRow.addView(btn)
        }
        addView(presetRow)

        // 7. Inline feedback toast inside the panel
        toastLabel = TextView(context).apply {
            text = ""
            visibility = GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(AnnotationGlassStyle.ACCENT_CYAN)
            gravity = Gravity.CENTER
            setPadding(dp(6f).toInt(), dp(5f).toInt(), dp(6f).toInt(), dp(1f).toInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        addView(toastLabel)

        syncPickerGradients()
        updateState(
            drawingEnabled = true,
            tool = currentTool,
            colorArgb = currentColor,
            brushDp = currentBrushDp,
            canUndo = false,
            canRedo = false,
            hasContent = false
        )
    }

    fun updateState(
        drawingEnabled: Boolean,
        tool: AnnotationTool,
        colorArgb: Int,
        brushDp: Float,
        canUndo: Boolean,
        canRedo: Boolean,
        hasContent: Boolean
    ) {
        currentTool = tool
        currentColor = colorArgb
        currentBrushDp = AnnotationPalette.clampBrushDp(brushDp)

        drawToggleBtn.text = if (drawingEnabled) "DRAW ON" else "TAP THRU"
        drawToggleBtn.setTextColor(
            if (drawingEnabled) AnnotationGlassStyle.ACCENT_GREEN else AnnotationGlassStyle.TEXT_MUTED
        )
        drawToggleBtn.background = AnnotationGlassStyle.pillBackground(
            active = drawingEnabled,
            activeColor = AnnotationGlassStyle.ACCENT_GREEN,
            dp = ::dp
        )

        for ((t, cell) in toolButtons) {
            val selected = t == tool
            cell.background = AnnotationGlassStyle.chipBackground(selected, ::dp, radiusDp = 12f)
            toolGlyphs[t]?.tintColor = if (selected) AnnotationGlassStyle.ACCENT_CYAN else AnnotationGlassStyle.TEXT_PRIMARY
        }

        val rgbMask = colorArgb and 0x00FFFFFF
        var matchedPreset = false
        for (sw in swatchViews) {
            val match = (sw.swatchColor and 0x00FFFFFF) == rgbMask && ((colorArgb ushr 24) and 0xFF) == 255
            sw.swatchSelected = match
            if (match) matchedPreset = true
        }
        pickerButton.swatchColor = colorArgb
        pickerButton.swatchSelected = !matchedPreset
        pickerButton.invalidate()

        if (lastEmittedColorArgb != colorArgb) {
            hsv = AnnotationPalette.argbToHsv(colorArgb)
            alphaChannel = (colorArgb ushr 24) and 0xFF
            lastEmittedColorArgb = null
        }
        syncPickerGradients()
        hexLabel.text = AnnotationPalette.formatHex(colorArgb, includeAlpha = alphaChannel < 255)

        val progress = (currentBrushDp - AnnotationPalette.MIN_BRUSH_DP).toInt()
        if (brushSeekBar.progress != progress) brushSeekBar.progress = progress
        brushSizeLabel.text = "${currentBrushDp.toInt()}dp"

        val previewPx = dp(currentBrushDp * tool.widthMultiplier()) * 0.5f
        brushPreview.previewRadiusPx = previewPx.coerceAtLeast(dp(2f))
        brushPreview.previewColor = if (tool.isEraser) {
            0x88FFFFFF.toInt()
        } else {
            AnnotationPalette.applyAlpha(colorArgb, tool.defaultAlphaMultiplier())
        }

        undoBtn.isEnabled = canUndo
        undoBtn.alpha = if (canUndo) 1f else 0.35f
        redoBtn.isEnabled = canRedo
        redoBtn.alpha = if (canRedo) 1f else 0.35f
        clearBtn.isEnabled = hasContent
        clearBtn.alpha = if (hasContent) 1f else 0.35f
    }

    fun showMessage(msg: String) {
        toastLabel.text = msg
        toastLabel.visibility = if (msg.isBlank()) GONE else VISIBLE
    }

    private fun emitCustomColor() {
        val next = AnnotationPalette.hsvToArgb(hsv[0], hsv[1], hsv[2], alphaChannel)
        lastEmittedColorArgb = next
        syncPickerGradients()
        hexLabel.text = AnnotationPalette.formatHex(next, includeAlpha = alphaChannel < 255)
        callbacks.onSelectColor(next)
    }

    private fun syncPickerGradients() {
        val noSat = AnnotationPalette.hsvToArgb(hsv[0], 0f, hsv[2], 255)
        val fullSat = AnnotationPalette.hsvToArgb(hsv[0], 1f, hsv[2], 255)
        val fullVal = AnnotationPalette.hsvToArgb(hsv[0], hsv[1], 1f, 255)
        val rgbZero = AnnotationPalette.hsvToArgb(hsv[0], hsv[1], hsv[2], 0)
        val rgbFull = AnnotationPalette.hsvToArgb(hsv[0], hsv[1], hsv[2], 255)

        hueSlider.fraction = hsv[0] / 360f
        satSlider.setGradientColors(noSat, fullSat)
        satSlider.fraction = hsv[1]
        valSlider.setGradientColors(Color.BLACK, fullVal)
        valSlider.fraction = hsv[2]
        alphaSlider.setGradientColors(rgbZero, rgbFull)
        alphaSlider.fraction = alphaChannel / 255f
    }

    private fun makeSliderRow(label: String, slider: ColorGradientSlider): LinearLayout =
        LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                typeface = Typeface.MONOSPACE
                setTextColor(AnnotationGlassStyle.TEXT_MUTED)
                minWidth = dp(14f).toInt()
            })
            addView(slider, LayoutParams(0, dp(22f).toInt(), 1f))
        }

    private fun makeHeaderIconButton(
        glyph: VectorGlyphView.Glyph,
        tint: Int,
        onClick: () -> Unit
    ): View {
        val gv = VectorGlyphView(context, glyph).apply {
            tintColor = tint
            layoutParams = LayoutParams(dp(18f).toInt(), dp(18f).toInt())
        }
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER
            minimumWidth = dp(30f).toInt()
            minimumHeight = dp(30f).toInt()
            background = AnnotationGlassStyle.chipBackground(false, ::dp, radiusDp = 10f)
            layoutParams = LayoutParams(dp(30f).toInt(), dp(30f).toInt()).apply {
                marginStart = dp(4f).toInt()
            }
            addView(gv)
            setOnClickListener { onClick() }
        }
    }

    private fun wrapActionIcon(view: VectorGlyphView, desc: String, onClick: () -> Unit): View {
        view.layoutParams = LayoutParams(dp(18f).toInt(), dp(18f).toInt())
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER
            contentDescription = desc
            background = AnnotationGlassStyle.chipBackground(false, ::dp, radiusDp = 10f)
            layoutParams = LayoutParams(dp(34f).toInt(), dp(32f).toInt()).apply {
                marginEnd = dp(4f).toInt()
            }
            addView(view)
            setOnClickListener { onClick() }
        }
    }

    private fun makeLabeledPill(glyph: VectorGlyphView.Glyph, label: String, onClick: () -> Unit): View =
        LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            background = AnnotationGlassStyle.chipBackground(false, ::dp, radiusDp = 10f)
            setPadding(dp(7f).toInt(), dp(4f).toInt(), dp(8f).toInt(), dp(4f).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(32f).toInt())
            addView(VectorGlyphView(context, glyph).apply {
                tintColor = AnnotationGlassStyle.ACCENT_CYAN
                layoutParams = LayoutParams(dp(16f).toInt(), dp(16f).toInt()).apply {
                    marginEnd = dp(4f).toInt()
                }
            })
            addView(TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTextColor(AnnotationGlassStyle.TEXT_PRIMARY)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            setOnClickListener { onClick() }
        }

    private fun makeDivider(): View = View(context).apply {
        setBackgroundColor(0x22BAE6FD)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1f).toInt().coerceAtLeast(1)).apply {
            topMargin = dp(7f).toInt()
            bottomMargin = dp(7f).toInt()
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}
