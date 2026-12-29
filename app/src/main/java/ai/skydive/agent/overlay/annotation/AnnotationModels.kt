package ai.skydive.agent.overlay.annotation

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.sin

/**
 * Complete Goodnotes / Samsung Notes-inspired drawing & annotation toolset.
 */
enum class AnnotationTool(
    val displayName: String,
    val isInk: Boolean = false,
    val isShape: Boolean = false,
    val isEraser: Boolean = false,
    val isSelection: Boolean = false
) {
    FOUNTAIN_PEN("Fountain Pen", isInk = true),
    BALLPOINT_PEN("Ballpoint Pen", isInk = true),
    PENCIL("Pencil", isInk = true),
    HIGHLIGHTER("Highlighter", isInk = true),
    ERASER("Eraser", isEraser = true),
    LASSO("Lasso", isSelection = true),
    LINE("Line", isShape = true),
    ARROW("Arrow", isShape = true),
    RECTANGLE("Rectangle", isShape = true),
    CIRCLE("Circle", isShape = true),
    TRIANGLE("Triangle", isShape = true),
    STAR("Star", isShape = true);

    /** Kept for compact tool-level width scaling when exporting/rendering. */
    fun widthMultiplier(): Float = when (this) {
        FOUNTAIN_PEN -> 1.15f
        BALLPOINT_PEN -> 1.0f
        PENCIL -> 0.85f
        HIGHLIGHTER -> 1.0f
        ERASER -> 1.0f
        LASSO -> 1.0f
        LINE, ARROW, RECTANGLE, CIRCLE, TRIANGLE, STAR -> 1.0f
    }

    fun defaultWidthDp(): Float = when (this) {
        FOUNTAIN_PEN -> 4.0f
        BALLPOINT_PEN -> 3.0f
        PENCIL -> 3.5f
        HIGHLIGHTER -> 18.0f
        ERASER -> 20.0f
        LASSO -> 2.0f
        LINE, ARROW, RECTANGLE, CIRCLE, TRIANGLE, STAR -> 3.5f
    }

    fun defaultOpacity(): Float = when (this) {
        HIGHLIGHTER -> 0.36f
        PENCIL -> 0.86f
        else -> 1.0f
    }

    /** Three quick thickness presets shown in the contextual sub-toolbar pill. */
    fun quickWidthPresetsDp(): FloatArray = when (this) {
        HIGHLIGHTER -> floatArrayOf(12f, 18f, 28f)
        ERASER -> floatArrayOf(12f, 22f, 34f)
        FOUNTAIN_PEN -> floatArrayOf(2.5f, 4.5f, 8.0f)
        BALLPOINT_PEN -> floatArrayOf(2.0f, 3.5f, 6.0f)
        PENCIL -> floatArrayOf(2.0f, 4.0f, 7.5f)
        else -> floatArrayOf(2.5f, 4.5f, 8.0f)
    }
}

enum class EraserMode(val label: String) {
    PIXEL("Pixel"),
    STROKE("Stroke")
}

enum class PalmRejectionMode(val label: String) {
    AUTO("Auto"),
    STYLUS_ONLY("Stylus"),
    OFF("Off")
}

data class ToolStyle(
    val colorArgb: Int,
    val widthDp: Float,
    val opacity: Float
)

data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float = 1.0f,
    val isStylus: Boolean = false,
    val timestampMs: Long = 0L,
    val tiltRad: Float = 0f
)

data class AnnotationStroke(
    val id: Long,
    val tool: AnnotationTool,
    val colorArgb: Int,
    val strokeWidthPx: Float,
    val points: List<StrokePoint>,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val opacity: Float = 1.0f,
    val componentTag: String = ""
)

/**
 * Curated Goodnotes / Samsung Notes-inspired color palette, brush limits, and pure-Kotlin HSV math.
 */
object AnnotationPalette {
    const val MIN_BRUSH_DP = 1.0f
    const val MAX_BRUSH_DP = 36.0f
    const val MIN_OPACITY = 0.10f
    const val MAX_OPACITY = 1.0f
    const val DEFAULT_BRUSH_DP = 3.5f

    val PRESET_COLORS: IntArray = intArrayOf(
        0xFF181C23.toInt(), // Graphite Black (crisp on white notes)
        0xFF2563EB.toInt(), // Royal Cobalt
        0xFFEF4444.toInt(), // Studio Vermilion
        0xFFF59E0B.toInt(), // Solar Amber
        0xFF10B981.toInt(), // Emerald Ink
        0xFF8B5CF6.toInt(), // Iris Violet
        0xFF0EA5E9.toInt(), // Sky Cyan
        0xFFFFFFFF.toInt()  // Pure White (crisp on dark apps)
    )

    val HIGHLIGHTER_COLORS: IntArray = intArrayOf(
        0xFFFACC15.toInt(), // Classic Yellow
        0xFF4ADE80.toInt(), // Mint Green
        0xFF38BDF8.toInt(), // Ice Blue
        0xFFFB7185.toInt(), // Blossom Pink
        0xFFFB923C.toInt(), // Peach Orange
        0xFFC084FC.toInt()  // Soft Lavender
    )

    val BRUSH_PRESETS_DP: FloatArray = floatArrayOf(2f, 4f, 8f, 16f)

    fun clampBrushDp(dp: Float): Float = dp.coerceIn(MIN_BRUSH_DP, MAX_BRUSH_DP)
    fun clampOpacity(opacity: Float): Float = opacity.coerceIn(MIN_OPACITY, MAX_OPACITY)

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

    /** Pure-Kotlin HSV (hue 0..360, sat 0..1, val 0..1) -> ARGB. */
    fun hsvToArgb(hue: Float, sat: Float, value: Float, alpha: Int = 255): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = sat.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val a = alpha.coerceIn(0, 255)
        val c = v * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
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

    /** Pure-Kotlin ARGB -> floatArrayOf(hue 0..360, sat 0..1, value 0..1). */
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
 * Pure geometry, calligraphy dynamics, palm rejection heuristic, hit-testing, and lasso math.
 */
object AnnotationGeometry {
    data class ArrowHead(val leftX: Float, val leftY: Float, val rightX: Float, val rightY: Float)
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f
        fun contains(x: Float, y: Float, pad: Float = 0f): Boolean =
            x >= left - pad && x <= right + pad && y >= top - pad && y <= bottom + pad
    }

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
        return ArrowHead(
            leftX = (endX - headLen * cos(angle - rad)).toFloat(),
            leftY = (endY - headLen * sin(angle - rad)).toFloat(),
            rightX = (endX - headLen * cos(angle + rad)).toFloat(),
            rightY = (endY - headLen * sin(angle + rad)).toFloat()
        )
    }

    /** Snaps nearly horizontal/vertical/45-degree lines smoothly for crisp diagrams. */
    fun snapLineAngle(x1: Float, y1: Float, x2: Float, y2: Float, thresholdDeg: Double = 6.0): Pair<Float, Float> {
        val dx = (x2 - x1).toDouble()
        val dy = (y2 - y1).toDouble()
        val len = hypot(dx, dy)
        if (len < 24.0) return x2 to y2
        val deg = atan2(dy, dx) * 180.0 / PI
        val snapped = round(deg / 45.0) * 45.0
        if (abs(deg - snapped) > thresholdDeg) return x2 to y2
        val rad = snapped * PI / 180.0
        return (x1 + (len * cos(rad)).toFloat()) to (y1 + (len * sin(rad)).toFloat())
    }

    fun computeTrianglePoints(bounds: Bounds): List<Pair<Float, Float>> = listOf(
        bounds.centerX to bounds.top,
        bounds.right to bounds.bottom,
        bounds.left to bounds.bottom
    )

    fun computeStarPoints(bounds: Bounds, spikes: Int = 5): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>(spikes * 2)
        val cx = bounds.centerX
        val cy = bounds.centerY
        val rxOuter = (bounds.width * 0.5f).coerceAtLeast(1f)
        val ryOuter = (bounds.height * 0.5f).coerceAtLeast(1f)
        val rxInner = rxOuter * 0.42f
        val ryInner = ryOuter * 0.42f
        val start = -PI / 2.0
        for (i in 0 until spikes * 2) {
            val ang = start + i * (PI / spikes)
            val isOuter = i % 2 == 0
            val rx = if (isOuter) rxOuter else rxInner
            val ry = if (isOuter) ryOuter else ryInner
            out.add((cx + (rx * cos(ang)).toFloat()) to (cy + (ry * sin(ang)).toFloat()))
        }
        return out
    }

    /**
     * Fountain pen width modulation combining stylus pressure (primary when available)
     * and stroke velocity (slow = lush thick nib, rapid flick = elegant tapered hairline).
     */
    fun computeFountainWidth(
        baseWidthPx: Float,
        pressure: Float,
        velocityPxPerMs: Float,
        isStylus: Boolean
    ): Float {
        val velNorm = (velocityPxPerMs / 2.4f).coerceIn(0f, 1f)
        val speedFactor = 1.25f - velNorm * 0.72f
        val pressFactor = if (isStylus) pressure.coerceIn(0.35f, 1.65f) else 1.0f
        return (baseWidthPx * (0.55f * speedFactor + 0.45f * pressFactor)).coerceIn(
            (baseWidthPx * 0.30f).coerceAtLeast(0.8f),
            baseWidthPx * 1.95f
        )
    }

    fun shouldAppendPoint(
        prevX: Float,
        prevY: Float,
        nextX: Float,
        nextY: Float,
        minDistancePx: Float = 2.0f
    ): Boolean = hypot((nextX - prevX).toDouble(), (nextY - prevY).toDouble()) >= minDistancePx

    /**
     * Rejects accidental wide palm resting touches when [touchMajorPx] or [touchMinorPx]
     * exceeds a realistic finger contact diameter.
     */
    fun isLikelyPalmContact(touchMajorPx: Float, touchMinorPx: Float, palmThresholdPx: Float): Boolean {
        if (palmThresholdPx <= 0f) return false
        return (touchMajorPx.isFinite() && touchMajorPx > palmThresholdPx) ||
            (touchMinorPx.isFinite() && touchMinorPx > palmThresholdPx * 0.85f)
    }

    /** Ray-casting point-in-polygon check used by Lasso Selection. */
    fun pointInPolygon(px: Float, py: Float, polygon: List<Pair<Float, Float>>): Boolean {
        if (polygon.size < 3) return false
        var inside = false
        var j = polygon.lastIndex
        for (i in polygon.indices) {
            val xi = polygon[i].first
            val yi = polygon[i].second
            val xj = polygon[j].first
            val yj = polygon[j].second
            val intersect = ((yi > py) != (yj > py)) &&
                (px < (xj - xi) * (py - yi) / ((yj - yi).let { if (abs(it) < 1e-6f) 1e-6f else it }) + xi)
            if (intersect) inside = !inside
            j = i
        }
        return inside
    }

    fun distancePointToSegment(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-6f) return hypot((px - x1).toDouble(), (py - y1).toDouble()).toFloat()
        val t = (((px - x1) * dx + (py - y1) * dy) / lenSq).coerceIn(0f, 1f)
        val projX = x1 + t * dx
        val projY = y1 + t * dy
        return hypot((px - projX).toDouble(), (py - projY).toDouble()).toFloat()
    }

    /** Aspect-ratio-preserving coordinate remapping on screen rotation / PNG export. */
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
            rawPressure.coerceIn(0.25f, 1.65f)
        } else {
            rawPressure.coerceIn(0.85f, 1.15f)
        }
    }

    fun computeStrokesBounds(strokes: List<AnnotationStroke>, dstW: Int, dstH: Int): Bounds? {
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var found = false
        for (s in strokes) {
            if (s.tool.isEraser || s.points.isEmpty()) continue
            val pad = remapStrokeWidth(s.strokeWidthPx, s.sourceWidth, s.sourceHeight, dstW, dstH) * 0.5f
            for (pt in s.points) {
                val (rx, ry) = remapPoint(pt.x, pt.y, s.sourceWidth, s.sourceHeight, dstW, dstH)
                if (rx - pad < minX) minX = rx - pad
                if (ry - pad < minY) minY = ry - pad
                if (rx + pad > maxX) maxX = rx + pad
                if (ry + pad > maxY) maxY = ry + pad
                found = true
            }
        }
        return if (found) Bounds(minX, minY, maxX, maxY) else null
    }
}

/**
 * Thread-safe annotation document with full undo/redo command history for drawing,
 * stroke erasing, lasso move/scale/recolor/duplicate/delete, and clear-all.
 */
class AnnotationDocument(private val maxHistory: Int = DEFAULT_MAX_HISTORY) {

    private sealed interface HistoryEntry {
        data class Add(val stroke: AnnotationStroke) : HistoryEntry
        data class Clear(val removed: List<AnnotationStroke>) : HistoryEntry
        data class Replace(val before: List<AnnotationStroke>, val after: List<AnnotationStroke>) : HistoryEntry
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
            is HistoryEntry.Replace -> {
                strokes.clear()
                strokes.addAll(entry.before)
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
            is HistoryEntry.Replace -> {
                strokes.clear()
                strokes.addAll(entry.after)
            }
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

    fun allNonEraserIds(): Set<Long> = synchronized(lock) {
        strokes.filter { !it.tool.isEraser }.mapTo(LinkedHashSet()) { it.id }
    }

    fun hitTestStrokeIds(x: Float, y: Float, radiusPx: Float, viewW: Int, viewH: Int): Set<Long> = synchronized(lock) {
        val hits = LinkedHashSet<Long>()
        for (s in strokes) {
            if (s.tool.isEraser || s.points.isEmpty()) continue
            val halfW = AnnotationGeometry.remapStrokeWidth(s.strokeWidthPx, s.sourceWidth, s.sourceHeight, viewW, viewH) * 0.5f
            val hitR = radiusPx + halfW
            if (s.tool.isShape && s.points.size >= 2) {
                val p0 = AnnotationGeometry.remapPoint(s.points.first().x, s.points.first().y, s.sourceWidth, s.sourceHeight, viewW, viewH)
                val p1 = AnnotationGeometry.remapPoint(s.points.last().x, s.points.last().y, s.sourceWidth, s.sourceHeight, viewW, viewH)
                val b = AnnotationGeometry.normalizeBounds(p0.first, p0.second, p1.first, p1.second)
                val nearEdge = when (s.tool) {
                    AnnotationTool.LINE, AnnotationTool.ARROW ->
                        AnnotationGeometry.distancePointToSegment(x, y, p0.first, p0.second, p1.first, p1.second) <= hitR
                    AnnotationTool.RECTANGLE -> {
                        val dTop = AnnotationGeometry.distancePointToSegment(x, y, b.left, b.top, b.right, b.top)
                        val dBot = AnnotationGeometry.distancePointToSegment(x, y, b.left, b.bottom, b.right, b.bottom)
                        val dLeft = AnnotationGeometry.distancePointToSegment(x, y, b.left, b.top, b.left, b.bottom)
                        val dRight = AnnotationGeometry.distancePointToSegment(x, y, b.right, b.top, b.right, b.bottom)
                        minOf(dTop, dBot, dLeft, dRight) <= hitR
                    }
                    else -> b.contains(x, y, hitR)
                }
                if (nearEdge) hits.add(s.id)
                continue
            }
            var matched = false
            if (s.points.size == 1) {
                val p = AnnotationGeometry.remapPoint(s.points[0].x, s.points[0].y, s.sourceWidth, s.sourceHeight, viewW, viewH)
                matched = hypot((x - p.first).toDouble(), (y - p.second).toDouble()) <= hitR
            } else {
                var prev = AnnotationGeometry.remapPoint(s.points[0].x, s.points[0].y, s.sourceWidth, s.sourceHeight, viewW, viewH)
                for (i in 1 until s.points.size) {
                    val cur = AnnotationGeometry.remapPoint(s.points[i].x, s.points[i].y, s.sourceWidth, s.sourceHeight, viewW, viewH)
                    if (AnnotationGeometry.distancePointToSegment(x, y, prev.first, prev.second, cur.first, cur.second) <= hitR) {
                        matched = true
                        break
                    }
                    prev = cur
                }
            }
            if (matched) hits.add(s.id)
        }
        hits
    }

    fun selectStrokeIdsInLasso(polygon: List<Pair<Float, Float>>, viewW: Int, viewH: Int): Set<Long> = synchronized(lock) {
        if (polygon.size < 3) return emptySet()
        val selected = LinkedHashSet<Long>()
        for (s in strokes) {
            if (s.tool.isEraser || s.points.isEmpty()) continue
            var insideCount = 0
            for (pt in s.points) {
                val (rx, ry) = AnnotationGeometry.remapPoint(pt.x, pt.y, s.sourceWidth, s.sourceHeight, viewW, viewH)
                if (AnnotationGeometry.pointInPolygon(rx, ry, polygon)) insideCount++
            }
            if (insideCount >= 1 && (insideCount.toFloat() / s.points.size.toFloat()) >= 0.35f) {
                selected.add(s.id)
            } else {
                // Also include shapes whose center falls inside the lasso loop
                val p0 = AnnotationGeometry.remapPoint(s.points.first().x, s.points.first().y, s.sourceWidth, s.sourceHeight, viewW, viewH)
                val p1 = AnnotationGeometry.remapPoint(s.points.last().x, s.points.last().y, s.sourceWidth, s.sourceHeight, viewW, viewH)
                if (AnnotationGeometry.pointInPolygon((p0.first + p1.first) * 0.5f, (p0.second + p1.second) * 0.5f, polygon)) {
                    selected.add(s.id)
                }
            }
        }
        selected
    }

    fun removeStrokes(ids: Set<Long>): Boolean = synchronized(lock) {
        if (ids.isEmpty() || strokes.isEmpty()) return false
        val before = strokes.toList()
        val removedAny = strokes.removeAll { it.id in ids }
        if (!removedAny) return false
        pushUndo(HistoryEntry.Replace(before, strokes.toList()))
        redoStack.clear()
        true
    }

    fun transformStrokes(
        ids: Set<Long>,
        dx: Float,
        dy: Float,
        scale: Float = 1f,
        pivotX: Float = 0f,
        pivotY: Float = 0f,
        viewW: Int,
        viewH: Int
    ): Boolean = synchronized(lock) {
        if (ids.isEmpty() || strokes.isEmpty()) return false
        if (abs(dx) < 0.01f && abs(dy) < 0.01f && abs(scale - 1f) < 0.001f) return false
        val before = strokes.toList()
        var changed = false
        for (i in strokes.indices) {
            val s = strokes[i]
            if (s.id !in ids) continue
            val newPts = s.points.map { pt ->
                val (rx, ry) = AnnotationGeometry.remapPoint(pt.x, pt.y, s.sourceWidth, s.sourceHeight, viewW, viewH)
                val nx = pivotX + (rx - pivotX) * scale + dx
                val ny = pivotY + (ry - pivotY) * scale + dy
                pt.copy(x = nx, y = ny)
            }
            val newW = (AnnotationGeometry.remapStrokeWidth(s.strokeWidthPx, s.sourceWidth, s.sourceHeight, viewW, viewH) * scale)
                .coerceAtLeast(1f)
            strokes[i] = s.copy(points = newPts, strokeWidthPx = newW, sourceWidth = viewW, sourceHeight = viewH)
            changed = true
        }
        if (!changed) return false
        pushUndo(HistoryEntry.Replace(before, strokes.toList()))
        redoStack.clear()
        true
    }

    fun recolorStrokes(ids: Set<Long>, colorArgb: Int): Boolean = synchronized(lock) {
        if (ids.isEmpty() || strokes.isEmpty()) return false
        val before = strokes.toList()
        var changed = false
        for (i in strokes.indices) {
            val s = strokes[i]
            if (s.id in ids && !s.tool.isEraser && s.colorArgb != colorArgb) {
                strokes[i] = s.copy(colorArgb = colorArgb)
                changed = true
            }
        }
        if (!changed) return false
        pushUndo(HistoryEntry.Replace(before, strokes.toList()))
        redoStack.clear()
        true
    }

    fun duplicateStrokes(ids: Set<Long>, offsetX: Float, offsetY: Float, viewW: Int, viewH: Int): Set<Long> = synchronized(lock) {
        if (ids.isEmpty() || strokes.isEmpty()) return emptySet()
        val before = strokes.toList()
        val newIds = LinkedHashSet<Long>()
        val clones = ArrayList<AnnotationStroke>()
        for (s in before) {
            if (s.id !in ids || s.tool.isEraser) continue
            val id = nextId++
            newIds.add(id)
            val shifted = s.points.map { pt ->
                val (rx, ry) = AnnotationGeometry.remapPoint(pt.x, pt.y, s.sourceWidth, s.sourceHeight, viewW, viewH)
                pt.copy(x = rx + offsetX, y = ry + offsetY)
            }
            val newW = AnnotationGeometry.remapStrokeWidth(s.strokeWidthPx, s.sourceWidth, s.sourceHeight, viewW, viewH)
            clones.add(s.copy(id = id, points = shifted, strokeWidthPx = newW, sourceWidth = viewW, sourceHeight = viewH))
        }
        if (clones.isEmpty()) return emptySet()
        strokes.addAll(clones)
        pushUndo(HistoryEntry.Replace(before, strokes.toList()))
        redoStack.clear()
        newIds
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
        const val DEFAULT_MAX_HISTORY = 160
    }
}
