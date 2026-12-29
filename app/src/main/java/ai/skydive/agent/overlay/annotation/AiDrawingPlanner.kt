package ai.skydive.agent.overlay.annotation

import ai.skydive.agent.brain.GeminiModelDiscovery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class PlannedComponent(
    val id: String,
    val description: String,
    val stage: String = "structure"
)

data class DrawingPlan(
    val objectName: String,
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val components: List<PlannedComponent>
)

data class CompletionReport(
    val complete: Boolean,
    val coveredIds: Set<String>,
    val missingIds: List<String>,
    val spanWidth: Float,
    val spanHeight: Float,
    val strokeCount: Int,
    val reason: String
)

data class AiDrawingPlanResult(
    val ok: Boolean,
    val strokes: List<NormalizedStrokeSpec>,
    val plannedComponents: List<String>,
    val coveredComponents: Set<String>,
    val missingComponents: List<String>,
    val stagesCompleted: Int,
    val summary: String,
    val errorMessage: String? = null
)

/**
 * Multi-stage AI vector drawing planner & completion engine.
 *
 * Solves incomplete single-shot Live Audio sketches (e.g., half-drawn helicopters) via:
 * 1) Component planning & spatial framing (6..12 named structural/detail/accent parts).
 * 2) Multi-stage stroke generation (Pass 1: silhouette/structure; Pass 2: details/accents).
 * 3) Rich primitive compilation (bezier, arc, ellipse, polygon, rect, arrow, line, triangle, star).
 * 4) Truncated JSON object recovery so partial streams never discard valid completed strokes.
 * 5) Programmatic completion checking + up to 2 automatic continuation passes for missing parts.
 */
class AiDrawingPlanner(
    private val apiKeyProvider: () -> String,
    private val modelRunner: (suspend (prompt: String, maxTokens: Int, temperature: Double) -> String?)? = null
) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun planAndGenerate(
        objectPrompt: String,
        preferredColor: String = "#181C23",
        canvasBox: FloatArray = floatArrayOf(140f, 240f, 860f, 760f),
        onProgress: ((String) -> Unit)? = null
    ): AiDrawingPlanResult = withContext(Dispatchers.IO) {
        val cleanPrompt = objectPrompt.trim().take(280)
        if (cleanPrompt.isEmpty()) {
            return@withContext fail("Drawing prompt was empty.")
        }
        if (modelRunner == null && apiKeyProvider().trim().isEmpty()) {
            return@withContext fail("Missing Gemini API key for multi-stage AI drawing.")
        }

        val cx1 = canvasBox.getOrElse(0) { 140f }.coerceIn(40f, 400f)
        val cy1 = canvasBox.getOrElse(1) { 240f }.coerceIn(140f, 420f)
        val cx2 = canvasBox.getOrElse(2) { 860f }.coerceIn(600f, 960f)
        val cy2 = canvasBox.getOrElse(3) { 760f }.coerceIn(560f, 920f)

        // --- Stage 1: Component decomposition ---
        onProgress?.invoke("Planning $cleanPrompt…")
        val planRaw = callGemini(buildPlanPrompt(cleanPrompt, cx1, cy1, cx2, cy2), maxTokens = 900, temperature = 0.2)
        val plan = parsePlan(planRaw, cleanPrompt, cx1, cy1, cx2, cy2)
            ?: return@withContext fail("Couldn't plan the components for '$cleanPrompt'. Check your connection or API quota.")

        val allStrokes = ArrayList<NormalizedStrokeSpec>()
        var stagesCompleted = 1

        val structureParts = plan.components.filter { it.stage == "structure" }.ifEmpty {
            plan.components.take((plan.components.size + 1) / 2)
        }
        val detailParts = plan.components.filter { p -> structureParts.none { it.id == p.id } }

        // --- Stage 2A: Primary structure & silhouette ---
        onProgress?.invoke("Sketching structure (1/3)…")
        val structRaw = callGemini(
            buildGenerationPrompt(plan, structureParts, emptyList(), preferredColor, "Primary structural silhouette & large body parts"),
            maxTokens = 2600,
            temperature = 0.25
        )
        allStrokes.addAll(parseAndCompileStrokes(structRaw, preferredColor))
        stagesCompleted++

        // --- Stage 2B: Secondary details, windows, wheels/rotors, connectors & accents ---
        if (detailParts.isNotEmpty()) {
            onProgress?.invoke("Adding details (2/3)…")
            val detailRaw = callGemini(
                buildGenerationPrompt(plan, detailParts, allStrokes, preferredColor, "Connected mechanical/visual details, windows, rims, fins, and accents"),
                maxTokens = 2800,
                temperature = 0.25
            )
            allStrokes.addAll(parseAndCompileStrokes(detailRaw, preferredColor))
            stagesCompleted++
        }

        // --- Stage 3: Completion checking & automatic continuation recovery (up to 2 passes) ---
        var report = evaluateCompletion(plan, allStrokes)
        var recoveryAttempt = 0
        while (!report.complete && recoveryAttempt < MAX_CONTINUATION_PASSES) {
            recoveryAttempt++
            val missingComponents = if (report.missingIds.isNotEmpty()) {
                plan.components.filter { it.id in report.missingIds }
            } else {
                // If tags matched but drawing was too tiny/sparse, refine the whole object
                plan.components
            }
            onProgress?.invoke("Completing missing parts (${recoveryAttempt}/$MAX_CONTINUATION_PASSES)…")
            val contRaw = callGemini(
                buildContinuationPrompt(plan, missingComponents, allStrokes, report, preferredColor),
                maxTokens = 2600,
                temperature = 0.2
            )
            val added = parseAndCompileStrokes(contRaw, preferredColor)
            if (added.isNotEmpty()) {
                allStrokes.addAll(added)
                stagesCompleted++
            }
            val nextReport = evaluateCompletion(plan, allStrokes)
            if (nextReport.coveredIds.size <= report.coveredIds.size && nextReport.strokeCount <= report.strokeCount) {
                report = nextReport
                break
            }
            report = nextReport
        }

        if (allStrokes.isEmpty()) {
            return@withContext fail("Model returned no valid strokes for '$cleanPrompt'.")
        }

        val finalSummary = if (report.complete) {
            "Completed ${plan.objectName} (${allStrokes.size} strokes, ${report.coveredIds.size}/${plan.components.size} parts)."
        } else {
            "Drew ${plan.objectName} (${allStrokes.size} strokes, ${report.coveredIds.size}/${plan.components.size} parts; missing: ${report.missingIds.joinToString(", ")})."
        }
        onProgress?.invoke(if (report.complete) "${plan.objectName} ready (${allStrokes.size} strokes)" else "Partial drawing (${allStrokes.size} strokes)")

        AiDrawingPlanResult(
            ok = true,
            strokes = allStrokes.take(ScreenAnnotationBridge.MAX_STROKES_PER_BATCH),
            plannedComponents = plan.components.map { it.id },
            coveredComponents = report.coveredIds,
            missingComponents = report.missingIds,
            stagesCompleted = stagesCompleted,
            summary = finalSummary
        )
    }

    private suspend fun callGemini(prompt: String, maxTokens: Int, temperature: Double): String? {
        modelRunner?.let { return it.invoke(prompt, maxTokens, temperature) }
        val key = apiKeyProvider().trim()
        if (key.isEmpty()) return null

        val payload = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", prompt) })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", temperature)
                put("maxOutputTokens", maxTokens)
                put("responseMimeType", "application/json")
            })
        }.toString()

        val candidates = GeminiModelDiscovery.groundedModels(key).ifEmpty {
            listOf("gemini-2.5-flash", "gemini-2.0-flash")
        }

        for (model in candidates.take(3)) {
            val text = try {
                val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                    .openConnection() as HttpURLConnection
                try {
                    conn.instanceFollowRedirects = false
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.connectTimeout = 4_000
                    conn.readTimeout = 16_000
                    conn.setRequestProperty("x-goog-api-key", key)
                    conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        GeminiModelDiscovery.httpError(code, model)
                        if (code == 404 || code == 400 || code == 429 || code >= 500) continue
                        return null
                    }
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val root = json.parseToJsonElement(body).jsonObject
                    val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("content")?.jsonObject?.get("parts")?.jsonArray.orEmpty()
                    val joined = parts.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
                        .joinToString("\n").trim()
                    if (joined.isNotEmpty()) {
                        GeminiModelDiscovery.groundedSuccess(key, model)
                        joined
                    } else null
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
                null
            }
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun fail(msg: String) = AiDrawingPlanResult(
        ok = false,
        strokes = emptyList(),
        plannedComponents = emptyList(),
        coveredComponents = emptySet(),
        missingComponents = emptyList(),
        stagesCompleted = 0,
        summary = msg,
        errorMessage = msg
    )

    companion object {
        const val MAX_CONTINUATION_PASSES = 2
        private const val MIN_SPAN_WIDTH = 160f
        private const val MIN_SPAN_HEIGHT = 120f

        private fun buildPlanPrompt(
            subject: String,
            x1: Float,
            y1: Float,
            x2: Float,
            y2: Float
        ): String = """
            You are a professional technical illustrator decomposing "$subject" into a complete, recognizable vector sketch plan for a 1000x1000 screen canvas.
            Target drawing bounds: left=${x1.toInt()}, top=${y1.toInt()}, right=${x2.toInt()}, bottom=${y2.toInt()} (fill most of this box cleanly!).
            Return ONLY valid JSON:
            {
              "object_name": "short name",
              "components": [
                {"id": "snake_case_id", "description": "clear exact visual description and position inside the box", "stage": "structure"}
              ]
            }
            Rules:
            - Include 7 to 11 distinct REQUIRED components so the drawing is unmistakably complete and detailed (never omit iconic parts: e.g., for a helicopter include fuselage_body, cockpit_windshield, side_window, rotor_mast, main_rotor_blades, tail_boom, tail_fin, tail_rotor, skid_struts, landing_skid_runner).
            - Mark major silhouette/body parts as stage "structure", and windows/rotors/wheels/limbs/details/accents as stage "detail".
        """.trimIndent()

        private fun buildGenerationPrompt(
            plan: DrawingPlan,
            targetComponents: List<PlannedComponent>,
            existingStrokes: List<NormalizedStrokeSpec>,
            preferredColor: String,
            stageLabel: String
        ): String {
            val compLines = targetComponents.joinToString("\n") { "- \"${it.id}\": ${it.description}" }
            val existingBounds = computeNormalizedBounds(existingStrokes)
            val anchorNote = if (existingBounds != null) {
                "Already drawn structure occupies x=[${existingBounds.left.toInt()}..${existingBounds.right.toInt()}], y=[${existingBounds.top.toInt()}..${existingBounds.bottom.toInt()}]. Covered IDs: ${existingStrokes.mapNotNull { it.componentTag.ifBlank { null } }.distinct().joinToString(", ")}. Attach new details precisely onto those coordinates!"
            } else {
                "Target box: x=[${plan.x1.toInt()}..${plan.x2.toInt()}], y=[${plan.y1.toInt()}..${plan.y2.toInt()}]."
            }
            return """
                Draw stage "$stageLabel" of "${plan.objectName}" using crisp, connected, well-proportioned vector primitives on a 1000x1000 canvas.
                $anchorNote
                Preferred primary ink color: "$preferredColor" (you may use subtle accent colors like "#38BDF8" for glass/windows or "#64748B" for metallic parts where helpful).

                You MUST emit AT LEAST 1 stroke for EVERY component below, tagged with its exact "component" id:
                $compLines

                Supported primitive JSON format inside {"strokes":[...]}:
                - {"component":"id","kind":"polyline","tool":"ballpoint_pen","color":"#181C23","brush_dp":4.5,"points":[[x,y],[x,y],...]}
                - {"component":"id","kind":"closed_polygon","tool":"ballpoint_pen","color":"#181C23","brush_dp":4.5,"points":[[x,y],...]}
                - {"component":"id","kind":"bezier","tool":"fountain_pen","color":"#181C23","brush_dp":4.5,"p0":[x,y],"p1":[x,y],"p2":[x,y],"p3":[x,y]} (p3 optional for quadratic)
                - {"component":"id","kind":"ellipse","tool":"circle","color":"#181C23","brush_dp":4.0,"cx":500,"cy":500,"rx":120,"ry":80}
                - {"component":"id","kind":"arc","tool":"ballpoint_pen","color":"#181C23","brush_dp":4.0,"cx":500,"cy":500,"rx":120,"ry":80,"start_deg":180,"end_deg":360}
                - {"component":"id","kind":"rect","tool":"rectangle","color":"#181C23","brush_dp":4.0,"x1":200,"y1":300,"x2":400,"y2":450}
                - {"component":"id","kind":"line","tool":"line","color":"#181C23","brush_dp":4.5,"x1":100,"y1":200,"x2":500,"y2":200}
                - {"component":"id","kind":"arrow","tool":"arrow","color":"#EF4444","brush_dp":4.0,"x1":100,"y1":200,"x2":300,"y2":200}
                - {"component":"id","kind":"triangle","tool":"triangle","color":"#181C23","brush_dp":4.0,"x1":200,"y1":200,"x2":350,"y2":350}

                Return ONLY valid JSON: {"strokes":[...]}
            """.trimIndent()
        }

        private fun buildContinuationPrompt(
            plan: DrawingPlan,
            missingComponents: List<PlannedComponent>,
            existingStrokes: List<NormalizedStrokeSpec>,
            report: CompletionReport,
            preferredColor: String
        ): String {
            val existingBounds = computeNormalizedBounds(existingStrokes)
            val boundsTxt = existingBounds?.let {
                "x=[${it.left.toInt()}..${it.right.toInt()}], y=[${it.top.toInt()}..${it.bottom.toInt()}]"
            } ?: "x=[${plan.x1.toInt()}..${plan.x2.toInt()}], y=[${plan.y1.toInt()}..${plan.y2.toInt()}]"
            val missingTxt = missingComponents.joinToString("\n") { "- \"${it.id}\": ${it.description}" }
            return """
                Quality check found "${plan.objectName}" is INCOMPLETE: ${report.reason}.
                Already drawn bounds: $boundsTxt (total strokes so far: ${existingStrokes.size}).
                Draw ONLY these missing or weak components so "${plan.objectName}" is 100% complete, connected, well-proportioned, and unmistakable:
                $missingTxt
                Primary color: "$preferredColor".
                Use exact "component" ids and crisp geometry (ellipse, bezier, arc, closed_polygon, rect, line, polyline, triangle).
                Return ONLY valid JSON: {"strokes":[...]}
            """.trimIndent()
        }

        internal fun parsePlan(
            raw: String?,
            fallbackSubject: String,
            x1: Float,
            y1: Float,
            x2: Float,
            y2: Float
        ): DrawingPlan? {
            if (raw.isNullOrBlank()) return null
            val objText = extractFirstJsonObject(raw) ?: return null
            val obj = runCatching {
                Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(objText).jsonObject
            }.getOrNull() ?: return null
            val name = obj["object_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifBlank { fallbackSubject }
            val comps = obj["components"]?.let { runCatching { it.jsonArray }.getOrNull() }
                ?.mapNotNull { el ->
                    val co = (el as? JsonObject) ?: return@mapNotNull null
                    val id = co["id"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.US)
                        ?.replace(Regex("[^a-z0-9_]+"), "_")?.trim('_').orEmpty()
                    val desc = co["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val stage = co["stage"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.US)
                        ?.takeIf { it == "structure" || it == "detail" || it == "accent" } ?: "detail"
                    if (id.isEmpty()) null else PlannedComponent(id, desc.ifBlank { id }, stage)
                }?.distinctBy { it.id }?.take(12).orEmpty()
            if (comps.size < 3) return null
            return DrawingPlan(name, x1, y1, x2, y2, comps)
        }

        /**
         * Parses JSON strokes cleanly AND recovers complete stroke objects even if a response truncates mid-array.
         */
        internal fun parseAndCompileStrokes(
            raw: String?,
            fallbackColorHex: String = "#181C23"
        ): List<NormalizedStrokeSpec> {
            if (raw.isNullOrBlank()) return emptyList()
            val parser = Json { ignoreUnknownKeys = true; isLenient = true }
            val fallbackColor = ScreenAnnotationBridge.parseColor(fallbackColorHex, AnnotationPalette.PRESET_COLORS[0])

            val fullObjects: List<JsonObject> = runCatching {
                val objText = extractFirstJsonObject(raw)
                val root = if (objText != null) parser.parseToJsonElement(objText) else parser.parseToJsonElement(raw)
                val arr: JsonArray = when (root) {
                    is JsonObject -> root["strokes"]?.jsonArray ?: JsonArray(emptyList())
                    is JsonArray -> root
                    else -> JsonArray(emptyList())
                }
                arr.mapNotNull { it as? JsonObject }
            }.getOrElse {
                recoverCompleteStrokeObjects(raw, parser)
            }

            return fullObjects.mapNotNull { compilePrimitive(it, fallbackColor) }
                .take(ScreenAnnotationBridge.MAX_STROKES_PER_BATCH)
        }

        /** Scans a potentially truncated JSON stream and extracts every complete balanced stroke object. */
        internal fun recoverCompleteStrokeObjects(raw: String, parser: Json = Json { ignoreUnknownKeys = true; isLenient = true }): List<JsonObject> {
            val out = ArrayList<JsonObject>()
            val idxStart = raw.indexOf('[')
            if (idxStart < 0) return out
            var depth = 0
            var start = -1
            var inStr = false
            var escaped = false
            for (i in idxStart until raw.length) {
                val ch = raw[i]
                if (escaped) { escaped = false; continue }
                if (inStr) {
                    if (ch == '\\') escaped = true
                    else if (ch == '"') inStr = false
                    continue
                }
                when (ch) {
                    '"' -> inStr = true
                    '{' -> {
                        if (depth == 0) start = i
                        depth++
                    }
                    '}' -> {
                        if (depth > 0) {
                            depth--
                            if (depth == 0 && start >= 0) {
                                val slice = raw.substring(start, i + 1)
                                runCatching { parser.parseToJsonElement(slice).jsonObject }.getOrNull()?.let { obj ->
                                    if (obj.containsKey("kind") || obj.containsKey("tool") || obj.containsKey("points")) {
                                        out.add(obj)
                                    }
                                }
                                start = -1
                            }
                        }
                    }
                }
            }
            return out
        }

        internal fun compilePrimitive(obj: JsonObject, fallbackColor: Int): NormalizedStrokeSpec? {
            val kind = obj["kind"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.US)
                ?: obj["tool"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.US)
                ?: "polyline"
            val toolRaw = obj["tool"]?.jsonPrimitive?.contentOrNull
            val tool = when (kind) {
                "ellipse", "circle", "oval" -> if (obj.containsKey("rx") && obj.containsKey("ry")) AnnotationTool.BALLPOINT_PEN else AnnotationTool.CIRCLE
                "arc", "bezier", "curve", "polyline", "closed_polygon", "polygon" -> ScreenAnnotationBridge.parseTool(toolRaw ?: "ballpoint_pen")
                "rect", "rectangle", "box" -> AnnotationTool.RECTANGLE
                "line" -> AnnotationTool.LINE
                "arrow" -> AnnotationTool.ARROW
                "triangle" -> AnnotationTool.TRIANGLE
                "star" -> AnnotationTool.STAR
                else -> ScreenAnnotationBridge.parseTool(toolRaw ?: kind)
            }
            val color = ScreenAnnotationBridge.parseColor(obj["color"]?.jsonPrimitive?.contentOrNull, fallbackColor)
            val brushDp = AnnotationPalette.clampBrushDp(
                (obj["brush_dp"]?.jsonPrimitive?.doubleOrNull ?: obj["width"]?.jsonPrimitive?.doubleOrNull ?: 4.0).toFloat()
            )
            val opacity = AnnotationPalette.clampOpacity(
                (obj["opacity"]?.jsonPrimitive?.doubleOrNull ?: tool.defaultOpacity().toDouble()).toFloat()
            )
            val compTag = obj["component"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.US)
                ?.replace(Regex("[^a-z0-9_]+"), "_")?.trim('_').orEmpty()

            val pts: List<Pair<Float, Float>> = when (kind) {
                "ellipse", "circle", "oval" -> {
                    val cx = obj["cx"]?.jsonPrimitive?.doubleOrNull
                    val cy = obj["cy"]?.jsonPrimitive?.doubleOrNull
                    val rx = obj["rx"]?.jsonPrimitive?.doubleOrNull ?: obj["r"]?.jsonPrimitive?.doubleOrNull
                    val ry = obj["ry"]?.jsonPrimitive?.doubleOrNull ?: rx
                    if (cx != null && cy != null && rx != null && ry != null && rx > 1.0 && ry > 1.0) {
                        if (tool == AnnotationTool.CIRCLE) {
                            listOf(
                                clampN(cx - rx) to clampN(cy - ry),
                                clampN(cx + rx) to clampN(cy + ry)
                            )
                        } else {
                            sampleEllipse(cx, cy, rx, ry, 0.0, 360.0, 28, closed = true)
                        }
                    } else extractPoints(obj)
                }
                "arc" -> {
                    val cx = obj["cx"]?.jsonPrimitive?.doubleOrNull
                    val cy = obj["cy"]?.jsonPrimitive?.doubleOrNull
                    val rx = obj["rx"]?.jsonPrimitive?.doubleOrNull ?: obj["r"]?.jsonPrimitive?.doubleOrNull
                    val ry = obj["ry"]?.jsonPrimitive?.doubleOrNull ?: rx
                    val sDeg = obj["start_deg"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                    val eDeg = obj["end_deg"]?.jsonPrimitive?.doubleOrNull ?: 180.0
                    if (cx != null && cy != null && rx != null && ry != null && rx > 1.0 && ry > 1.0) {
                        sampleEllipse(cx, cy, rx, ry, sDeg, eDeg, 20, closed = false)
                    } else extractPoints(obj)
                }
                "bezier", "curve" -> {
                    val p0 = extractPair(obj["p0"])
                    val p1 = extractPair(obj["p1"])
                    val p2 = extractPair(obj["p2"])
                    val p3 = extractPair(obj["p3"])
                    when {
                        p0 != null && p1 != null && p2 != null && p3 != null -> sampleCubicBezier(p0, p1, p2, p3, 18)
                        p0 != null && p1 != null && p2 != null -> sampleQuadBezier(p0, p1, p2, 16)
                        else -> extractPoints(obj)
                    }
                }
                "closed_polygon", "polygon" -> {
                    val rawPts = extractPoints(obj)
                    if (rawPts.size >= 3 && rawPts.first() != rawPts.last()) rawPts + rawPts.first() else rawPts
                }
                "rect", "rectangle", "box" -> {
                    val x1 = obj["x1"]?.jsonPrimitive?.doubleOrNull ?: obj["x"]?.jsonPrimitive?.doubleOrNull
                    val y1 = obj["y1"]?.jsonPrimitive?.doubleOrNull ?: obj["y"]?.jsonPrimitive?.doubleOrNull
                    val x2 = obj["x2"]?.jsonPrimitive?.doubleOrNull ?: obj["w"]?.jsonPrimitive?.doubleOrNull?.let { w -> x1?.plus(w) }
                    val y2 = obj["y2"]?.jsonPrimitive?.doubleOrNull ?: obj["h"]?.jsonPrimitive?.doubleOrNull?.let { h -> y1?.plus(h) }
                    if (x1 != null && y1 != null && x2 != null && y2 != null) {
                        listOf(clampN(x1) to clampN(y1), clampN(x2) to clampN(y2))
                    } else extractPoints(obj)
                }
                "star" -> {
                    val cx = obj["cx"]?.jsonPrimitive?.doubleOrNull
                    val cy = obj["cy"]?.jsonPrimitive?.doubleOrNull
                    val r = obj["r"]?.jsonPrimitive?.doubleOrNull
                    if (cx != null && cy != null && r != null && r > 1.0) {
                        listOf(clampN(cx - r) to clampN(cy - r), clampN(cx + r) to clampN(cy + r))
                    } else extractPoints(obj)
                }
                else -> extractPoints(obj)
            }

            if (pts.size < 2 && !tool.isInk) return null
            if (pts.isEmpty()) return null
            // Reject degenerate zero-length shapes
            if (pts.size == 2 && kotlin.math.hypot((pts[1].first - pts[0].first).toDouble(), (pts[1].second - pts[0].second).toDouble()) < 2.0) {
                return null
            }
            return NormalizedStrokeSpec(tool, color, brushDp, pts.take(ScreenAnnotationBridge.MAX_POINTS_PER_STROKE), opacity, compTag)
        }

        internal fun evaluateCompletion(plan: DrawingPlan, strokes: List<NormalizedStrokeSpec>): CompletionReport {
            val covered = strokes.mapNotNull { it.componentTag.ifBlank { null } }.toSet()
            val missing = plan.components.map { it.id }.filter { it !in covered }
            val bounds = computeNormalizedBounds(strokes)
            val spanW = bounds?.width ?: 0f
            val spanH = bounds?.height ?: 0f
            val minStrokes = maxOf(6, plan.components.size)
            val reasons = ArrayList<String>()
            if (missing.isNotEmpty()) reasons.add("missing components: ${missing.joinToString(", ")}")
            if (strokes.size < minStrokes) reasons.add("only ${strokes.size}/$minStrokes minimum strokes")
            if (spanW < MIN_SPAN_WIDTH || spanH < MIN_SPAN_HEIGHT) {
                reasons.add("drawing too small (${spanW.toInt()}x${spanH.toInt()}, expected >=${MIN_SPAN_WIDTH.toInt()}x${MIN_SPAN_HEIGHT.toInt()})")
            }
            return CompletionReport(
                complete = reasons.isEmpty(),
                coveredIds = covered,
                missingIds = missing,
                spanWidth = spanW,
                spanHeight = spanH,
                strokeCount = strokes.size,
                reason = if (reasons.isEmpty()) "All required components verified." else reasons.joinToString("; ")
            )
        }

        internal fun computeNormalizedBounds(strokes: List<NormalizedStrokeSpec>): AnnotationGeometry.Bounds? {
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var any = false
            for (s in strokes) {
                for ((x, y) in s.normalizedPoints) {
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                    any = true
                }
            }
            return if (any) AnnotationGeometry.Bounds(minX, minY, maxX, maxY) else null
        }

        private fun sampleEllipse(
            cx: Double, cy: Double, rx: Double, ry: Double,
            startDeg: Double, endDeg: Double, steps: Int, closed: Boolean
        ): List<Pair<Float, Float>> {
            val out = ArrayList<Pair<Float, Float>>(steps + 2)
            for (i in 0..steps) {
                val deg = startDeg + (endDeg - startDeg) * (i.toDouble() / steps.toDouble())
                val rad = deg * PI / 180.0
                out.add(clampN(cx + rx * cos(rad)) to clampN(cy + ry * sin(rad)))
            }
            if (closed && out.isNotEmpty() && out.first() != out.last()) out.add(out.first())
            return out
        }

        private fun sampleQuadBezier(
            p0: Pair<Float, Float>, p1: Pair<Float, Float>, p2: Pair<Float, Float>, steps: Int
        ): List<Pair<Float, Float>> = (0..steps).map { i ->
            val t = i.toFloat() / steps.toFloat()
            val u = 1f - t
            val x = u * u * p0.first + 2f * u * t * p1.first + t * t * p2.first
            val y = u * u * p0.second + 2f * u * t * p1.second + t * t * p2.second
            x.coerceIn(0f, 1000f) to y.coerceIn(0f, 1000f)
        }

        private fun sampleCubicBezier(
            p0: Pair<Float, Float>, p1: Pair<Float, Float>, p2: Pair<Float, Float>, p3: Pair<Float, Float>, steps: Int
        ): List<Pair<Float, Float>> = (0..steps).map { i ->
            val t = i.toFloat() / steps.toFloat()
            val u = 1f - t
            val x = u * u * u * p0.first + 3f * u * u * t * p1.first + 3f * u * t * t * p2.first + t * t * t * p3.first
            val y = u * u * u * p0.second + 3f * u * u * t * p1.second + 3f * u * t * t * p2.second + t * t * t * p3.second
            x.coerceIn(0f, 1000f) to y.coerceIn(0f, 1000f)
        }

        private fun extractPoints(obj: JsonObject): List<Pair<Float, Float>> {
            val out = ArrayList<Pair<Float, Float>>()
            val ptsEl = obj["points"]
            if (ptsEl is JsonArray) {
                for (pt in ptsEl) {
                    extractPair(pt)?.let { out.add(it) }
                }
            }
            if (out.isEmpty()) {
                val x1 = obj["x1"]?.jsonPrimitive?.doubleOrNull
                val y1 = obj["y1"]?.jsonPrimitive?.doubleOrNull
                val x2 = obj["x2"]?.jsonPrimitive?.doubleOrNull
                val y2 = obj["y2"]?.jsonPrimitive?.doubleOrNull
                if (x1 != null && y1 != null && x2 != null && y2 != null) {
                    out.add(clampN(x1) to clampN(y1))
                    out.add(clampN(x2) to clampN(y2))
                }
            }
            return out
        }

        private fun extractPair(el: kotlinx.serialization.json.JsonElement?): Pair<Float, Float>? = when (el) {
            is JsonArray -> {
                val x = el.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return null
                val y = el.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return null
                clampN(x) to clampN(y)
            }
            is JsonObject -> {
                val x = el["x"]?.jsonPrimitive?.doubleOrNull ?: return null
                val y = el["y"]?.jsonPrimitive?.doubleOrNull ?: return null
                clampN(x) to clampN(y)
            }
            else -> null
        }

        private fun clampN(v: Double): Float = v.toFloat().let { if (!it.isFinite()) 0f else it.coerceIn(0f, 1000f) }

        private fun extractFirstJsonObject(raw: String): String? {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            return if (start >= 0 && end > start) raw.substring(start, end + 1) else null
        }
    }
}
