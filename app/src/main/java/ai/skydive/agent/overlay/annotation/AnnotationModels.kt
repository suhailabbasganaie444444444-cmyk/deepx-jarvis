package ai.skydive.agent.overlay.annotation

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Available drawing & annotation tools for the system-wide overlay.
 */
enum class AnnotationTool(
    val displayName: String,
    val isShape: Boolean = false,
    val isEraser: Boolean = false
) {
    PEN("Pen"),
    HIGHLIGHTER("Highlighter"),
    PENCIL("Pencil"),
    ERASER("Eraser", isEraser = true),
    LINE("Line", isShape = true),
    ARROW("Arrow", isShape = true),
    RECTANGLE("Rectangle", isShape = true),
    CIRCLE("Circle", isShape = true);

    /**
     * Tool-specific stroke width multiplier so a single brush-size slider feels natural across tools.
     */
    fun widthMultiplier(): Float = when (this) {
        PEN -> 1.0f
        HIGHLIGHTER -> 3.0f
        PENCIL -> 0.65f
        ERASER -> 2.4f
        LINE -> 0.95f
        ARROW -> 0.95f
        RECTANGLE -> 0.9f
        CIRCLE -> 0.9f
    }

    /**
     * Default opacity ratio applied on top of the selected color's alpha channel.
     */
    fun defaultAlphaMultiplier(): Float = when (this) {
        HIGHLIGHTER -> 0.36f
        PENCIL -> 0.78f
        else -> 1.0f
    }
}

data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float = 1.0f,
    val isStylus: Boolean = false
)

data class AnnotationStroke(
    val id: Long,
    val tool: AnnotationTool,
    val colorArgb: Int,
    val strokeWidthPx: Float,
    val points: List<StrokePoint>,
    val sourceWidth: Int,
    val sourceHeight: Int
)

/**
 * Preset colors and brush bounds tuned for high contrast across both light and dark Android apps.
 */
object AnnotationPalette {
    const val MIN_BRUSH_DP = 2f
    const val MAX_BRUSH_DP = 32f
    const val DEFAULT_BRUSH_DP = 5f

    val PRESET_COLORS: IntArray = intArrayOf(
        0xFF38BDF8.toInt(), // Ice Cyan (matches DeepX Jarvis accent)
        0xFFEF4444.toInt(), // Vivid Red
        0xFFFBBF24.toInt(), // Solar Amber
        0xFF34D399.toInt(), // Emerald Green
        0xFFA78BFA.toInt(), // Electric Violet
        0xFFFB7185.toInt(), // Coral Pink
        0xFFFFFFFF.toInt(), // Pure White
        0xFF0F172A.toInt()  // Deep Slate
    )

    val BRUSH_PRESETS_DP: FloatArray = floatArrayOf(3f, 6f, 12f, 20f)

    fun clampBrushDp(dp: Float): Float = dp.coerceIn(MIN_BRUSH_DP, MAX_BRUSH_DP)

    fun applyAlpha(colorArgb: Int, alphaFraction: Float): Int {
        val baseAlpha = (colorArgb ushr 24) and 0xFF
        val finalAlpha = (baseAlpha * alphaFraction.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (finalAlpha shl 24) or (colorArgb and 0x00FFFFFF)
    }

    fun formatHex(colorArgb: Int, includeAlpha: Boolean = false): String {
        val mask = if (includeAlpha) colorArgb else (colorArgb and 0x00FFFFFF)
        return if (includeAlpha) {
            String.format(java.util.Locale.US, "#%08X", mask)
        } else {
            String.format(java.util.Locale.US, "#%06X", mask)
        }
    }

    /**
     * Pure-Kotlin HSV -> ARGB conversion so color picker logic is 100% JVM unit-testable.
     * hue: 0..360, sat: 0..1, value: 0..1, alpha: 0..255
     */
    fun hsvToArgb(hue: Float, sat: Float, value: Float, alpha: Int = 255): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = sat.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val a = alpha.coerceIn(0, 255)
        val c = v * s
        val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((r1 + m) * 255f).toInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f).toInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Pure-Kotlin ARGB -> Triple(hue 0..360, sat 0..1, value 0..1).
     */
    fun argbToHsv(colorArgb: Int): FloatArray {
        val r = ((colorArgb ushr 16) and 0xFF) / 255f
        val g = ((colorArgb ushr 8) and 0xFF) / 255f
        val b = (colorArgb and 0xFF) / 255f
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        val delta = maxC - minC
        val hue = when {
            delta <= 1e-6f -> 0f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val sat = if (maxC <= 1e-6f) 0f else delta / maxC
        return floatArrayOf(hue, sat, maxC)
    }
}

/**
 * Pure geometry helpers for arrow heads, normalized bounds, stroke sampling, and rotation remapping.
 */
object AnnotationGeometry {
    data class ArrowHead(val leftX: Float, val leftY: Float, val rightX: Float, val rightY: Float)
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float)

    fun normalizeBounds(x1: Float, y1: Float, x2: Float, y2: Float): Bounds = Bounds(
        left = minOf(x1, x2),
        top = minOf(y1, y2),
        right = maxOf(x1, x2),
        bottom = maxOf(y1, y2)
    )

    fun computeArrowHead(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        strokeWidthPx: Float,
        headAngleDeg: Double = 28.0
    ): ArrowHead? {
        val dx = endX - startX
        val dy = endY - startY
        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 1f) return null
        val desiredHead = (strokeWidthPx * 3.8f).coerceAtLeast(18f)
        val headLen = minOf(desiredHead, len * 0.45f)
        val angle = atan2(dy.toDouble(), dx.toDouble())
        val rad = headAngleDeg * PI / 180.0
        val leftX = (endX - headLen * cos(angle - rad)).toFloat()
        val leftY = (endY - headLen * sin(angle - rad)).toFloat()
        val rightX = (endX - headLen * cos(angle + rad)).toFloat()
        val rightY = (endY - headLen * sin(angle + rad)).toFloat()
        return ArrowHead(leftX, leftY, rightX, rightY)
    }

    fun shouldAppendPoint(
        prevX: Float,
        prevY: Float,
        nextX: Float,
        nextY: Float,
        minDistancePx: Float = 2.5f
    ): Boolean = hypot((nextX - prevX).toDouble(), (nextY - prevY).toDouble()) >= minDistancePx

    /**
     * Aspect-ratio-preserving coordinate remapping used on screen rotation or bitmap export
     * so drawn circles stay circular and arrows never skew.
     */
    fun remapPoint(
        x: Float,
        y: Float,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int
    ): Pair<Float, Float> {
        if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0 || (srcW == dstW && srcH == dstH)) {
            return x to y
        }
        val scale = minOf(dstW.toFloat() / srcW.toFloat(), dstH.toFloat() / srcH.toFloat())
        val offsetX = (dstW - srcW * scale) * 0.5f
        val offsetY = (dstH - srcH * scale) * 0.5f
        return (x * scale + offsetX) to (y * scale + offsetY)
    }

    fun remapStrokeWidth(
        strokeWidthPx: Float,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int
    ): Float {
        if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0 || (srcW == dstW && srcH == dstH)) {
            return strokeWidthPx
        }
        val scale = minOf(dstW.toFloat() / srcW.toFloat(), dstH.toFloat() / srcH.toFloat())
        return (strokeWidthPx * scale).coerceAtLeast(1f)
    }

    fun clampPressure(rawPressure: Float, isStylus: Boolean): Float {
        if (!rawPressure.isFinite() || rawPressure <= 0f) return 1.0f
        return if (isStylus) {
            rawPressure.coerceIn(0.30f, 1.55f)
        } else {
            // Most touchscreens report constant 1.0 or erratic contact area; keep finger strokes balanced
            rawPressure.coerceIn(0.85f, 1.15f)
        }
    }
}

/**
 * Thread-safe command-history document storing strokes with full undo/redo (including undoable Clear All).
 */
class AnnotationDocument(private val maxHistory: Int = DEFAULT_MAX_HISTORY) {

    private sealed interface HistoryEntry {
        data class Add(val stroke: AnnotationStroke) : HistoryEntry
        data class Clear(val removed: List<AnnotationStroke>) : HistoryEntry
    }

    private val lock = Any()
    private val strokes = ArrayList<AnnotationStroke>()
    private val undoStack = ArrayDeque<HistoryEntry>()
    private val redoStack = ArrayDeque<HistoryEntry>()
    private var nextId = 1L

    val canUndo: Boolean get() = synchronized(lock) { undoStack.isNotEmpty() }
    val canRedo: Boolean get() = synchronized(lock) { redoStack.isNotEmpty() }
    val hasContent: Boolean get() = synchronized(lock) { strokes.isNotEmpty() }
    val strokeCount: Int get() = synchronized(lock) { strokes.size }

    fun allocateId(): Long = synchronized(lock) { nextId++ }

    fun addStroke(stroke: AnnotationStroke) {
        synchronized(lock) {
            strokes.add(stroke)
            pushUndo(HistoryEntry.Add(stroke))
            redoStack.clear()
        }
    }

    fun undo(): Boolean = synchronized(lock) {
        val entry = undoStack.removeLastOrNull() ?: return false
        when (entry) {
            is HistoryEntry.Add -> {
                val idx = strokes.indexOfLast { it.id == entry.stroke.id }
                if (idx >= 0) strokes.removeAt(idx)
            }
            is HistoryEntry.Clear -> {
                strokes.clear()
                strokes.addAll(entry.removed)
            }
        }
        redoStack.addLast(entry)
        true
    }

    fun redo(): Boolean = synchronized(lock) {
        val entry = redoStack.removeLastOrNull() ?: return false
        when (entry) {
            is HistoryEntry.Add -> strokes.add(entry.stroke)
            is HistoryEntry.Clear -> strokes.clear()
        }
        undoStack.addLast(entry)
        true
    }

    fun clearAll(): Boolean = synchronized(lock) {
        if (strokes.isEmpty()) return false
        val backup = strokes.toList()
        strokes.clear()
        pushUndo(HistoryEntry.Clear(backup))
        redoStack.clear()
        true
    }

    /** Clears all strokes and history without keeping undo entries (used on full disposal). */
    fun resetCompletely() = synchronized(lock) {
        strokes.clear()
        undoStack.clear()
        redoStack.clear()
    }

    fun snapshotStrokes(): List<AnnotationStroke> = synchronized(lock) { strokes.toList() }

    private fun pushUndo(entry: HistoryEntry) {
        undoStack.addLast(entry)
        while (undoStack.size > maxHistory) {
            undoStack.removeFirst()
        }
    }

    companion object {
        const val DEFAULT_MAX_HISTORY = 120
    }
}
