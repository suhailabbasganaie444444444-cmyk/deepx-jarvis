package ai.skydive.agent.overlay.annotation

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.os.Build
import android.util.TypedValue
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Studio-grade hardware-accelerated drawing canvas supporting:
 * - Single reusable backing ARGB_8888 Bitmap at 1.0x zoom (zero per-frame stroke rebuilds)
 * - Crisp vector Matrix rendering when pinched to 1.03x..4.0x zoom (razor-sharp strokes at any zoom)
 * - Fountain pen (velocity + pressure), Ballpoint, Textured Pencil (tilt + pressure), Highlighter
 * - Dual Eraser modes: PIXEL (PorterDuff.Mode.CLEAR) and STROKE (whole-object delete)
 * - Full Lasso selection with live dashed bounds, move, corner resize, duplicate, recolor, delete
 * - Stylus pressure/tilt smoothing, flip-to-erase, OS FLAG_CANCELED & contact-area palm rejection
 */
@SuppressLint("ViewConstructor")
class AnnotationCanvasView(
    context: Context,
    private val document: AnnotationDocument = AnnotationDocument()
) : View(context) {

    var activeTool: AnnotationTool = AnnotationTool.BALLPOINT_PEN
        set(value) {
            if (field != value) {
                if (!value.isSelection) clearSelection()
                field = value
                invalidate()
            }
        }

    var activeColorArgb: Int = AnnotationPalette.PRESET_COLORS[1]
    var brushSizeDp: Float = AnnotationPalette.DEFAULT_BRUSH_DP
        set(value) {
            field = AnnotationPalette.clampBrushDp(value)
        }
    var strokeOpacity: Float = 1.0f
        set(value) {
            field = AnnotationPalette.clampOpacity(value)
        }

    var eraserMode: EraserMode = EraserMode.PIXEL
    var palmRejectionMode: PalmRejectionMode = PalmRejectionMode.AUTO
    var stylusDetectedInSession: Boolean = false
        private set

    var hideInkTemporarily: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var drawingEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (!value) {
                    cancelActiveGesture()
                    clearSelection()
                }
                invalidate()
            }
        }

    var onDocumentChanged: (() -> Unit)? = null
    var onStrokeActivityChanged: ((active: Boolean) -> Unit)? = null
    var onSelectionChanged: ((count: Int) -> Unit)? = null
    var onZoomChanged: ((scale: Float) -> Unit)? = null
    var onStylusDetected: (() -> Unit)? = null

    private val renderer = AnnotationRenderer()

    private var backingBitmap: Bitmap? = null
    private var backingCanvas: Canvas? = null
    private var backingWidth = 0
    private var backingHeight = 0

    // Zoom & pan state (screen -> world transform)
    var zoomScale: Float = 1.0f
        private set
    private var panX = 0f
    private var panY = 0f
    private val viewMatrix = Matrix()
    private val invMatrix = Matrix()
    private val ptScratch = FloatArray(2)
    private var isPinching = false
    private var lastPanFocusX = 0f
    private var lastPanFocusY = 0f

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isPinching = true
                cancelActiveStrokeOnly()
                lastPanFocusX = detector.focusX
                lastPanFocusY = detector.focusY
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val prevScale = zoomScale
                val nextScale = (zoomScale * detector.scaleFactor).coerceIn(1.0f, 4.0f)
                val appliedFactor = nextScale / prevScale
                val fx = detector.focusX
                val fy = detector.focusY

                panX = fx - (fx - panX) * appliedFactor + (fx - lastPanFocusX)
                panY = fy - (fy - panY) * appliedFactor + (fy - lastPanFocusY)
                zoomScale = nextScale
                lastPanFocusX = fx
                lastPanFocusY = fy
                clampPan()
                rebuildMatrices()
                onZoomChanged?.invoke(zoomScale)
                invalidate()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                isPinching = false
                if (zoomScale <= 1.03f) {
                    resetZoom()
                }
            }
        }
    )

    // Active drawing gesture state
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeGestureIsStylus = false
    private var activeStrokeTool: AnnotationTool = AnnotationTool.BALLPOINT_PEN
    private var activeStrokeColor: Int = activeColorArgb
    private var activeStrokeOpacity: Float = 1.0f
    private var activeStrokeWidthPx: Float = 0f
    private var smoothedPressure: Float = 1.0f
    private val activePoints = ArrayList<StrokePoint>(192)
    private var activeStrokePreview: AnnotationStroke? = null
    private var eraserCursorX = Float.NaN
    private var eraserCursorY = Float.NaN
    private val strokeEraserHits = LinkedHashSet<Long>()

    // Lasso selection & interactive transform state
    private val selectedIds = LinkedHashSet<Long>()
    private var selectionBounds: AnnotationGeometry.Bounds? = null
    private var lassoMode: LassoDragMode = LassoDragMode.NONE
    private var dragStartWorldX = 0f
    private var dragStartWorldY = 0f
    private var liveDragDx = 0f
    private var liveDragDy = 0f
    private var liveScale = 1f
    private var scalePivotX = 0f
    private var scalePivotY = 0f
    private var scaleStartDist = 1f
    private var dashPhase = 0f

    private enum class LassoDragMode { NONE, LOOPING, MOVING, SCALING }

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
    private val palmThresholdPx: Float by lazy { dpToPx(44f) }
    private val handleRadiusPx: Float by lazy { dpToPx(8f) }

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
        setBackgroundColor(Color.TRANSPARENT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            isForceDarkAllowed = false
        }
        rebuildMatrices()
    }

    val canUndo: Boolean get() = document.canUndo
    val canRedo: Boolean get() = document.canRedo
    val hasContent: Boolean get() = document.hasContent
    val selectionCount: Int get() = selectedIds.size
    val hasSelection: Boolean get() = selectedIds.isNotEmpty()

    fun snapshotStrokes(): List<AnnotationStroke> = document.snapshotStrokes()

    fun resetZoom() {
        zoomScale = 1.0f
        panX = 0f
        panY = 0f
        rebuildMatrices()
        onZoomChanged?.invoke(1.0f)
        invalidate()
    }

    fun clearSelection() {
        if (selectedIds.isEmpty() && lassoMode == LassoDragMode.NONE) return
        selectedIds.clear()
        selectionBounds = null
        lassoMode = LassoDragMode.NONE
        liveDragDx = 0f
        liveDragDy = 0f
        liveScale = 1f
        onSelectionChanged?.invoke(0)
        invalidate()
    }

    fun selectAll() {
        selectedIds.clear()
        selectedIds.addAll(document.allNonEraserIds())
        recomputeSelectionBounds()
        onSelectionChanged?.invoke(selectedIds.size)
        invalidate()
    }

    fun deleteSelection(): Boolean {
        if (selectedIds.isEmpty()) return false
        val removed = document.removeStrokes(selectedIds.toSet())
        if (removed) {
            clearSelection()
            rebuildBackingBitmap()
            onDocumentChanged?.invoke()
        }
        return removed
    }

    fun duplicateSelection(): Boolean {
        if (selectedIds.isEmpty() || width <= 0 || height <= 0) return false
        val offset = dpToPx(24f)
        val newIds = document.duplicateStrokes(selectedIds.toSet(), offset, offset, width, height)
        if (newIds.isEmpty()) return false
        selectedIds.clear()
        selectedIds.addAll(newIds)
        recomputeSelectionBounds()
        rebuildBackingBitmap()
        onSelectionChanged?.invoke(selectedIds.size)
        onDocumentChanged?.invoke()
        return true
    }

    fun recolorSelection(colorArgb: Int): Boolean {
        if (selectedIds.isEmpty()) return false
        val changed = document.recolorStrokes(selectedIds.toSet(), colorArgb)
        if (changed) {
            rebuildBackingBitmap()
            onDocumentChanged?.invoke()
        }
        return changed
    }

    fun undo(): Boolean {
        clearSelection()
        if (!document.undo()) return false
        rebuildBackingBitmap()
        invalidate()
        onDocumentChanged?.invoke()
        return true
    }

    fun redo(): Boolean {
        clearSelection()
        if (!document.redo()) return false
        rebuildBackingBitmap()
        invalidate()
        onDocumentChanged?.invoke()
        return true
    }

    fun clearAll(): Boolean {
        cancelActiveGesture()
        clearSelection()
        if (!document.clearAll()) return false
        clearBackingBitmap()
        invalidate()
        onDocumentChanged?.invoke()
        return true
    }

    fun setExternalPreview(stroke: AnnotationStroke?) {
        activeStrokePreview = stroke
        invalidate()
    }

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
                isStylus = false,
                timestampMs = System.currentTimeMillis()
            )
        }
        val stroke = AnnotationStroke(
            id = document.allocateId(),
            tool = spec.tool,
            colorArgb = spec.colorArgb,
            strokeWidthPx = dpToPx(AnnotationPalette.clampBrushDp(spec.brushDp)),
            points = pxPoints,
            sourceWidth = w,
            sourceHeight = h,
            opacity = AnnotationPalette.clampOpacity(spec.opacity),
            componentTag = spec.componentTag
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
            sourceHeight = h,
            opacity = AnnotationPalette.clampOpacity(spec.opacity),
            componentTag = spec.componentTag
        )
    }

    fun handleConfigurationChanged() {
        cancelActiveGesture()
        clearSelection()
        resetZoom()
        if (width > 0 && height > 0) {
            ensureBackingBitmap(width, height, forceRebuild = true)
            invalidate()
        }
    }

    fun release() {
        cancelActiveGesture()
        clearSelection()
        recycleBackingBitmap()
        renderer.release()
        document.resetCompletely()
        onDocumentChanged = null
        onStrokeActivityChanged = null
        onSelectionChanged = null
        onZoomChanged = null
        onStylusDetected = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (width > 0 && height > 0 && backingBitmap == null) {
            ensureBackingBitmap(width, height, forceRebuild = true)
        }
    }

    override fun onDetachedFromWindow() {
        cancelActiveGesture()
        recycleBackingBitmap()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        clampPan()
        rebuildMatrices()
        if (w != backingWidth || h != backingHeight || backingBitmap == null) {
            cancelActiveGesture()
            ensureBackingBitmap(w, h, forceRebuild = true)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!drawingEnabled || width <= 0 || height <= 0) return false
        ensureBackingBitmap(width, height, forceRebuild = false)

        // Android 13+ native OS palm cancellation
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            (event.flags and MotionEvent.FLAG_CANCELED) != 0
        ) {
            cancelActiveGesture()
            return true
        }

        // Feed pinch-to-zoom detector whenever >= 2 fingers (never hijack an active stylus stroke!)
        val hasStylusPointer = (0 until event.pointerCount).any {
            val t = event.getToolType(it)
            t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
        }
        if (hasStylusPointer && !stylusDetectedInSession) {
            stylusDetectedInSession = true
            onStylusDetected?.invoke()
        }
        if (!activeGestureIsStylus && (event.pointerCount >= 2 || isPinching)) {
            scaleDetector.onTouchEvent(event)
            if (isPinching || event.pointerCount >= 2) {
                return true
            }
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val idx = event.actionIndex
                val toolType = event.getToolType(idx)
                val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS
                val isStylusEraser = toolType == MotionEvent.TOOL_TYPE_ERASER

                // Palm rejection gating
                if (!isStylus && !isStylusEraser) {
                    if (palmRejectionMode == PalmRejectionMode.STYLUS_ONLY) return false
                    if (palmRejectionMode == PalmRejectionMode.AUTO &&
                        AnnotationGeometry.isLikelyPalmContact(
                            event.getTouchMajor(idx),
                            event.getTouchMinor(idx),
                            palmThresholdPx
                        )
                    ) {
                        return false
                    }
                }

                activePointerId = event.getPointerId(idx)
                activeGestureIsStylus = isStylus || isStylusEraser
                val (wx, wy) = screenToWorld(event.getX(idx), event.getY(idx))

                // Interactive Lasso handle/move checks
                if (activeTool.isSelection && selectedIds.isNotEmpty()) {
                    val b = selectionBounds
                    if (b != null) {
                        val hitPad = handleRadiusPx * 1.9f / zoomScale
                        val isCorner = listOf(
                            b.left to b.top,
                            b.right to b.top,
                            b.left to b.bottom,
                            b.right to b.bottom
                        ).any { (cx, cy) -> hypot((wx - cx).toDouble(), (wy - cy).toDouble()) <= hitPad }
                        if (isCorner) {
                            lassoMode = LassoDragMode.SCALING
                            scalePivotX = b.centerX
                            scalePivotY = b.centerY
                            scaleStartDist = hypot((wx - scalePivotX).toDouble(), (wy - scalePivotY).toDouble()).toFloat().coerceAtLeast(16f)
                            liveScale = 1f
                            onStrokeActivityChanged?.invoke(true)
                            return true
                        }
                        if (b.contains(wx, wy, pad = dpToPx(8f) / zoomScale)) {
                            lassoMode = LassoDragMode.MOVING
                            dragStartWorldX = wx
                            dragStartWorldY = wy
                            liveDragDx = 0f
                            liveDragDy = 0f
                            onStrokeActivityChanged?.invoke(true)
                            return true
                        }
                    }
                    clearSelection()
                }

                activeStrokeTool = if (isStylusEraser) AnnotationTool.ERASER else activeTool
                activeStrokeColor = activeColorArgb
                activeStrokeOpacity = strokeOpacity
                activeStrokeWidthPx = dpToPx(brushSizeDp)
                activePoints.clear()
                strokeEraserHits.clear()

                val rawP = AnnotationGeometry.clampPressure(event.getPressure(idx), isStylus = isStylus || isStylusEraser)
                smoothedPressure = rawP
                val tilt = runCatching { event.getAxisValue(MotionEvent.AXIS_TILT, idx) }.getOrDefault(0f)
                val firstPt = StrokePoint(wx, wy, rawP, isStylus = isStylus, timestampMs = event.eventTime, tiltRad = tilt)
                activePoints.add(firstPt)

                if (activeStrokeTool.isSelection) {
                    lassoMode = LassoDragMode.LOOPING
                } else if (activeStrokeTool.isEraser) {
                    eraserCursorX = wx
                    eraserCursorY = wy
                    if (eraserMode == EraserMode.STROKE) {
                        sweepStrokeEraser(wx, wy)
                    } else if (zoomScale <= 1.03f) {
                        drawIncrementalPixelEraser(activePoints)
                    }
                }
                updateActivePreview(firstPt, firstPt)
                onStrokeActivityChanged?.invoke(true)
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // If stylus is active, silently reject resting palm/finger touches!
                if (activeGestureIsStylus) {
                    return true
                }
                // Otherwise let ScaleGestureDetector handle 2-finger pinch/pan
                cancelActiveStrokeOnly()
                scaleDetector.onTouchEvent(event)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val toolType = event.getToolType(idx)
                val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS

                if (!activeGestureIsStylus && palmRejectionMode == PalmRejectionMode.AUTO &&
                    event.pointerCount == 1 && !activeStrokeTool.isSelection &&
                    AnnotationGeometry.isLikelyPalmContact(
                        event.getTouchMajor(idx),
                        event.getTouchMinor(idx),
                        palmThresholdPx * 1.15f
                    )
                ) {
                    cancelActiveGesture()
                    return true
                }

                val (wx, wy) = screenToWorld(event.getX(idx), event.getY(idx))

                if (lassoMode == LassoDragMode.MOVING) {
                    liveDragDx = wx - dragStartWorldX
                    liveDragDy = wy - dragStartWorldY
                    invalidate()
                    return true
                }
                if (lassoMode == LassoDragMode.SCALING) {
                    val curDist = hypot((wx - scalePivotX).toDouble(), (wy - scalePivotY).toDouble()).toFloat()
                    liveScale = (curDist / scaleStartDist).coerceIn(0.25f, 4.0f)
                    invalidate()
                    return true
                }

                if (activeStrokeTool.isShape) {
                    val start = activePoints.firstOrNull() ?: return true
                    var endX = wx
                    var endY = wy
                    if (activeStrokeTool == AnnotationTool.LINE) {
                        val snapped = AnnotationGeometry.snapLineAngle(start.x, start.y, wx, wy)
                        endX = snapped.first
                        endY = snapped.second
                    }
                    val end = StrokePoint(endX, endY, 1.0f, isStylus = isStylus, timestampMs = event.eventTime)
                    if (activePoints.size == 1) activePoints.add(end)
                    else activePoints[activePoints.lastIndex] = end
                    updateActivePreview(start, end)
                    invalidate()
                    return true
                }

                val minStep = (1.6f / zoomScale).coerceAtLeast(0.6f)
                var prev = activePoints.lastOrNull()
                val addedStartIdx = activePoints.size
                for (h in 0 until event.historySize) {
                    val (hx, hy) = screenToWorld(event.getHistoricalX(idx, h), event.getHistoricalY(idx, h))
                    if (prev == null || AnnotationGeometry.shouldAppendPoint(prev.x, prev.y, hx, hy, minStep)) {
                        val hpRaw = AnnotationGeometry.clampPressure(event.getHistoricalPressure(idx, h), isStylus = isStylus)
                        smoothedPressure = smoothedPressure * 0.55f + hpRaw * 0.45f
                        val hTilt = runCatching { event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, idx, h) }.getOrDefault(0f)
                        val pt = StrokePoint(hx, hy, smoothedPressure, isStylus = isStylus, timestampMs = event.getHistoricalEventTime(h), tiltRad = hTilt)
                        activePoints.add(pt)
                        prev = pt
                        if (activeStrokeTool.isEraser && eraserMode == EraserMode.STROKE) {
                            sweepStrokeEraser(hx, hy)
                        }
                    }
                }
                if (prev == null || AnnotationGeometry.shouldAppendPoint(prev.x, prev.y, wx, wy, minStep)) {
                    val cpRaw = AnnotationGeometry.clampPressure(event.getPressure(idx), isStylus = isStylus)
                    smoothedPressure = smoothedPressure * 0.55f + cpRaw * 0.45f
                    val cTilt = runCatching { event.getAxisValue(MotionEvent.AXIS_TILT, idx) }.getOrDefault(0f)
                    activePoints.add(StrokePoint(wx, wy, smoothedPressure, isStylus = isStylus, timestampMs = event.eventTime, tiltRad = cTilt))
                    if (activeStrokeTool.isEraser && eraserMode == EraserMode.STROKE) {
                        sweepStrokeEraser(wx, wy)
                    }
                }

                if (activeStrokeTool.isEraser) {
                    eraserCursorX = wx
                    eraserCursorY = wy
                    if (eraserMode == EraserMode.PIXEL && zoomScale <= 1.03f && activePoints.size > addedStartIdx) {
                        val from = (addedStartIdx - 1).coerceAtLeast(0)
                        drawIncrementalPixelEraser(activePoints.subList(from, activePoints.size))
                    }
                } else {
                    activeStrokePreview = AnnotationStroke(
                        id = 0L,
                        tool = activeStrokeTool,
                        colorArgb = activeStrokeColor,
                        strokeWidthPx = activeStrokeWidthPx,
                        points = activePoints,
                        sourceWidth = width,
                        sourceHeight = height,
                        opacity = activeStrokeOpacity
                    )
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val upId = event.getPointerId(event.actionIndex)
                if (upId == activePointerId) {
                    finishActiveGesture()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                finishActiveGesture()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveGesture()
                return true
            }

            else -> return true
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (hideInkTemporarily) return

        canvas.save()
        canvas.concat(viewMatrix)

        val isZoomed = zoomScale > 1.03f
        val movingSelected = lassoMode == LassoDragMode.MOVING || lassoMode == LassoDragMode.SCALING

        if (!isZoomed && !movingSelected) {
            // Fast path: blit single cached offscreen Bitmap
            val bmp = backingBitmap
            if (bmp != null && !bmp.isRecycled) {
                canvas.drawBitmap(bmp, 0f, 0f, null)
            }
        } else {
            // Crisp vector path when zoomed or transforming a Lasso selection
            val strokes = document.snapshotStrokes()
            if (movingSelected && selectedIds.isNotEmpty()) {
                renderer.drawAll(canvas, strokes, width, height, excludeIds = selectedIds)
                canvas.save()
                if (lassoMode == LassoDragMode.MOVING) {
                    canvas.translate(liveDragDx, liveDragDy)
                } else {
                    canvas.scale(liveScale, liveScale, scalePivotX, scalePivotY)
                }
                for (s in strokes) {
                    if (s.id in selectedIds) renderer.drawStroke(canvas, s, width, height)
                }
                canvas.restore()
            } else {
                renderer.drawAll(canvas, strokes, width, height)
            }
        }

        // Live active stroke preview on top
        val preview = activeStrokePreview
        if (preview != null && !(preview.tool.isEraser && eraserMode == EraserMode.STROKE)) {
            if (!preview.tool.isEraser) {
                renderer.drawStroke(canvas, preview, width, height)
            }
        }

        // Lasso selection box & resize handles
        if (selectedIds.isNotEmpty()) {
            val base = selectionBounds
            if (base != null) {
                val displayBounds = when (lassoMode) {
                    LassoDragMode.MOVING -> AnnotationGeometry.Bounds(
                        base.left + liveDragDx, base.top + liveDragDy,
                        base.right + liveDragDx, base.bottom + liveDragDy
                    )
                    LassoDragMode.SCALING -> AnnotationGeometry.Bounds(
                        scalePivotX + (base.left - scalePivotX) * liveScale,
                        scalePivotY + (base.top - scalePivotY) * liveScale,
                        scalePivotX + (base.right - scalePivotX) * liveScale,
                        scalePivotY + (base.bottom - scalePivotY) * liveScale
                    )
                    else -> base
                }
                renderer.drawSelectionOverlay(canvas, displayBounds, handleRadiusPx / zoomScale, dashPhase)
            }
        }

        // Eraser live diameter ring
        if (activeStrokeTool.isEraser && activePointerId != MotionEvent.INVALID_POINTER_ID &&
            eraserCursorX.isFinite() && eraserCursorY.isFinite()
        ) {
            val radius = (activeStrokeWidthPx * 0.5f).coerceAtLeast(dpToPx(6f)) / zoomScale.coerceAtLeast(1f)
            eraserRingStroke.strokeWidth = dpToPx(1.6f) / zoomScale
            eraserRingShadow.strokeWidth = dpToPx(3.0f) / zoomScale
            canvas.drawCircle(eraserCursorX, eraserCursorY, radius, eraserRingShadow)
            canvas.drawCircle(eraserCursorX, eraserCursorY, radius, eraserRingStroke)
        }

        canvas.restore()
    }

    private fun sweepStrokeEraser(wx: Float, wy: Float) {
        val radius = (activeStrokeWidthPx * 0.5f).coerceAtLeast(dpToPx(8f))
        val hits = document.hitTestStrokeIds(wx, wy, radius, width, height)
        if (hits.isNotEmpty()) {
            strokeEraserHits.addAll(hits)
            document.removeStrokes(hits)
            rebuildBackingBitmap()
            onDocumentChanged?.invoke()
        }
    }

    private fun finishActiveGesture() {
        if (lassoMode == LassoDragMode.MOVING) {
            val committed = document.transformStrokes(
                selectedIds.toSet(), liveDragDx, liveDragDy, scale = 1f, viewW = width, viewH = height
            )
            lassoMode = LassoDragMode.NONE
            liveDragDx = 0f
            liveDragDy = 0f
            if (committed) {
                recomputeSelectionBounds()
                rebuildBackingBitmap()
                onDocumentChanged?.invoke()
            }
            resetPointerState()
            onStrokeActivityChanged?.invoke(false)
            invalidate()
            return
        }
        if (lassoMode == LassoDragMode.SCALING) {
            val committed = document.transformStrokes(
                selectedIds.toSet(), 0f, 0f, scale = liveScale, pivotX = scalePivotX, pivotY = scalePivotY,
                viewW = width, viewH = height
            )
            lassoMode = LassoDragMode.NONE
            liveScale = 1f
            if (committed) {
                recomputeSelectionBounds()
                rebuildBackingBitmap()
                onDocumentChanged?.invoke()
            }
            resetPointerState()
            onStrokeActivityChanged?.invoke(false)
            invalidate()
            return
        }
        if (lassoMode == LassoDragMode.LOOPING) {
            val poly = activePoints.map { it.x to it.y }
            selectedIds.clear()
            selectedIds.addAll(document.selectStrokeIdsInLasso(poly, width, height))
            lassoMode = LassoDragMode.NONE
            recomputeSelectionBounds()
            onSelectionChanged?.invoke(selectedIds.size)
            resetPointerState()
            onStrokeActivityChanged?.invoke(false)
            invalidate()
            return
        }

        if (activeStrokeTool.isEraser && eraserMode == EraserMode.STROKE) {
            resetPointerState()
            onStrokeActivityChanged?.invoke(false)
            invalidate()
            return
        }

        commitActiveStroke()
    }

    private fun commitActiveStroke() {
        if (activePointerId == MotionEvent.INVALID_POINTER_ID || activePoints.isEmpty()) {
            resetPointerState()
            return
        }
        val finalPoints = if (activeStrokeTool.isShape && activePoints.size == 1) {
            listOf(activePoints.first(), activePoints.first())
        } else {
            activePoints.toList()
        }
        val isUsefulShape = !activeStrokeTool.isShape ||
            AnnotationGeometry.shouldAppendPoint(
                finalPoints.first().x, finalPoints.first().y,
                finalPoints.last().x, finalPoints.last().y,
                minDistancePx = 4f
            )

        if (isUsefulShape) {
            val stroke = AnnotationStroke(
                id = document.allocateId(),
                tool = activeStrokeTool,
                colorArgb = activeStrokeColor,
                strokeWidthPx = activeStrokeWidthPx,
                points = finalPoints,
                sourceWidth = width,
                sourceHeight = height,
                opacity = activeStrokeOpacity
            )
            document.addStroke(stroke)
            if (!stroke.tool.isEraser) {
                val bc = backingCanvas
                if (bc != null) {
                    renderer.drawStroke(bc, stroke, backingWidth, backingHeight)
                } else {
                    ensureBackingBitmap(width, height, forceRebuild = true)
                }
            } else if (zoomScale > 1.03f) {
                rebuildBackingBitmap()
            }
            onDocumentChanged?.invoke()
        } else if (activeStrokeTool.isEraser) {
            rebuildBackingBitmap()
        }

        resetPointerState()
        onStrokeActivityChanged?.invoke(false)
        invalidate()
    }

    private fun cancelActiveStrokeOnly() {
        val wasPixelEraser = activeStrokeTool.isEraser && eraserMode == EraserMode.PIXEL &&
            activePointerId != MotionEvent.INVALID_POINTER_ID
        val hadGesture = activePointerId != MotionEvent.INVALID_POINTER_ID
        resetPointerState()
        if (wasPixelEraser) rebuildBackingBitmap()
        if (hadGesture) {
            onStrokeActivityChanged?.invoke(false)
            invalidate()
        }
    }

    private fun cancelActiveGesture() {
        lassoMode = LassoDragMode.NONE
        liveDragDx = 0f
        liveDragDy = 0f
        liveScale = 1f
        cancelActiveStrokeOnly()
    }

    private fun resetPointerState() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeGestureIsStylus = false
        activePoints.clear()
        activeStrokePreview = null
        eraserCursorX = Float.NaN
        eraserCursorY = Float.NaN
        strokeEraserHits.clear()
    }

    private fun updateActivePreview(start: StrokePoint, end: StrokePoint) {
        activeStrokePreview = AnnotationStroke(
            id = 0L,
            tool = activeStrokeTool,
            colorArgb = activeStrokeColor,
            strokeWidthPx = activeStrokeWidthPx,
            points = if (activeStrokeTool.isShape) listOf(start, end) else activePoints,
            sourceWidth = width,
            sourceHeight = height,
            opacity = activeStrokeOpacity
        )
    }

    private fun drawIncrementalPixelEraser(segment: List<StrokePoint>) {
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

    private fun recomputeSelectionBounds() {
        if (selectedIds.isEmpty()) {
            selectionBounds = null
            return
        }
        val selected = document.snapshotStrokes().filter { it.id in selectedIds }
        selectionBounds = AnnotationGeometry.computeStrokesBounds(selected, width, height)?.let { b ->
            val pad = dpToPx(8f)
            AnnotationGeometry.Bounds(b.left - pad, b.top - pad, b.right + pad, b.bottom + pad)
        }
    }

    private fun screenToWorld(sx: Float, sy: Float): Pair<Float, Float> {
        ptScratch[0] = sx
        ptScratch[1] = sy
        invMatrix.mapPoints(ptScratch)
        return ptScratch[0] to ptScratch[1]
    }

    private fun rebuildMatrices() {
        viewMatrix.reset()
        viewMatrix.postScale(zoomScale, zoomScale)
        viewMatrix.postTranslate(panX, panY)
        viewMatrix.invert(invMatrix)
    }

    private fun clampPan() {
        if (width <= 0 || height <= 0 || zoomScale <= 1.0f) {
            panX = 0f
            panY = 0f
            return
        }
        val minPanX = width * (1f - zoomScale)
        val minPanY = height * (1f - zoomScale)
        panX = panX.coerceIn(minPanX, 0f)
        panY = panY.coerceIn(minPanY, 0f)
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
        if (old != null && !old.isRecycled) old.recycle()
    }

    private fun dpToPx(dp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics)
}
