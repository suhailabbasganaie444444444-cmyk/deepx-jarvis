package ai.skydive.agent.overlay.annotation

import ai.skydive.agent.BuildConfig
import ai.skydive.agent.R
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.service.McpState
import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Studio-grade system-wide Android screen annotation & drawing overlay service (`sideload` only).
 *
 * Dual-mode Goodnotes / Samsung Notes floating UX:
 * - Collapsed: minimal 44dp frosted floating pencil button (keeps drawing active even while collapsed!)
 * - Expanded: sleek double-deck top capsule toolbar with drag grip, per-tool remembered styles,
 *   contextual sub-capsule, HSV+Opacity custom color picker, palm rejection toggle, dual eraser modes,
 *   full Lasso selection/transforms, pinch-to-zoom, and AI multi-stage progress pill.
 *
 * Cross-app transparency note: works over supported apps using Android's `SYSTEM_ALERT_WINDOW`
 * overlay with `FLAG_NOT_TOUCHABLE` pass-through when inactive and `InputManager` touch-opacity
 * compliance on Android 12+. Never bypasses `FLAG_SECURE` or claims native third-party app integration.
 */
class ScreenAnnotationService : Service() {

    companion object {
        private const val CHANNEL_ID = "deepx_annotation_silent_v2"
        private const val NOTIFICATION_ID = 4120
        private const val ACTION_TOGGLE_DRAW = "ai.skydive.agent.annotation.TOGGLE_DRAW"
        private const val ACTION_TOGGLE_PANEL = "ai.skydive.agent.annotation.TOGGLE_PANEL"
        private const val ACTION_CLEAR = "ai.skydive.agent.annotation.CLEAR"
        private const val ACTION_STOP = "ai.skydive.agent.annotation.STOP"
        const val EXTRA_INITIAL_DRAW_MODE = "initial_draw_mode"
        private const val DRAG_SLOP_PX = 12f
        private const val LONG_PRESS_MS = 450L

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _drawingEnabled = MutableStateFlow(false)
        val drawingEnabled: StateFlow<Boolean> = _drawingEnabled.asStateFlow()

        fun start(context: Context, initialDrawMode: Boolean = true): Boolean {
            if (!BuildConfig.ENABLE_SCREEN_CONTROL) return false
            if (!Settings.canDrawOverlays(context)) return false
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, ScreenAnnotationService::class.java)
                .putExtra(EXTRA_INITIAL_DRAW_MODE, initialDrawMode)
            return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
                true
            }.onFailure { err ->
                McpState.appendLog("ScreenAnnotation start deferred: ${err.javaClass.simpleName}")
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, ScreenAnnotationService::class.java)
                )
            }
        }

        fun toggle(context: Context): Boolean = if (_running.value) {
            stop(context)
            false
        } else {
            start(context, initialDrawMode = true)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var canvasView: AnnotationCanvasView? = null
    private var canvasParams: WindowManager.LayoutParams? = null
    private var dockContainer: FrameLayout? = null
    private var dockParams: WindowManager.LayoutParams? = null
    private var pencilButton: FloatingPencilButton? = null
    private var toolbarView: StudioToolbarView? = null

    private var layersAttached = false
    private var drawActive = true
    private var panelExpanded = false
    private var activeTool = AnnotationTool.BALLPOINT_PEN
    private var eraserMode = EraserMode.PIXEL
    private var palmMode = PalmRejectionMode.AUTO
    private var hideInk = false
    private var capturingShot = false

    // Saved positions separately for collapsed floating pencil vs expanded top capsule
    private var bubbleX = 12
    private var bubbleY = 120
    private var toolbarX = 0
    private var toolbarY = 44

    // Per-tool remembered style (Goodnotes / Samsung Notes behavior)
    private val toolStyles = mutableMapOf<AnnotationTool, ToolStyle>().apply {
        for (t in AnnotationTool.entries) {
            val col = when (t) {
                AnnotationTool.HIGHLIGHTER -> AnnotationPalette.HIGHLIGHTER_COLORS[0]
                AnnotationTool.FOUNTAIN_PEN -> AnnotationPalette.PRESET_COLORS[0]
                AnnotationTool.BALLPOINT_PEN -> AnnotationPalette.PRESET_COLORS[1]
                AnnotationTool.PENCIL -> AnnotationPalette.PRESET_COLORS[0]
                else -> AnnotationPalette.PRESET_COLORS[2]
            }
            put(t, ToolStyle(col, t.defaultWidthDp(), t.defaultOpacity()))
        }
    }

    private var toastJob: Job? = null
    private var bridgeJob: Job? = null
    private var aiDrawJob: Job? = null
    private var snapAnimator: ValueAnimator? = null
    private var longPressRunnable: Runnable? = null

    private val maxPassiveOpacity: Float by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            1f
        } else {
            val mgr = getSystemService(InputManager::class.java)
            val limit = mgr?.maximumObscuringOpacityForTouch?.coerceIn(0f, 1f) ?: 0.8f
            (limit * 0.90f).coerceIn(0.45f, 0.95f)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        bubbleX = dp(12f).toInt()
        bubbleY = dp(120f).toInt()
        toolbarY = dp(42f).toInt()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_TOGGLE_DRAW -> { if (layersAttached) setDrawMode(!drawActive); return START_NOT_STICKY }
            ACTION_TOGGLE_PANEL -> { if (layersAttached) setPanelExpanded(!panelExpanded); return START_NOT_STICKY }
            ACTION_CLEAR -> { if (layersAttached) handleClearAll(); return START_NOT_STICKY }
        }

        if (!BuildConfig.ENABLE_SCREEN_CONTROL || !Settings.canDrawOverlays(this)) {
            McpState.appendLog("Screen Annotation needs Display over other apps permission")
            detachLayersSafely()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!promoteToForeground()) {
            detachLayersSafely()
            stopSelf()
            return START_NOT_STICKY
        }

        val requestedDrawMode = intent?.getBooleanExtra(EXTRA_INITIAL_DRAW_MODE, true) ?: true
        if (!layersAttached) {
            drawActive = requestedDrawMode
            panelExpanded = requestedDrawMode
            attachLayersSafely()
        } else if (intent?.hasExtra(EXTRA_INITIAL_DRAW_MODE) == true) {
            if (requestedDrawMode) {
                setPanelExpanded(true)
                setDrawMode(true)
            }
        } else {
            setPanelExpanded(true)
            setDrawMode(true)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!layersAttached) return
        canvasView?.handleConfigurationChanged()
        clampDockToScreen()
    }

    override fun onDestroy() {
        _running.value = false
        _drawingEnabled.value = false
        scope.cancel()
        detachLayersSafely()
        super.onDestroy()
    }

    private fun currentStyle(): ToolStyle =
        toolStyles.getOrPut(activeTool) {
            ToolStyle(AnnotationPalette.PRESET_COLORS[1], activeTool.defaultWidthDp(), activeTool.defaultOpacity())
        }

    private fun applyStyleToCanvas() {
        val cv = canvasView ?: return
        val style = currentStyle()
        cv.activeTool = activeTool
        cv.activeColorArgb = style.colorArgb
        cv.brushSizeDp = style.widthDp
        cv.strokeOpacity = style.opacity
        cv.eraserMode = eraserMode
        cv.palmRejectionMode = palmMode
        cv.hideInkTemporarily = hideInk
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachLayersSafely() {
        val wm = windowManager ?: return
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // Layer 1: Full-screen translucent high-performance Canvas surface
        val canvas = AnnotationCanvasView(this).apply {
            drawingEnabled = this@ScreenAnnotationService.drawActive
            onDocumentChanged = {
                syncToolbarState()
                syncCanvasWindowFlags()
            }
            onSelectionChanged = { count ->
                syncToolbarState()
                if (count > 0) showStatus("$count selected · Drag to move, corners to resize")
            }
            onZoomChanged = { syncToolbarState() }
            onStylusDetected = {
                if (palmMode == PalmRejectionMode.AUTO) {
                    showStatus("Stylus detected · Palm rejection active")
                }
            }
            onStrokeActivityChanged = { inProgress ->
                dockContainer?.alpha = if (inProgress) 0.42f else 1.0f
                if (inProgress) toolbarView?.closePopovers()
            }
        }
        val cParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (runCatching { wm.addView(canvas, cParams); true }.getOrDefault(false).not()) {
            canvas.release()
            stopSelf()
            return
        }

        // Layer 2: Minimal Floating Pencil Button + Double-Deck Studio Toolbar
        val pencilSize = dp(44f).toInt()
        val pencil = FloatingPencilButton(this).apply {
            contentDescription = "Open drawing toolbar"
            layoutParams = FrameLayout.LayoutParams(pencilSize, pencilSize)
        }

        val studio = StudioToolbarView(this, object : StudioToolbarView.Callbacks {
            override fun onSelectTool(tool: AnnotationTool) {
                activeTool = tool
                hideInk = false
                applyStyleToCanvas()
                if (!drawActive) setDrawMode(true) else syncToolbarState()
            }
            override fun onToggleDrawMode() = setDrawMode(!drawActive)
            override fun onSelectColor(colorArgb: Int) {
                val cur = currentStyle()
                toolStyles[activeTool] = cur.copy(colorArgb = colorArgb)
                applyStyleToCanvas()
                syncToolbarState()
            }
            override fun onBrushSizeChanged(dpSize: Float) {
                val cur = currentStyle()
                toolStyles[activeTool] = cur.copy(widthDp = AnnotationPalette.clampBrushDp(dpSize))
                applyStyleToCanvas()
                syncToolbarState()
            }
            override fun onOpacityChanged(opacity: Float) {
                val cur = currentStyle()
                toolStyles[activeTool] = cur.copy(opacity = AnnotationPalette.clampOpacity(opacity))
                applyStyleToCanvas()
                syncToolbarState()
            }
            override fun onEraserModeChanged(mode: EraserMode) {
                eraserMode = mode
                applyStyleToCanvas()
                syncToolbarState()
                showStatus(if (mode == EraserMode.STROKE) "Stroke eraser: swipe to remove whole strokes" else "Pixel eraser")
            }
            override fun onPalmRejectionChanged(mode: PalmRejectionMode) {
                palmMode = mode
                applyStyleToCanvas()
                syncToolbarState()
                showStatus("Palm rejection: ${mode.label}")
            }
            override fun onUndo() { if (canvasView?.undo() == true) showStatus("Undone") }
            override fun onRedo() { if (canvasView?.redo() == true) showStatus("Redone") }
            override fun onClearAll() = handleClearAll()
            override fun onSelectAll() { canvasView?.selectAll() }
            override fun onDuplicateSelection() {
                if (canvasView?.duplicateSelection() == true) showStatus("Duplicated selection")
            }
            override fun onDeleteSelection() {
                if (canvasView?.deleteSelection() == true) showStatus("Deleted selection · Undo available")
            }
            override fun onRecolorSelection(colorArgb: Int) {
                if (canvasView?.recolorSelection(colorArgb) == true) showStatus("Recolored selection")
            }
            override fun onToggleHideInk() {
                hideInk = !hideInk
                applyStyleToCanvas()
                syncToolbarState()
                showStatus(if (hideInk) "Ink hidden — peeking underneath" else "Ink visible")
            }
            override fun onResetZoom() {
                canvasView?.resetZoom()
                showStatus("Zoom reset to 1.0×")
            }
            override fun onSaveAnnotatedScreenshot() = handleSaveAnnotatedScreenshot()
            override fun onExportTransparentPng() = handleExportTransparentPng()
            override fun onCollapseToPencil() {
                // Keep drawing mode live even while collapsed!
                setPanelExpanded(false)
                showToastShort(if (drawActive) "Drawing active · Tap pencil for tools" else "Tap pencil to open tools")
            }
            override fun onClose() = stopSelf()
        })

        val container = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(pencil)
            addView(studio)
        }

        val dParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )

        // Draggable collapsed minimal pencil button (tap -> expand, long-press -> toggle Draw/Tap-thru, drag -> snap edge)
        attachBubbleTouch(wm, container, pencil, dParams)
        // Draggable expanded toolbar via its subtle ⋮⋮ grip handle
        attachToolbarGripTouch(wm, container, studio.dragGripView, dParams)

        if (runCatching { wm.addView(container, dParams); true }.getOrDefault(false).not()) {
            runCatching { wm.removeViewImmediate(canvas) }
            canvas.release()
            stopSelf()
            return
        }

        canvasView = canvas
        canvasParams = cParams
        dockContainer = container
        dockParams = dParams
        pencilButton = pencil
        toolbarView = studio
        layersAttached = true
        _running.value = true
        _drawingEnabled.value = drawActive

        applyStyleToCanvas()
        setPanelExpanded(panelExpanded, animate = false)
        syncToolbarState()
        syncCanvasWindowFlags()
        refreshNotification()

        ScreenAnnotationBridge.setServiceListening(true)
        bridgeJob?.cancel()
        bridgeJob = scope.launch {
            val pending = ScreenAnnotationBridge.drainPending()
            for (cmd in pending) executeBridgeCommand(cmd)
            ScreenAnnotationBridge.commands.collect { cmd -> executeBridgeCommand(cmd) }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachBubbleTouch(
        wm: WindowManager,
        container: FrameLayout,
        pencil: FloatingPencilButton,
        params: WindowManager.LayoutParams
    ) {
        var downRawX = 0f; var downRawY = 0f
        var startX = 0; var startY = 0
        var dragging = false; var longPressed = false; var downAt = 0L

        pencil.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = ev.rawX; downRawY = ev.rawY
                    startX = params.x; startY = params.y
                    dragging = false; longPressed = false
                    downAt = SystemClock.elapsedRealtime()
                    longPressRunnable?.let { pencil.removeCallbacks(it) }
                    val lp = Runnable {
                        if (!dragging && layersAttached) {
                            longPressed = true
                            setDrawMode(!drawActive)
                        }
                    }
                    longPressRunnable = lp
                    pencil.postDelayed(lp, LONG_PRESS_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!dragging && (abs(dx) > DRAG_SLOP_PX || abs(dy) > DRAG_SLOP_PX)) {
                        dragging = true
                        longPressRunnable?.let { pencil.removeCallbacks(it) }
                    }
                    if (dragging) {
                        val (sw, sh) = SkydiveAccessibilityService.screenSize(this)
                        val maxX = maxOf(0, sw - container.width)
                        val maxY = maxOf(0, sh - container.height)
                        params.x = (startX - dx.toInt()).coerceIn(0, maxX)
                        params.y = (startY + dy.toInt()).coerceIn(0, maxY)
                        bubbleX = params.x
                        bubbleY = params.y
                        if (container.isAttachedToWindow) runCatching { wm.updateViewLayout(container, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    longPressRunnable?.let { pencil.removeCallbacks(it) }
                    longPressRunnable = null
                    if (!dragging && !longPressed && SystemClock.elapsedRealtime() - downAt < LONG_PRESS_MS) {
                        setPanelExpanded(true)
                    } else if (dragging) {
                        val (sw, _) = SkydiveAccessibilityService.screenSize(this)
                        val maxX = maxOf(0, sw - container.width)
                        val margin = dp(10f).toInt()
                        val targetX = if (params.x > maxX / 2) maxOf(0, maxX - margin) else margin
                        snapAnimator?.cancel()
                        snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
                            duration = 210L
                            interpolator = DecelerateInterpolator(2f)
                            addUpdateListener { anim ->
                                params.x = anim.animatedValue as Int
                                bubbleX = params.x
                                if (container.isAttachedToWindow) runCatching { wm.updateViewLayout(container, params) }
                            }
                            start()
                        }
                    }
                    dragging = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressRunnable?.let { pencil.removeCallbacks(it) }
                    longPressRunnable = null
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachToolbarGripTouch(
        wm: WindowManager,
        container: FrameLayout,
        grip: View,
        params: WindowManager.LayoutParams
    ) {
        var downRawX = 0f; var downRawY = 0f
        var startX = 0; var startY = 0
        grip.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = ev.rawX; downRawY = ev.rawY
                    startX = params.x; startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (sw, sh) = SkydiveAccessibilityService.screenSize(this)
                    val maxHalfX = maxOf(0, (sw - container.width) / 2)
                    val maxY = maxOf(0, sh - maxOf(container.height, dp(48f).toInt()))
                    params.x = (startX + (ev.rawX - downRawX).toInt()).coerceIn(-maxHalfX, maxHalfX)
                    params.y = (startY + (ev.rawY - downRawY).toInt()).coerceIn(dp(8f).toInt(), maxY)
                    toolbarX = params.x
                    toolbarY = params.y
                    if (container.isAttachedToWindow) runCatching { wm.updateViewLayout(container, params) }
                    true
                }
                else -> true
            }
        }
    }

    private fun setPanelExpanded(expanded: Boolean, animate: Boolean = true) {
        panelExpanded = expanded
        val pencil = pencilButton ?: return
        val studio = toolbarView ?: return
        val params = dockParams ?: return
        val wm = windowManager ?: return
        val container = dockContainer ?: return

        studio.animate().cancel()
        if (expanded) {
            pencil.visibility = View.GONE
            studio.visibility = View.VISIBLE
            params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            params.x = toolbarX
            params.y = toolbarY
            if (container.isAttachedToWindow) runCatching { wm.updateViewLayout(container, params) }
            if (animate) {
                studio.alpha = 0f
                studio.scaleX = 0.95f
                studio.scaleY = 0.95f
                studio.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150L)
                    .setInterpolator(DecelerateInterpolator(2f))
                    .withEndAction { clampDockToScreen() }
                    .start()
            } else {
                studio.alpha = 1f; studio.scaleX = 1f; studio.scaleY = 1f
            }
        } else {
            studio.closePopovers()
            val showCollapsed = {
                studio.visibility = View.GONE
                pencil.visibility = View.VISIBLE
                params.gravity = Gravity.TOP or Gravity.END
                params.x = bubbleX
                params.y = bubbleY
                if (container.isAttachedToWindow) runCatching { wm.updateViewLayout(container, params) }
                clampDockToScreen()
            }
            if (animate) {
                studio.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(110L)
                    .withEndAction(showCollapsed).start()
            } else {
                showCollapsed()
            }
        }
        refreshNotification()
    }

    private fun setDrawMode(enabled: Boolean) {
        drawActive = enabled
        _drawingEnabled.value = enabled
        canvasView?.drawingEnabled = enabled
        syncCanvasWindowFlags()
        syncToolbarState()
        refreshNotification()
        showStatus(if (enabled) "${activeTool.displayName} active" else "Tap-through ON — use apps normally")
    }

    private fun executeBridgeCommand(cmd: AnnotationCommand) {
        when (cmd) {
            is AnnotationCommand.DrawBatch -> playAnimatedBatch(cmd)
            is AnnotationCommand.StatusMessage -> showStatus(cmd.message, cmd.persistMs)
            AnnotationCommand.Undo -> { if (canvasView?.undo() == true) showStatus("Undone") }
            AnnotationCommand.Redo -> { if (canvasView?.redo() == true) showStatus("Redone") }
            AnnotationCommand.Clear -> {
                aiDrawJob?.cancel(); aiDrawJob = null
                canvasView?.setExternalPreview(null)
                handleClearAll()
            }
            is AnnotationCommand.SetDrawMode -> {
                setDrawMode(cmd.enabled)
                if (cmd.enabled) setPanelExpanded(true)
            }
            AnnotationCommand.ExportPng -> handleExportTransparentPng()
            AnnotationCommand.SaveAnnotatedScreenshot -> handleSaveAnnotatedScreenshot()
            AnnotationCommand.Close -> stopSelf()
        }
    }

    private fun playAnimatedBatch(batch: AnnotationCommand.DrawBatch) {
        val cv = canvasView ?: return
        aiDrawJob?.cancel()
        aiDrawJob = scope.launch {
            if (batch.clearFirst) cv.clearAll()
            hideInk = false
            cv.hideInkTemporarily = false
            cv.visibility = View.VISIBLE
            canvasParams?.let { cp ->
                cp.alpha = if (drawActive) 1f else maxPassiveOpacity
                if (cv.isAttachedToWindow) runCatching { windowManager?.updateViewLayout(cv, cp) }
            }

            var waited = 0
            while ((cv.width <= 0 || cv.height <= 0) && waited < 20) {
                delay(16L); waited++
            }
            val (fallbackW, fallbackH) = SkydiveAccessibilityService.screenSize(this@ScreenAnnotationService)
            val refW = if (cv.width > 0) cv.width else fallbackW
            val refH = if (cv.height > 0) cv.height else fallbackH

            var drawnCount = 0
            val perStrokeSteps = if (batch.strokes.size > 14) 5 else 8
            for (spec in batch.strokes) {
                if (spec.normalizedPoints.isEmpty()) continue
                if (batch.animate && !spec.tool.isEraser && spec.normalizedPoints.size >= 2) {
                    if (spec.tool.isShape) {
                        val s = spec.normalizedPoints.first()
                        val e = spec.normalizedPoints.last()
                        val sx = (s.first.coerceIn(0f, 1000f) / 1000f) * refW
                        val sy = (s.second.coerceIn(0f, 1000f) / 1000f) * refH
                        val ex = (e.first.coerceIn(0f, 1000f) / 1000f) * refW
                        val ey = (e.second.coerceIn(0f, 1000f) / 1000f) * refH
                        for (step in 1..perStrokeSteps) {
                            val rawT = step / perStrokeSteps.toFloat()
                            val t = 1f - (1f - rawT) * (1f - rawT)
                            cv.setExternalPreview(
                                cv.buildPixelStroke(
                                    spec, refW, refH,
                                    pointsOverride = listOf(StrokePoint(sx, sy), StrokePoint(sx + (ex - sx) * t, sy + (ey - sy) * t))
                                )
                            )
                            delay(14L)
                        }
                    } else {
                        val totalPts = spec.normalizedPoints.size
                        val stepCount = minOf(totalPts, if (batch.strokes.size > 14) 6 else 10).coerceAtLeast(2)
                        for (step in 1..stepCount) {
                            val take = ((totalPts * step) / stepCount).coerceIn(1, totalPts)
                            val partial = spec.normalizedPoints.take(take).map { (nx, ny) ->
                                StrokePoint((nx.coerceIn(0f, 1000f) / 1000f) * refW, (ny.coerceIn(0f, 1000f) / 1000f) * refH)
                            }
                            cv.setExternalPreview(cv.buildPixelStroke(spec, refW, refH, pointsOverride = partial))
                            delay(14L)
                        }
                    }
                }
                if (cv.commitProgrammaticStroke(spec, refW, refH)) drawnCount++
                if (batch.animate && batch.strokes.size > 1) delay(28L)
            }
            cv.setExternalPreview(null)
            syncCanvasWindowFlags()
            syncToolbarState()
            if (drawnCount > 0) {
                val msg = batch.label.ifBlank { "Drew $drawnCount stroke${if (drawnCount == 1) "" else "s"}" }
                showStatus(msg)
            }
        }
    }

    private fun handleClearAll() {
        val cleared = canvasView?.clearAll() == true
        showStatus(if (cleared) "Cleared — tap Undo to restore" else "Canvas is already empty")
    }

    private fun handleExportTransparentPng() {
        val cv = canvasView ?: return
        val snapshot = cv.snapshotStrokes()
        val w = cv.width; val h = cv.height
        if (snapshot.isEmpty() || w <= 0 || h <= 0) {
            showStatus("Draw something first to export PNG")
            return
        }
        showStatus("Exporting transparent PNG…")
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                AnnotationStorage.exportDrawingPng(this@ScreenAnnotationService, snapshot, w, h)
            }
            showStatus(if (res.ok) "PNG saved · Pictures/Deepx Annotations" else res.detail)
            showToastShort(res.detail)
        }
    }

    private fun handleSaveAnnotatedScreenshot() {
        if (capturingShot) return
        val cv = canvasView ?: return
        val snapshot = cv.snapshotStrokes()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            showStatus("Shot needs Android 11+ · Use PNG export")
            return
        }
        val svc = SkydiveAccessibilityService.instance
        if (svc == null) {
            showStatus("Enable Screen Control for Shot · PNG always works")
            return
        }

        capturingShot = true
        showStatus("Capturing screen…")
        val needsTempHide = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val prevCanvasVis = cv.visibility
        val prevDockVis = dockContainer?.visibility ?: View.VISIBLE

        scope.launch {
            try {
                if (needsTempHide) {
                    dockContainer?.visibility = View.INVISIBLE
                    cv.visibility = View.INVISIBLE
                    delay(90L)
                }
                val (bgBitmap, errCode) = withContext(Dispatchers.IO) { svc.captureBitmapForAnnotation() }
                if (needsTempHide) {
                    cv.visibility = prevCanvasVis
                    dockContainer?.visibility = prevDockVis
                }
                if (bgBitmap == null) {
                    val reason = when (errCode) {
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                            "Protected screen (FLAG_SECURE) cannot be captured"
                        -2 -> "Protected app blocked for your privacy"
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                            "Wait a second and try Shot again"
                        else -> "Couldn't capture screen (code $errCode) · Try PNG"
                    }
                    showStatus(reason)
                    showToastShort(reason)
                    return@launch
                }
                val res = withContext(Dispatchers.IO) {
                    try {
                        AnnotationStorage.saveAnnotatedScreenshot(this@ScreenAnnotationService, bgBitmap, snapshot)
                    } finally {
                        if (!bgBitmap.isRecycled) bgBitmap.recycle()
                    }
                }
                showStatus(if (res.ok) "Saved · Pictures/Deepx Annotations" else res.detail)
                showToastShort(res.detail)
            } finally {
                if (needsTempHide && layersAttached) {
                    cv.visibility = prevCanvasVis
                    dockContainer?.visibility = prevDockVis
                    syncCanvasWindowFlags()
                }
                capturingShot = false
            }
        }
    }

    private fun syncCanvasWindowFlags() {
        val cv = canvasView ?: return
        val cp = canvasParams ?: return
        val wm = windowManager ?: return
        val hasInk = cv.hasContent

        if (!drawActive && !hasInk) {
            cv.visibility = View.GONE
            cp.alpha = 0f
            cp.flags = cp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else if (!drawActive && hasInk) {
            cv.visibility = View.VISIBLE
            cp.alpha = maxPassiveOpacity
            cp.flags = cp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            cv.visibility = View.VISIBLE
            cp.alpha = 1f
            cp.flags = cp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (cv.isAttachedToWindow) runCatching { wm.updateViewLayout(cv, cp) }
    }

    private fun syncToolbarState() {
        val cv = canvasView
        val st = currentStyle()
        pencilButton?.drawModeActive = drawActive
        pencilButton?.hasAnnotations = cv?.hasContent == true
        pencilButton?.activeInkColor = st.colorArgb
        toolbarView?.updateState(
            drawingEnabled = drawActive,
            tool = activeTool,
            colorArgb = st.colorArgb,
            brushDp = st.widthDp,
            opacity = st.opacity,
            eraserMode = eraserMode,
            palmMode = palmMode,
            canUndo = cv?.canUndo == true,
            canRedo = cv?.canRedo == true,
            hasContent = cv?.hasContent == true,
            selectionCount = cv?.selectionCount ?: 0,
            hideInk = hideInk,
            zoomScale = cv?.zoomScale ?: 1f
        )
    }

    private fun showStatus(msg: String, durationMs: Long = 2_600L) {
        val studio = toolbarView ?: return
        toastJob?.cancel()
        studio.showStatus(msg)
        if (msg.isNotBlank() && durationMs > 0L) {
            toastJob = scope.launch {
                delay(durationMs)
                studio.showStatus("")
            }
        }
    }

    private fun showToastShort(msg: String) {
        Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
    }

    private fun clampDockToScreen() {
        val wm = windowManager ?: return
        val container = dockContainer ?: return
        val params = dockParams ?: return
        val (sw, sh) = SkydiveAccessibilityService.screenSize(this)
        if (panelExpanded) {
            val maxHalfX = maxOf(0, (sw - container.width) / 2)
            val maxY = maxOf(0, sh - maxOf(container.height, dp(48f).toInt()))
            params.x = params.x.coerceIn(-maxHalfX, maxHalfX)
            params.y = params.y.coerceIn(dp(8f).toInt(), maxY)
            toolbarX = params.x
            toolbarY = params.y
        } else {
            val maxX = maxOf(0, sw - maxOf(container.width, dp(44f).toInt()))
            val maxY = maxOf(0, sh - maxOf(container.height, dp(44f).toInt()))
            params.x = params.x.coerceIn(0, maxX)
            params.y = params.y.coerceIn(dp(12f).toInt(), maxY)
            bubbleX = params.x
            bubbleY = params.y
        }
        if (container.isAttachedToWindow) runCatching { wm.updateViewLayout(container, params) }
    }

    private fun detachLayersSafely() {
        ScreenAnnotationBridge.setServiceListening(false)
        bridgeJob?.cancel(); bridgeJob = null
        aiDrawJob?.cancel(); aiDrawJob = null
        toastJob?.cancel(); toastJob = null
        snapAnimator?.cancel(); snapAnimator = null
        longPressRunnable?.let { pencilButton?.removeCallbacks(it) }
        longPressRunnable = null

        val wm = windowManager
        if (wm != null) {
            dockContainer?.let { v -> runCatching { wm.removeViewImmediate(v) } }
            canvasView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        }
        canvasView?.release()
        canvasView = null
        canvasParams = null
        dockContainer = null
        dockParams = null
        pencilButton = null
        toolbarView = null
        layersAttached = false
    }

    private fun promoteToForeground(): Boolean {
        return runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else 0
            )
            true
        }.onFailure { err ->
            McpState.appendLog("Annotation foreground denied: ${err.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    private fun refreshNotification() {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        runCatching { mgr.notify(NOTIFICATION_ID, buildNotification()) }
    }

    private fun buildNotification(): Notification {
        val togglePi = PendingIntent.getService(
            this, 1, Intent(this, ScreenAnnotationService::class.java).setAction(ACTION_TOGGLE_DRAW),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val panelPi = PendingIntent.getService(
            this, 2, Intent(this, ScreenAnnotationService::class.java).setAction(ACTION_TOGGLE_PANEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 3, Intent(this, ScreenAnnotationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_skydive_notif)
            .setContentTitle("DeepX Drawing Studio")
            .setContentText(if (drawActive) "${activeTool.displayName} active" else "Tap-through active — normal app touch enabled")
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, if (drawActive) "Tap-Thru" else "Draw", togglePi)
            .addAction(0, if (panelExpanded) "Minimize" else "Toolbar", panelPi)
            .addAction(0, "Close", stopPi)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID, "DeepX Screen Drawing Studio", NotificationManager.IMPORTANCE_LOW
            ).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}
