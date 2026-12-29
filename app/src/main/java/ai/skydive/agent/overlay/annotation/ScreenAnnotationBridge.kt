package ai.skydive.agent.overlay.annotation

import ai.skydive.agent.BuildConfig
import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Resolution-independent stroke spec (0..1000 normalized screen coordinates) used for
 * programmatic/AI live drawing over the system-wide annotation canvas.
 */
data class NormalizedStrokeSpec(
    val tool: AnnotationTool,
    val colorArgb: Int,
    val brushDp: Float,
    val normalizedPoints: List<Pair<Float, Float>>,
    val opacity: Float = tool.defaultOpacity(),
    val componentTag: String = ""
)

sealed interface AnnotationCommand {
    data class DrawBatch(
        val strokes: List<NormalizedStrokeSpec>,
        val clearFirst: Boolean = false,
        val animate: Boolean = true,
        val label: String = ""
    ) : AnnotationCommand

    data class StatusMessage(val message: String, val persistMs: Long = 3_000L) : AnnotationCommand
    data object Undo : AnnotationCommand
    data object Redo : AnnotationCommand
    data object Clear : AnnotationCommand
    data class SetDrawMode(val enabled: Boolean) : AnnotationCommand
    data object ExportPng : AnnotationCommand
    data object SaveAnnotatedScreenshot : AnnotationCommand
    data object Close : AnnotationCommand
}

/**
 * Thread-safe command bus and parser bridging Gemini Live Voice / Chat / AiDrawingPlanner
 * directly to [ScreenAnnotationService].
 */
object ScreenAnnotationBridge {

    const val MAX_STROKES_PER_BATCH = 64
    const val MAX_POINTS_PER_STROKE = 180

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val _commands = MutableSharedFlow<AnnotationCommand>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val commands: SharedFlow<AnnotationCommand> = _commands.asSharedFlow()
    private val pendingQueue = ConcurrentLinkedQueue<AnnotationCommand>()

    @Volatile private var serviceListening = false

    fun setServiceListening(listening: Boolean) {
        serviceListening = listening
    }

    fun drainPending(): List<AnnotationCommand> {
        val out = ArrayList<AnnotationCommand>()
        while (true) {
            val next = pendingQueue.poll() ?: break
            out.add(next)
        }
        return out
    }

    fun clearPending() {
        pendingQueue.clear()
    }

    fun dispatch(
        context: Context,
        command: AnnotationCommand,
        autoStartOverlay: Boolean = true
    ): Triple<Boolean, Boolean, String?> {
        if (!BuildConfig.ENABLE_SCREEN_CONTROL) {
            return Triple(false, false, "Screen drawing overlay is only available in the sideload build.")
        }
        if (command is AnnotationCommand.Close) {
            clearPending()
            ScreenAnnotationService.stop(context)
            return Triple(true, false, null)
        }
        if (serviceListening && ScreenAnnotationService.running.value) {
            _commands.tryEmit(command)
            return Triple(true, false, null)
        }
        if (!autoStartOverlay) {
            return Triple(false, false, "Screen drawing overlay is not open.")
        }
        if (!Settings.canDrawOverlays(context)) {
            return Triple(false, false, "Allow Display over other apps first so I can draw on screen.")
        }
        pendingQueue.add(command)
        val started = ScreenAnnotationService.start(context, initialDrawMode = false)
        return if (started) {
            Triple(true, true, null)
        } else {
            pendingQueue.remove(command)
            Triple(false, false, "Android prevented starting the drawing overlay right now.")
        }
    }

    fun parseTool(raw: String?): AnnotationTool =
        when (raw?.trim()?.lowercase(Locale.US)?.replace('-', '_')?.replace(' ', '_')) {
            "fountain", "fountain_pen", "calligraphy", "brush" -> AnnotationTool.FOUNTAIN_PEN
            "highlighter", "highlight", "marker" -> AnnotationTool.HIGHLIGHTER
            "pencil", "sketch", "graphite", "charcoal" -> AnnotationTool.PENCIL
            "eraser", "erase", "rub" -> AnnotationTool.ERASER
            "lasso", "select" -> AnnotationTool.LASSO
            "line", "straight_line" -> AnnotationTool.LINE
            "arrow", "pointer" -> AnnotationTool.ARROW
            "rectangle", "rect", "box", "square" -> AnnotationTool.RECTANGLE
            "circle", "oval", "ellipse", "ring", "spotlight" -> AnnotationTool.CIRCLE
            "triangle" -> AnnotationTool.TRIANGLE
            "star" -> AnnotationTool.STAR
            else -> AnnotationTool.BALLPOINT_PEN
        }

    fun parseColor(raw: String?, fallback: Int = AnnotationPalette.PRESET_COLORS[1]): Int {
        val clean = raw?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.isEmpty()) return fallback
        val named = when (clean) {
            "cyan", "sky", "aqua", "ice", "light_blue", "lightblue" -> 0xFF0EA5E9.toInt()
            "blue", "cobalt" -> 0xFF2563EB.toInt()
            "navy", "dark_blue" -> 0xFF1D4ED8.toInt()
            "red", "crimson", "vermilion" -> 0xFFEF4444.toInt()
            "rose", "coral", "pink" -> 0xFFFB7185.toInt()
            "yellow", "gold", "amber", "solar" -> 0xFFF59E0B.toInt()
            "orange" -> 0xFFF97316.toInt()
            "green", "emerald", "mint" -> 0xFF10B981.toInt()
            "lime" -> 0xFF84CC16.toInt()
            "purple", "violet", "lavender", "iris" -> 0xFF8B5CF6.toInt()
            "magenta" -> 0xFFEC4899.toInt()
            "white" -> 0xFFFFFFFF.toInt()
            "black", "obsidian", "dark", "graphite" -> 0xFF181C23.toInt()
            "gray", "grey", "silver" -> 0xFF64748B.toInt()
            else -> null
        }
        if (named != null) return named

        val hex = clean.removePrefix("#").removePrefix("0x")
        if (!hex.all { it in '0'..'9' || it in 'a'..'f' }) return fallback
        return when (hex.length) {
            3 -> {
                val r = "${hex[0]}${hex[0]}".toInt(16)
                val g = "${hex[1]}${hex[1]}".toInt(16)
                val b = "${hex[2]}${hex[2]}".toInt(16)
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            6 -> {
                val rgb = hex.toLongOrNull(16) ?: return fallback
                (0xFF000000L or rgb).toInt()
            }
            8 -> hex.toLongOrNull(16)?.toInt() ?: fallback
            else -> fallback
        }
    }

    fun parseStrokesJson(rawJson: String): List<NormalizedStrokeSpec> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()
        val element = runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
        val array: JsonArray? = when (element) {
            is JsonArray -> element
            is JsonObject -> element["strokes"]?.let { runCatching { it.jsonArray }.getOrNull() }
                ?: element["shapes"]?.let { runCatching { it.jsonArray }.getOrNull() }
            else -> null
        }
        if (array != null) {
            val out = ArrayList<NormalizedStrokeSpec>()
            for (item in array) {
                if (out.size >= MAX_STROKES_PER_BATCH) break
                val obj = runCatching { item.jsonObject }.getOrNull() ?: continue
                parseSingleObject(obj)?.let { out.add(it) }
            }
            return out
        }
        // Fallback: rescue complete strokes from partial/truncated JSON
        return AiDrawingPlanner.parseAndCompileStrokes(trimmed)
    }

    fun parseSingleObject(obj: JsonObject): NormalizedStrokeSpec? {
        val tool = parseTool(obj["tool"]?.jsonPrimitive?.contentOrNull ?: obj["kind"]?.jsonPrimitive?.contentOrNull)
        val defaultColor = if (tool == AnnotationTool.HIGHLIGHTER) 0xFFFACC15.toInt() else AnnotationPalette.PRESET_COLORS[1]
        val color = parseColor(obj["color"]?.jsonPrimitive?.contentOrNull, fallback = defaultColor)
        val brushDp = AnnotationPalette.clampBrushDp(
            (obj["brush_dp"]?.jsonPrimitive?.doubleOrNull
                ?: obj["width"]?.jsonPrimitive?.doubleOrNull
                ?: tool.defaultWidthDp().toDouble()).toFloat()
        )
        val opacity = AnnotationPalette.clampOpacity(
            (obj["opacity"]?.jsonPrimitive?.doubleOrNull ?: tool.defaultOpacity().toDouble()).toFloat()
        )
        val compTag = obj["component"]?.jsonPrimitive?.contentOrNull.orEmpty()

        val points = ArrayList<Pair<Float, Float>>()
        val ptsEl = obj["points"]
        if (ptsEl is JsonArray) {
            for (pt in ptsEl) {
                if (points.size >= MAX_POINTS_PER_STROKE) break
                when (pt) {
                    is JsonArray -> {
                        val x = pt.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: continue
                        val y = pt.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: continue
                        points.add(clampNorm(x) to clampNorm(y))
                    }
                    is JsonObject -> {
                        val x = pt["x"]?.jsonPrimitive?.doubleOrNull ?: continue
                        val y = pt["y"]?.jsonPrimitive?.doubleOrNull ?: continue
                        points.add(clampNorm(x) to clampNorm(y))
                    }
                    else -> Unit
                }
            }
        }

        if (points.isEmpty()) {
            val x1 = obj["x1"]?.jsonPrimitive?.doubleOrNull
            val y1 = obj["y1"]?.jsonPrimitive?.doubleOrNull
            val x2 = obj["x2"]?.jsonPrimitive?.doubleOrNull
            val y2 = obj["y2"]?.jsonPrimitive?.doubleOrNull
            if (x1 != null && y1 != null && x2 != null && y2 != null) {
                points.add(clampNorm(x1) to clampNorm(y1))
                points.add(clampNorm(x2) to clampNorm(y2))
            } else {
                val cx = obj["cx"]?.jsonPrimitive?.doubleOrNull
                val cy = obj["cy"]?.jsonPrimitive?.doubleOrNull
                val r = obj["r"]?.jsonPrimitive?.doubleOrNull
                if (cx != null && cy != null && r != null && r > 0.0) {
                    points.add(clampNorm(cx - r) to clampNorm(cy - r))
                    points.add(clampNorm(cx + r) to clampNorm(cy + r))
                }
            }
        }

        if (points.isEmpty()) return null
        if (tool.isShape && points.size == 1) {
            val (px, py) = points[0]
            points.add(px to py)
        }
        return NormalizedStrokeSpec(tool, color, brushDp, points, opacity, compTag)
    }

    fun parseDrawToolArgs(args: JsonObject): AnnotationCommand.DrawBatch? {
        val clearFirst = args["clear_first"]?.jsonPrimitive?.booleanOrNull == true
        val rawJson = args["strokes_json"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val parsed = if (rawJson.isNotEmpty()) {
            parseStrokesJson(rawJson)
        } else {
            val nested = args["strokes"]
            if (nested is JsonArray) {
                nested.mapNotNull { runCatching { it.jsonObject }.getOrNull()?.let(::parseSingleObject) }
                    .take(MAX_STROKES_PER_BATCH)
            } else {
                listOfNotNull(parseSingleObject(args))
            }
        }
        if (parsed.isEmpty()) return null
        return AnnotationCommand.DrawBatch(strokes = parsed, clearFirst = clearFirst, animate = true)
    }

    private fun clampNorm(v: Double): Float = v.toFloat().let {
        if (!it.isFinite()) 0f else it.coerceIn(0f, 1000f)
    }
}
