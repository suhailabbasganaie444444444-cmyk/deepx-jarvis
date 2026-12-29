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
import android.widget.LinearLayout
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
 * Lightweight system-wide Android screen annotation & drawing overlay service (`sideload` flavor only).
 *
 * Window architecture:
 * - Layer 1 ([AnnotationCanvasView]): full-screen translucent drawing surface.
 *   When draw mode is OFF, sets `FLAG_NOT_TOUCHABLE` so all taps/swipes pass normally to apps
 *   underneath (and hides entirely when empty for zero GPU overdraw and zero obscuring opacity).
 *   On Android 12+, passive window alpha respects `InputManager.maximumObscuringOpacityForTouch`.
 * - Layer 2 (Glassmorphism Floating Bubble + Expandable Tool Panel): always touchable,
 *   draggable with smooth edge snap, stays anchored cleanly across screen rotations & app switches.
 *
 * Security & compatibility:
 * - Checks `Settings.canDrawOverlays` before adding windows.
 * - Uses `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` on Android 14+ with silent notification controls.
 * - Screenshot capture delegates strictly to `SkydiveAccessibilityService`, which respects
 *   `JarvisPolicy.protected(...)` and Android `FLAG_SECURE` windows without any bypass.
 */
class ScreenAnnotationService : Service() {

    companion object {
        private const val CHANNEL_ID = "deepx_annotation_silent_v1"
        private const val NOTIFICATION_ID = 4120
        private const val ACTION_TOGGLE_DRAW = "ai.skydive.agent.annotation.TOGGLE_DRAW"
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

        fun toggle(context: Context): Boolean {
            return if (_running.value) {
                stop(context)
                false
            } else {
                start(context, initialDrawMode = true)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var canvasView: AnnotationCanvasView? = null
    private var canvasParams: WindowManager.LayoutParams? = null
    private var dockWrapper: LinearLayout? = null
    private var dockParams: WindowManager.LayoutParams? = null
    private var bubbleView: AnnotationBubbleView? = null
    private var toolbarPanel: AnnotationToolbarPanel? = null

    private var layersAttached = false
    private var drawActive = true
    private var panelExpanded = true
    private var activeTool = AnnotationTool.PEN
    private var activeColor = AnnotationPalette.PRESET_COLORS[0]
    private var brushSizeDp = AnnotationPalette.DEFAULT_BRUSH_DP
    private var capturingShot = false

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
            // Reserve headroom so Android 12+ untrusted-touch filter allows normal taps underneath
            (limit * 0.90f).coerceIn(0.45f, 0.95f)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_DRAW -> {
                if (layersAttached) setDrawMode(!drawActive)
                return START_NOT_STICKY
            }
            ACTION_CLEAR -> {
                if (layersAttached) handleClearAll()
                return START_NOT_STICKY
            }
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
        updatePanelWidth()
        clampDockToScreen()
    }

    override fun onDestroy() {
        _running.value = false
        _drawingEnabled.value = false
        scope.cancel()
        detachLayersSafely()
        super.onDestroy()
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

        // Layer 1: Full-screen translucent drawing surface
        val canvas = AnnotationCanvasView(this).apply {
            activeTool = this@ScreenAnnotationService.activeTool
            activeColorArgb = this@ScreenAnnotationService.activeColor
            brushSizeDp = this@ScreenAnnotationService.brushSizeDp
            drawingEnabled = this@ScreenAnnotationService.drawActive
            onDocumentChanged = {
                syncToolbarState()
                syncCanvasWindowFlags()
            }
            onStrokeActivityChanged = { inProgress ->
                // Keep toolbar visible but slightly softer while actively drawing near it
                dockWrapper?.alpha = if (inProgress) 0.55f else 1.0f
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

        // Layer 2: Draggable floating bubble + expandable glassmorphism tool panel
        val bubbleSize = dp(52f).toInt()
        val bubble = AnnotationBubbleView(this).apply {
            drawModeActive = drawActive
            contentDescription = "DeepX Screen Annotation"
            layoutParams = LinearLayout.LayoutParams(bubbleSize, bubbleSize).apply {
                bottomMargin = dp(6f).toInt()
            }
        }

        val panel = AnnotationToolbarPanel(this, object : AnnotationToolbarPanel.Callbacks {
            override fun onToggleDrawMode() = setDrawMode(!drawActive)
            override fun onSelectTool(tool: AnnotationTool) {
                activeTool = tool
                canvasView?.activeTool = tool
                if (!drawActive) setDrawMode(true)
                syncToolbarState()
                showStatus("${tool.displayName} selected")
            }
            override fun onSelectColor(colorArgb: Int) {
                activeColor = colorArgb
                canvasView?.activeColorArgb = colorArgb
                if (activeTool.isEraser) {
                    activeTool = AnnotationTool.PEN
                    canvasView?.activeTool = AnnotationTool.PEN
                }
                syncToolbarState()
            }
            override fun onBrushSizeChanged(dpSize: Float) {
                brushSizeDp = AnnotationPalette.clampBrushDp(dpSize)
                canvasView?.brushSizeDp = brushSizeDp
                syncToolbarState()
            }
            override fun onUndo() {
                if (canvasView?.undo() == true) {
                    showStatus("Undone")
                }
            }
            override fun onRedo() {
                if (canvasView?.redo() == true) {
                    showStatus("Redone")
                }
            }
            override fun onClearAll() = handleClearAll()
            override fun onSaveAnnotatedScreenshot() = handleSaveAnnotatedScreenshot()
            override fun onExportTransparentPng() = handleExportTransparentPng()
            override fun onMinimize() = setPanelExpanded(false)
            override fun onClose() {
                stopSelf()
            }
        })

        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            clipChildren = false
            clipToPadding = false
            addView(bubble)
            addView(panel)
        }

        val dParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(10f).toInt()
            y = dp(96f).toInt()
        }

        // Smooth drag + tap (expand/collapse) + long-press (quick Draw On/Off toggle)
        var downRawX = 0f
        var downRawY = 0f
        var startParamX = 0
        var startParamY = 0
        var isDragging = false
        var longPressTriggered = false
        var downTimeMs = 0L

        bubble.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startParamX = dParams.x
                    startParamY = dParams.y
                    isDragging = false
                    longPressTriggered = false
                    downTimeMs = SystemClock.elapsedRealtime()
                    longPressRunnable?.let { bubble.removeCallbacks(it) }
                    val lp = Runnable {
                        if (!isDragging && layersAttached) {
                            longPressTriggered = true
                            setDrawMode(!drawActive)
                        }
                    }
                    longPressRunnable = lp
                    bubble.postDelayed(lp, LONG_PRESS_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && (abs(dx) > DRAG_SLOP_PX || abs(dy) > DRAG_SLOP_PX)) {
                        isDragging = true
                        longPressRunnable?.let { bubble.removeCallbacks(it) }
                    }
                    if (isDragging) {
                        val (screenW, screenH) = SkydiveAccessibilityService.screenSize(this@ScreenAnnotationService)
                        val maxX = maxOf(0, screenW - wrapper.width)
                        val maxY = maxOf(0, screenH - wrapper.height)
                        dParams.x = (startParamX - dx.toInt()).coerceIn(0, maxX)
                        dParams.y = (startParamY + dy.toInt()).coerceIn(0, maxY)
                        runCatching { wm.updateViewLayout(wrapper, dParams) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    longPressRunnable?.let { bubble.removeCallbacks(it) }
                    longPressRunnable = null
                    if (!isDragging && !longPressTriggered &&
                        SystemClock.elapsedRealtime() - downTimeMs < LONG_PRESS_MS
                    ) {
                        setPanelExpanded(!panelExpanded)
                    } else if (isDragging) {
                        snapDockToEdge(wm, wrapper, dParams)
                    }
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressRunnable?.let { bubble.removeCallbacks(it) }
                    longPressRunnable = null
                    isDragging = false
                    true
                }
                else -> false
            }
        }

        if (runCatching { wm.addView(wrapper, dParams); true }.getOrDefault(false).not()) {
            runCatching { wm.removeViewImmediate(canvas) }
            canvas.release()
            stopSelf()
            return
        }

        canvasView = canvas
        canvasParams = cParams
        dockWrapper = wrapper
        dockParams = dParams
        bubbleView = bubble
        toolbarPanel = panel
        layersAttached = true
        _running.value = true
        _drawingEnabled.value = drawActive

        updatePanelWidth()
        setPanelExpanded(panelExpanded)
        syncToolbarState()
        syncCanvasWindowFlags()
        refreshNotification()
        ScreenAnnotationBridge.setServiceListening(true)
        bridgeJob?.cancel()
        bridgeJob = scope.launch {
            val initialPending = ScreenAnnotationBridge.drainPending()
            for (cmd in initialPending) {
                executeBridgeCommand(cmd)
            }
            ScreenAnnotationBridge.commands.collect { cmd ->
                executeBridgeCommand(cmd)
            }
        }
        showStatus(if (drawActive) "Draw ON · Tap bubble to minimize" else "Ready · Tap bubble for tools")
    }

    private fun executeBridgeCommand(cmd: AnnotationCommand) {
        when (cmd) {
            is AnnotationCommand.DrawBatch -> playAnimatedBatch(cmd)
            AnnotationCommand.Undo -> {
                if (canvasView?.undo() == true) showStatus("Undone")
            }
            AnnotationCommand.Redo -> {
                if (canvasView?.redo() == true) showStatus("Redone")
            }
            AnnotationCommand.Clear -> {
                aiDrawJob?.cancel()
                aiDrawJob = null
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
            if (batch.clearFirst) {
                cv.clearAll()
            }
            // Ensure the full-screen canvas layer is visible even in pass-through mode
            // while live animated ink is being sketched!
            cv.visibility = View.VISIBLE
            canvasParams?.let { cp ->
                cp.alpha = if (drawActive) 1f else maxPassiveOpacity
                if (cv.isAttachedToWindow) runCatching { windowManager?.updateViewLayout(cv, cp) }
            }

            var waited = 0
            while ((cv.width <= 0 || cv.height <= 0) && waited < 20) {
                delay(16L)
                waited++
            }
            val (fallbackW, fallbackH) = SkydiveAccessibilityService.screenSize(this@ScreenAnnotationService)
            val refW = if (cv.width > 0) cv.width else fallbackW
            val refH = if (cv.height > 0) cv.height else fallbackH

            var drawnCount = 0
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
                        val steps = 10
                        for (step in 1..steps) {
                            val rawT = step / steps.toFloat()
                            val t = 1f - (1f - rawT) * (1f - rawT) // ease-out
                            val curX = sx + (ex - sx) * t
                            val curY = sy + (ey - sy) * t
                            cv.setExternalPreview(
                                cv.buildPixelStroke(
                                    spec = spec,
                                    refWidth = refW,
                                    refHeight = refH,
                                    pointsOverride = listOf(StrokePoint(sx, sy), StrokePoint(curX, curY))
                                )
                            )
                            delay(16L)
                        }
                    } else {
                        val totalPts = spec.normalizedPoints.size
                        val stepCount = minOf(totalPts, 14).coerceAtLeast(2)
                        for (step in 1..stepCount) {
                            val take = ((totalPts * step) / stepCount).coerceIn(1, totalPts)
                            val partial = spec.normalizedPoints.take(take).map { (nx, ny) ->
                                StrokePoint(
                                    x = (nx.coerceIn(0f, 1000f) / 1000f) * refW,
                                    y = (ny.coerceIn(0f, 1000f) / 1000f) * refH
                                )
                            }
                            cv.setExternalPreview(
                                cv.buildPixelStroke(
                                    spec = spec,
                                    refWidth = refW,
                                    refHeight = refH,
                                    pointsOverride = partial
                                )
                            )
                            delay(18L)
                        }
                    }
                }
                if (cv.commitProgrammaticStroke(spec, refW, refH)) {
                    drawnCount++
                }
                if (batch.animate && batch.strokes.size > 1) {
                    delay(45L)
                }
            }
            cv.setExternalPreview(null)
            syncCanvasWindowFlags()
            syncToolbarState()
            if (drawnCount > 0) {
                showStatus("Jarvis drew $drawnCount stroke${if (drawnCount == 1) "" else "s"}")
            }
        }
    }

    private fun setDrawMode(enabled: Boolean) {
        drawActive = enabled
        _drawingEnabled.value = enabled
        canvasView?.drawingEnabled = enabled
        syncCanvasWindowFlags()
        syncToolbarState()
        refreshNotification()
        showStatus(
            if (enabled) "Drawing active — screen touches draw ink"
            else "Pass-through ON — use apps normally"
        )
    }

    private fun setPanelExpanded(expanded: Boolean) {
        panelExpanded = expanded
        val panel = toolbarPanel ?: return
        panel.animate().cancel()
        if (expanded) {
            panel.visibility = View.VISIBLE
            panel.alpha = 0f
            panel.scaleX = 0.94f
            panel.scaleY = 0.94f
            panel.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(160L)
                .setInterpolator(DecelerateInterpolator(2f))
                .withEndAction { clampDockToScreen() }
                .start()
        } else {
            panel.animate()
                .alpha(0f)
                .scaleX(0.94f)
                .scaleY(0.94f)
                .setDuration(120L)
                .withEndAction {
                    panel.visibility = View.GONE
                    clampDockToScreen()
                }
                .start()
        }
    }

    private fun handleClearAll() {
        val cleared = canvasView?.clearAll() == true
        showStatus(if (cleared) "Cleared — tap Undo to restore" else "Canvas is already empty")
    }

    private fun handleExportTransparentPng() {
        val cv = canvasView ?: return
        val snapshot = cv.snapshotStrokes()
        val w = cv.width
        val h = cv.height
        if (snapshot.isEmpty() || w <= 0 || h <= 0) {
            showStatus("Draw something first to export PNG")
            return
        }
        showStatus("Exporting transparent PNG…")
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                AnnotationStorage.exportDrawingPng(this@ScreenAnnotationService, snapshot, w, h)
            }
            showStatus(if (res.ok) "PNG saved to Pictures/Deepx Annotations" else res.detail)
            Toast.makeText(applicationContext, res.detail, Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleSaveAnnotatedScreenshot() {
        if (capturingShot) return
        val cv = canvasView ?: return
        val snapshot = cv.snapshotStrokes()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            showStatus("Screenshot capture requires Android 11+ · Use PNG export")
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
        val prevDockVis = dockWrapper?.visibility ?: View.VISIBLE

        scope.launch {
            try {
                if (needsTempHide) {
                    // API 30-33 captures the composed display, so hide our chrome briefly for a clean shot.
                    dockWrapper?.visibility = View.INVISIBLE
                    cv.visibility = View.INVISIBLE
                    delay(90L)
                }

                val (bgBitmap, errCode) = withContext(Dispatchers.IO) {
                    svc.captureBitmapForAnnotation()
                }

                if (needsTempHide) {
                    cv.visibility = prevCanvasVis
                    dockWrapper?.visibility = prevDockVis
                }

                if (bgBitmap == null) {
                    val reason = when (errCode) {
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                            "Protected screen (FLAG_SECURE) cannot be captured"
                        -2 -> "Protected app blocked for your privacy"
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                            "Wait a moment and try Shot again"
                        else -> "Couldn't capture screen (code $errCode) · Try PNG"
                    }
                    showStatus(reason)
                    Toast.makeText(applicationContext, reason, Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val res = withContext(Dispatchers.IO) {
                    try {
                        AnnotationStorage.saveAnnotatedScreenshot(
                            this@ScreenAnnotationService,
                            bgBitmap,
                            snapshot
                        )
                    } finally {
                        if (!bgBitmap.isRecycled) bgBitmap.recycle()
                    }
                }
                showStatus(if (res.ok) "Saved to Pictures/Deepx Annotations" else res.detail)
                Toast.makeText(applicationContext, res.detail, Toast.LENGTH_SHORT).show()
            } finally {
                if (needsTempHide && layersAttached) {
                    cv.visibility = prevCanvasVis
                    dockWrapper?.visibility = prevDockVis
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
        if (cv.isAttachedToWindow) {
            runCatching { wm.updateViewLayout(cv, cp) }
        }
    }

    private fun syncToolbarState() {
        val cv = canvasView
        bubbleView?.drawModeActive = drawActive
        bubbleView?.hasAnnotations = cv?.hasContent == true
        toolbarPanel?.updateState(
            drawingEnabled = drawActive,
            tool = activeTool,
            colorArgb = activeColor,
            brushDp = brushSizeDp,
            canUndo = cv?.canUndo == true,
            canRedo = cv?.canRedo == true,
            hasContent = cv?.hasContent == true
        )
    }

    private fun showStatus(msg: String) {
        val panel = toolbarPanel ?: return
        toastJob?.cancel()
        panel.showMessage(msg)
        toastJob = scope.launch {
            delay(2_600L)
            panel.showMessage("")
        }
    }

    private fun updatePanelWidth() {
        val panel = toolbarPanel ?: return
        val (screenW, _) = SkydiveAccessibilityService.screenSize(this)
        val targetW = minOf(dp(306f).toInt(), (screenW - dp(24f).toInt()).coerceAtLeast(dp(230f).toInt()))
        panel.layoutParams = LinearLayout.LayoutParams(targetW, LinearLayout.LayoutParams.WRAP_CONTENT)
        panel.requestLayout()
    }

    private fun snapDockToEdge(
        wm: WindowManager,
        wrapper: LinearLayout,
        params: WindowManager.LayoutParams
    ) {
        val (screenW, _) = SkydiveAccessibilityService.screenSize(this)
        val maxX = maxOf(0, screenW - wrapper.width)
        val margin = dp(10f).toInt()
        val targetX = if (params.x > maxX / 2) maxOf(0, maxX - margin) else margin
        wrapper.gravity = if (targetX > maxX / 2) Gravity.START else Gravity.END
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 220L
            interpolator = DecelerateInterpolator(2f)
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                if (wrapper.isAttachedToWindow) runCatching { wm.updateViewLayout(wrapper, params) }
            }
            start()
        }
    }

    private fun clampDockToScreen() {
        val wm = windowManager ?: return
        val wrapper = dockWrapper ?: return
        val params = dockParams ?: return
        val (screenW, screenH) = SkydiveAccessibilityService.screenSize(this)
        val maxX = maxOf(0, screenW - maxOf(wrapper.width, dp(52f).toInt()))
        val maxY = maxOf(0, screenH - maxOf(wrapper.height, dp(52f).toInt()))
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(0, maxY)
        if (wrapper.isAttachedToWindow) runCatching { wm.updateViewLayout(wrapper, params) }
    }

    private fun detachLayersSafely() {
        ScreenAnnotationBridge.setServiceListening(false)
        bridgeJob?.cancel()
        bridgeJob = null
        aiDrawJob?.cancel()
        aiDrawJob = null
        toastJob?.cancel()
        toastJob = null
        snapAnimator?.cancel()
        snapAnimator = null
        longPressRunnable?.let { bubbleView?.removeCallbacks(it) }
        longPressRunnable = null

        val wm = windowManager
        if (wm != null) {
            dockWrapper?.let { v -> runCatching { wm.removeViewImmediate(v) } }
            canvasView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        }
        canvasView?.release()
        canvasView = null
        canvasParams = null
        dockWrapper = null
        dockParams = null
        bubbleView = null
        toolbarPanel = null
        layersAttached = false
    }

    private fun promoteToForeground(): Boolean {
        val notification = buildNotification()
        return runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                }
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
            this, 1,
            Intent(this, ScreenAnnotationService::class.java).setAction(ACTION_TOGGLE_DRAW),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val clearPi = PendingIntent.getService(
            this, 2,
            Intent(this, ScreenAnnotationService::class.java).setAction(ACTION_CLEAR),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 3,
            Intent(this, ScreenAnnotationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_skydive_notif)
            .setContentTitle("DeepX Screen Draw")
            .setContentText(if (drawActive) "Drawing ON — tap Draw/Pass to interact with apps" else "Pass-through active — normal app touch enabled")
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, if (drawActive) "Pause Draw" else "Draw On", togglePi)
            .addAction(0, "Clear", clearPi)
            .addAction(0, "Close", stopPi)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DeepX Screen Drawing",
                NotificationManager.IMPORTANCE_LOW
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
