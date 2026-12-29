package ai.skydive.agent.overlay.annotation

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.os.Build
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View

/**
 * Hardware-accelerated drawing surface backed by a single reusable offscreen ARGB_8888 Bitmap.
 *
 * Performance & safety invariants:
 * - Committed strokes live in [backingBitmap] and are never re-rasterized on every frame.
 * - During finger/stylus drags, only the active in-progress stroke is rendered live on top.
 * - Eraser strokes use real PorterDuff.Mode.CLEAR against [backingBitmap] so underlying apps
 *   show cleanly through erased regions without painting opaque background color.
 * - When [drawingEnabled] is false, [onTouchEvent] immediately returns false.
 * - Rebuilds [backingBitmap] cleanly on screen rotation, preserving stroke aspect ratios.
 */
@SuppressLint("ViewConstructor")
class AnnotationCanvasView(
    context: Context,
    private val document: AnnotationDocument = AnnotationDocument()
) : View(context) {

    var activeTool: AnnotationTool = AnnotationTool.PEN
    var activeColorArgb: Int = AnnotationPalette.PRESET_COLORS[0]
    var brushSizeDp: Float = AnnotationPalette.DEFAULT_BRUSH_DP
        set(value) {
            field = AnnotationPalette.clampBrushDp(value)
        }

    var drawingEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (!value) cancelActiveStroke()
                invalidate()
            }
        }

    /** Optional listener invoked whenever undo/redo/clear/stroke-commit changes document state. */
    var onDocumentChanged: (() -> Unit)? = null

    /** Optional listener invoked when the user begins or ends an active ink stroke. */
    var onStrokeActivityChanged: ((active: Boolean) -> Unit)? = null

    private val renderer = AnnotationRenderer()

    private var backingBitmap: Bitmap? = null
    private var backingCanvas: Canvas? = null
    private var backingWidth = 0
    private var backingHeight = 0

    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeStrokeTool: AnnotationTool = AnnotationTool.PEN
    private var activeStrokeColor: Int = activeColorArgb
    private var activeStrokeWidthPx: Float = 0f
    private val activePoints = ArrayList<StrokePoint>(128)
    private var activeStrokePreview: AnnotationStroke? = null
    private var eraserCursorX = Float.NaN
    private var eraserCursorY = Float.NaN

    // Eraser guide ring (zero allocations in onDraw)
    private val eraserRingStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(1.6f)
        color = 0xE6FFFFFF.toInt()
    }
    private val eraserRingShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(3.0f)
        color = 0x66000000
    }

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
        setBackgroundColor(Color.TRANSPARENT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            isForceDarkAllowed = false
        }
    }

    val canUndo: Boolean get() = document.canUndo
    val canRedo: Boolean get() = document.canRedo
    val hasContent: Boolean get() = document.hasContent

    fun snapshotStrokes(): List<AnnotationStroke> = document.snapshotStrokes()

    fun undo(): Boolean {
        if (!document.undo()) return false
        rebuildBackingBitmap()
        invalidate()
        onDocumentChanged?.invoke()
        return true
    }

    fun redo(): Boolean {
        if (!document.redo()) return false
        rebuildBackingBitmap()
        invalidate()
        onDocumentChanged?.invoke()
        return true
    }

    fun clearAll(): Boolean {
        cancelActiveStroke()
        if (!document.clearAll()) return false
        clearBackingBitmap()
        invalidate()
        onDocumentChanged?.invoke()
        return true
    }

    /** Displays an animated in-progress AI/programmatic stroke without mutating undo history yet. */
    fun setExternalPreview(stroke: AnnotationStroke?) {
        activeStrokePreview = stroke
        invalidate()
    }

    /**
     * Converts a normalized (0..1000) stroke spec into view pixels and commits it cleanly
     * into the document history and reusable backing bitmap.
     */
    fun commitProgrammaticStroke(
        spec: NormalizedStrokeSpec,
        refWidth: Int = width,
        refHeight: Int = height
    ): Boolean {
        val w = refWidth.coerceAtLeast(1)
        val h = refHeight.coerceAtLeast(1)
        if (spec.normalizedPoints.isEmpty()) return false
        ensureBackingBitmap(w, h, forceRebuild = false)
        val pxPoints = spec.normalizedPoints.map { (nx, ny) ->
            StrokePoint(
                x = (nx.coerceIn(0f, 1000f) / 1000f) * w.toFloat(),
                y = (ny.coerceIn(0f, 1000f) / 1000f) * h.toFloat(),
                pressure = 1.0f,
                isStylus = false
            )
        }
        val stroke = AnnotationStroke(
            id = document.allocateId(),
            tool = spec.tool,
            colorArgb = spec.colorArgb,
            strokeWidthPx = dpToPx(AnnotationPalette.clampBrushDp(spec.brushDp)),
            points = pxPoints,
            sourceWidth = w,
            sourceHeight = h
        )
        document.addStroke(stroke)
        val bc = backingCanvas
        if (bc != null) {
            renderer.drawStroke(bc, stroke, backingWidth, backingHeight)
        } else {
            ensureBackingBitmap(w, h, forceRebuild = true)
        }
        activeStrokePreview = null
        invalidate()
        onDocumentChanged?.invoke()
        return true
    }

    fun buildPixelStroke(
        spec: NormalizedStrokeSpec,
        refWidth: Int = width,
        refHeight: Int = height,
        pointsOverride: List<StrokePoint>? = null
    ): AnnotationStroke {
        val w = refWidth.coerceAtLeast(1)
        val h = refHeight.coerceAtLeast(1)
        val pts = pointsOverride ?: spec.normalizedPoints.map { (nx, ny) ->
            StrokePoint(
                x = (nx.coerceIn(0f, 1000f) / 1000f) * w.toFloat(),
                y = (ny.coerceIn(0f, 1000f) / 1000f) * h.toFloat()
            )
        }
        return AnnotationStroke(
            id = 0L,
            tool = spec.tool,
            colorArgb = spec.colorArgb,
            strokeWidthPx = dpToPx(AnnotationPalette.clampBrushDp(spec.brushDp)),
            points = pts,
            sourceWidth = w,
            sourceHeight = h
        )
    }

    fun handleConfigurationChanged() {
        cancelActiveStroke()
        if (width > 0 && height > 0) {
            ensureBackingBitmap(width, height, forceRebuild = true)
            invalidate()
        }
    }

    fun release() {
        cancelActiveStroke()
        recycleBackingBitmap()
        document.resetCompletely()
        onDocumentChanged = null
        onStrokeActivityChanged = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (width > 0 && height > 0 && backingBitmap == null) {
            ensureBackingBitmap(width, height, forceRebuild = true)
        }
    }

    override fun onDetachedFromWindow() {
        cancelActiveStroke()
        recycleBackingBitmap()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        if (w != backingWidth || h != backingHeight || backingBitmap == null) {
            cancelActiveStroke()
            ensureBackingBitmap(w, h, forceRebuild = true)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!drawingEnabled || width <= 0 || height <= 0) return false
        ensureBackingBitmap(width, height, forceRebuild = false)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pointerIdx = event.actionIndex
                activePointerId = event.getPointerId(pointerIdx)
                val toolType = event.getToolType(pointerIdx)
                val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS
                val isStylusEraser = toolType == MotionEvent.TOOL_TYPE_ERASER

                activeStrokeTool = if (isStylusEraser) AnnotationTool.ERASER else activeTool
                activeStrokeColor = activeColorArgb
                activeStrokeWidthPx = dpToPx(brushSizeDp)
                activePoints.clear()

                val pressure = AnnotationGeometry.clampPressure(
                    event.getPressure(pointerIdx),
                    isStylus = isStylus || isStylusEraser
                )
                val x = event.getX(pointerIdx)
                val y = event.getY(pointerIdx)
                val firstPoint = StrokePoint(x, y, pressure, isStylus = isStylus)
                activePoints.add(firstPoint)
                updatePreviewStroke(firstPoint, firstPoint)

                if (activeStrokeTool.isEraser) {
                    eraserCursorX = x
                    eraserCursorY = y
                    drawIncrementalEraser(activePoints)
                }
                onStrokeActivityChanged?.invoke(true)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val pointerIdx = event.findPointerIndex(activePointerId)
                if (pointerIdx < 0) return true
                val toolType = event.getToolType(pointerIdx)
                val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS

                if (activeStrokeTool.isShape) {
                    val start = activePoints.firstOrNull() ?: return true
                    val end = StrokePoint(
                        x = event.getX(pointerIdx),
                        y = event.getY(pointerIdx),
                        pressure = 1.0f,
                        isStylus = isStylus
                    )
                    if (activePoints.size == 1) activePoints.add(end)
                    else activePoints[activePoints.lastIndex] = end
                    updatePreviewStroke(start, end)
                    invalidate()
                    return true
                }

                // Consume high-frequency historical events for silky curves (especially on 90/120Hz displays & styluses)
                val historySize = event.historySize
                var prev = activePoints.lastOrNull()
                val addedStartIdx = activePoints.size
                for (h in 0 until historySize) {
                    val hx = event.getHistoricalX(pointerIdx, h)
                    val hy = event.getHistoricalY(pointerIdx, h)
                    if (prev == null || AnnotationGeometry.shouldAppendPoint(prev.x, prev.y, hx, hy, minDistancePx = 2.0f)) {
                        val hp = AnnotationGeometry.clampPressure(
                            event.getHistoricalPressure(pointerIdx, h),
                            isStylus = isStylus
                        )
                        val pt = StrokePoint(hx, hy, hp, isStylus = isStylus)
                        activePoints.add(pt)
                        prev = pt
                    }
                }
                val cx = event.getX(pointerIdx)
                val cy = event.getY(pointerIdx)
                if (prev == null || AnnotationGeometry.shouldAppendPoint(prev.x, prev.y, cx, cy, minDistancePx = 2.0f)) {
                    val cp = AnnotationGeometry.clampPressure(
                        event.getPressure(pointerIdx),
                        isStylus = isStylus
                    )
                    activePoints.add(StrokePoint(cx, cy, cp, isStylus = isStylus))
                }

                if (activeStrokeTool.isEraser) {
                    eraserCursorX = cx
                    eraserCursorY = cy
                    if (activePoints.size > addedStartIdx) {
                        val from = (addedStartIdx - 1).coerceAtLeast(0)
                        drawIncrementalEraser(activePoints.subList(from, activePoints.size))
                    }
                } else {
                    activeStrokePreview = AnnotationStroke(
                        id = 0L,
                        tool = activeStrokeTool,
                        colorArgb = activeStrokeColor,
                        strokeWidthPx = activeStrokeWidthPx,
                        points = activePoints,
                        sourceWidth = width,
                        sourceHeight = height
                    )
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val upId = event.getPointerId(event.actionIndex)
                if (upId == activePointerId) {
                    commitActiveStroke()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                commitActiveStroke()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveStroke()
                return true
            }

            else -> return true
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = backingBitmap
        if (bmp != null && !bmp.isRecycled) {
            canvas.drawBitmap(bmp, 0f, 0f, null)
        }
        val preview = activeStrokePreview
        if (preview != null && !preview.tool.isEraser) {
            renderer.drawStroke(canvas, preview, width, height)
        }
        if (activeStrokeTool.isEraser && activePointerId != MotionEvent.INVALID_POINTER_ID &&
            eraserCursorX.isFinite() && eraserCursorY.isFinite()
        ) {
            val radius = (activeStrokeWidthPx * AnnotationTool.ERASER.widthMultiplier() * 0.5f).coerceAtLeast(dpToPx(6f))
            canvas.drawCircle(eraserCursorX, eraserCursorY, radius, eraserRingShadow)
            canvas.drawCircle(eraserCursorX, eraserCursorY, radius, eraserRingStroke)
        }
    }

    private fun updatePreviewStroke(start: StrokePoint, end: StrokePoint) {
        activeStrokePreview = AnnotationStroke(
            id = 0L,
            tool = activeStrokeTool,
            colorArgb = activeStrokeColor,
            strokeWidthPx = activeStrokeWidthPx,
            points = if (activeStrokeTool.isShape) listOf(start, end) else activePoints,
            sourceWidth = width,
            sourceHeight = height
        )
    }

    private fun drawIncrementalEraser(segment: List<StrokePoint>) {
        val bc = backingCanvas ?: return
        if (segment.isEmpty()) return
        val temp = AnnotationStroke(
            id = 0L,
            tool = AnnotationTool.ERASER,
            colorArgb = Color.TRANSPARENT,
            strokeWidthPx = activeStrokeWidthPx,
            points = segment,
            sourceWidth = width,
            sourceHeight = height
        )
        renderer.drawStroke(bc, temp, backingWidth, backingHeight)
    }

    private fun commitActiveStroke() {
        val wasActive = activePointerId != MotionEvent.INVALID_POINTER_ID
        if (!wasActive || activePoints.isEmpty()) {
            resetGestureState()
            return
        }

        val finalPoints = if (activeStrokeTool.isShape && activePoints.size == 1) {
            listOf(activePoints.first(), activePoints.first())
        } else {
            activePoints.toList()
        }

        val stroke = AnnotationStroke(
            id = document.allocateId(),
            tool = activeStrokeTool,
            colorArgb = activeStrokeColor,
            strokeWidthPx = activeStrokeWidthPx,
            points = finalPoints,
            sourceWidth = width,
            sourceHeight = height
        )

        val isUsefulShape = !stroke.tool.isShape ||
            AnnotationGeometry.shouldAppendPoint(
                finalPoints.first().x, finalPoints.first().y,
                finalPoints.last().x, finalPoints.last().y,
                minDistancePx = 4f
            )

        if (isUsefulShape) {
            document.addStroke(stroke)
            if (!stroke.tool.isEraser) {
                val bc = backingCanvas
                if (bc != null) {
                    renderer.drawStroke(bc, stroke, backingWidth, backingHeight)
                } else {
                    ensureBackingBitmap(width, height, forceRebuild = true)
                }
            }
            onDocumentChanged?.invoke()
        } else if (stroke.tool.isEraser) {
            rebuildBackingBitmap()
        }

        resetGestureState()
        onStrokeActivityChanged?.invoke(false)
        invalidate()
    }

    private fun cancelActiveStroke() {
        val wasEraser = activeStrokeTool.isEraser && activePointerId != MotionEvent.INVALID_POINTER_ID
        val hadGesture = activePointerId != MotionEvent.INVALID_POINTER_ID
        resetGestureState()
        if (wasEraser) {
            rebuildBackingBitmap()
        }
        if (hadGesture) {
            onStrokeActivityChanged?.invoke(false)
            invalidate()
        }
    }

    private fun resetGestureState() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activePoints.clear()
        activeStrokePreview = null
        eraserCursorX = Float.NaN
        eraserCursorY = Float.NaN
    }

    private fun ensureBackingBitmap(w: Int, h: Int, forceRebuild: Boolean) {
        if (w <= 0 || h <= 0) return
        val needAlloc = backingBitmap == null || backingBitmap?.isRecycled == true ||
            backingWidth != w || backingHeight != h
        if (needAlloc) {
            recycleBackingBitmap()
            val bmp = try {
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            } catch (_: OutOfMemoryError) {
                return
            }
            backingBitmap = bmp
            backingCanvas = Canvas(bmp)
            backingWidth = w
            backingHeight = h
            rebuildBackingBitmap()
        } else if (forceRebuild) {
            rebuildBackingBitmap()
        }
    }

    private fun clearBackingBitmap() {
        backingCanvas?.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
    }

    private fun rebuildBackingBitmap() {
        val bc = backingCanvas ?: return
        bc.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val snapshot = document.snapshotStrokes()
        if (snapshot.isNotEmpty()) {
            renderer.drawAll(bc, snapshot, backingWidth, backingHeight)
        }
    }

    private fun recycleBackingBitmap() {
        val old = backingBitmap
        backingBitmap = null
        backingCanvas = null
        backingWidth = 0
        backingHeight = 0
        if (old != null && !old.isRecycled) {
            old.recycle()
        }
    }

    private fun dpToPx(dp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics)
}
