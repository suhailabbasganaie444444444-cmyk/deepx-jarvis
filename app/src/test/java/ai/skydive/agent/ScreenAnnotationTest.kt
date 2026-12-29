package ai.skydive.agent

import ai.skydive.agent.overlay.annotation.AiDrawingPlanner
import ai.skydive.agent.overlay.annotation.AnnotationCanvasView
import ai.skydive.agent.overlay.annotation.AnnotationDocument
import ai.skydive.agent.overlay.annotation.AnnotationGeometry
import ai.skydive.agent.overlay.annotation.AnnotationPalette
import ai.skydive.agent.overlay.annotation.AnnotationRenderer
import ai.skydive.agent.overlay.annotation.AnnotationStroke
import ai.skydive.agent.overlay.annotation.AnnotationTool
import ai.skydive.agent.overlay.annotation.DrawingPlan
import ai.skydive.agent.overlay.annotation.NormalizedStrokeSpec
import ai.skydive.agent.overlay.annotation.PlannedComponent
import ai.skydive.agent.overlay.annotation.ScreenAnnotationBridge
import ai.skydive.agent.overlay.annotation.ScreenAnnotationService
import ai.skydive.agent.overlay.annotation.StrokePoint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenAnnotationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun sampleStroke(
        doc: AnnotationDocument,
        tool: AnnotationTool,
        color: Int = Color.CYAN,
        points: List<StrokePoint> = listOf(StrokePoint(20f, 20f), StrokePoint(120f, 120f)),
        opacity: Float = tool.defaultOpacity()
    ): AnnotationStroke = AnnotationStroke(
        id = doc.allocateId(),
        tool = tool,
        colorArgb = color,
        strokeWidthPx = 8f,
        points = points,
        sourceWidth = 200,
        sourceHeight = 200,
        opacity = opacity
    )

    @Test
    fun allTwelveDrawingToolsAreConfigured() {
        assertEquals(
            setOf(
                AnnotationTool.FOUNTAIN_PEN,
                AnnotationTool.BALLPOINT_PEN,
                AnnotationTool.PENCIL,
                AnnotationTool.HIGHLIGHTER,
                AnnotationTool.ERASER,
                AnnotationTool.LASSO,
                AnnotationTool.LINE,
                AnnotationTool.ARROW,
                AnnotationTool.RECTANGLE,
                AnnotationTool.CIRCLE,
                AnnotationTool.TRIANGLE,
                AnnotationTool.STAR
            ),
            AnnotationTool.entries.toSet()
        )
        assertTrue(AnnotationTool.HIGHLIGHTER.defaultWidthDp() > AnnotationTool.FOUNTAIN_PEN.defaultWidthDp())
        assertTrue(AnnotationTool.PENCIL.widthMultiplier() < AnnotationTool.BALLPOINT_PEN.widthMultiplier())
        assertTrue(AnnotationTool.HIGHLIGHTER.defaultOpacity() < 0.5f)
        assertTrue(AnnotationTool.PENCIL.defaultOpacity() in 0.7f..0.95f)
        assertTrue(AnnotationTool.FOUNTAIN_PEN.isInk)
        assertTrue(AnnotationTool.ERASER.isEraser)
        assertTrue(AnnotationTool.LASSO.isSelection)
        assertTrue(AnnotationTool.ARROW.isShape)
        assertTrue(AnnotationTool.TRIANGLE.isShape)
        assertTrue(AnnotationTool.STAR.isShape)
    }

    @Test
    fun documentSupportsUndoRedoClearAllStrokeEraserAndLassoOperations() {
        val doc = AnnotationDocument(maxHistory = 20)
        assertFalse(doc.canUndo)
        assertFalse(doc.canRedo)
        assertFalse(doc.hasContent)

        val s1 = sampleStroke(
            doc,
            AnnotationTool.FOUNTAIN_PEN,
            color = Color.BLACK,
            points = listOf(StrokePoint(20f, 20f), StrokePoint(80f, 20f), StrokePoint(80f, 80f))
        )
        val s2 = sampleStroke(
            doc,
            AnnotationTool.RECTANGLE,
            color = Color.BLUE,
            points = listOf(StrokePoint(120f, 120f), StrokePoint(180f, 180f))
        )
        doc.addStroke(s1)
        doc.addStroke(s2)
        assertEquals(2, doc.strokeCount)

        // Hit-test & stroke eraser
        val hitS1 = doc.hitTestStrokeIds(50f, 22f, radiusPx = 10f, viewW = 200, viewH = 200)
        assertEquals(setOf(s1.id), hitS1)
        assertTrue(doc.removeStrokes(hitS1))
        assertEquals(1, doc.strokeCount)
        assertTrue(doc.undo())
        assertEquals(2, doc.strokeCount)

        // Lasso selection catches s1 only
        val lassoPoly = listOf(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f)
        val selected = doc.selectStrokeIdsInLasso(lassoPoly, viewW = 200, viewH = 200)
        assertEquals(setOf(s1.id), selected)

        // Move & scale selected stroke (undoable)
        assertTrue(doc.transformStrokes(selected, dx = 10f, dy = 15f, scale = 1.5f, pivotX = 50f, pivotY = 50f, viewW = 200, viewH = 200))
        val moved = doc.snapshotStrokes().first { it.id == s1.id }
        assertTrue(moved.strokeWidthPx > s1.strokeWidthPx)
        assertTrue(doc.undo())
        assertEquals(s1.strokeWidthPx, doc.snapshotStrokes().first { it.id == s1.id }.strokeWidthPx, 0.01f)

        // Recolor selected stroke (undoable)
        assertTrue(doc.recolorStrokes(selected, Color.RED))
        assertEquals(Color.RED, doc.snapshotStrokes().first { it.id == s1.id }.colorArgb)
        assertTrue(doc.undo())
        assertEquals(Color.BLACK, doc.snapshotStrokes().first { it.id == s1.id }.colorArgb)

        // Duplicate selected stroke (undoable)
        val clonedIds = doc.duplicateStrokes(selected, offsetX = 12f, offsetY = 12f, viewW = 200, viewH = 200)
        assertEquals(1, clonedIds.size)
        assertEquals(3, doc.strokeCount)
        assertTrue(doc.undo())
        assertEquals(2, doc.strokeCount)

        // Undoable clear-all
        assertTrue(doc.clearAll())
        assertEquals(0, doc.strokeCount)
        assertTrue(doc.undo())
        assertEquals(2, doc.strokeCount)
        assertTrue(doc.redo())
        assertEquals(0, doc.strokeCount)

        // Adding a new stroke wipes redo stack
        doc.addStroke(sampleStroke(doc, AnnotationTool.CIRCLE))
        assertFalse(doc.canRedo)
        assertEquals(1, doc.strokeCount)
    }

    @Test
    fun hsvRoundTripAndPaletteLimitsWorkAccurately() {
        val testColors = intArrayOf(
            0xFF181C23.toInt(),
            0xFF2563EB.toInt(),
            0xFFEF4444.toInt(),
            0xFF10B981.toInt(),
            0xFFF59E0B.toInt(),
            0xFF8B5CF6.toInt(),
            0xFFFFFFFF.toInt(),
            0xFF000000.toInt()
        )
        for (color in testColors) {
            val hsv = AnnotationPalette.argbToHsv(color)
            val reconstructed = AnnotationPalette.hsvToArgb(hsv[0], hsv[1], hsv[2], 255)
            assertTrue("R mismatch for ${AnnotationPalette.formatHex(color)}", abs(Color.red(color) - Color.red(reconstructed)) <= 2)
            assertTrue("G mismatch for ${AnnotationPalette.formatHex(color)}", abs(Color.green(color) - Color.green(reconstructed)) <= 2)
            assertTrue("B mismatch for ${AnnotationPalette.formatHex(color)}", abs(Color.blue(color) - Color.blue(reconstructed)) <= 2)
        }
        assertEquals("#38BDF8", AnnotationPalette.formatHex(0xFF38BDF8.toInt()))
        assertEquals("#8038BDF8", AnnotationPalette.formatHex(0x8038BDF8.toInt(), includeAlpha = true))
        assertEquals(AnnotationPalette.MIN_BRUSH_DP, AnnotationPalette.clampBrushDp(0.1f), 0.001f)
        assertEquals(AnnotationPalette.MAX_BRUSH_DP, AnnotationPalette.clampBrushDp(999f), 0.001f)
        assertEquals(AnnotationPalette.MIN_OPACITY, AnnotationPalette.clampOpacity(0.01f), 0.001f)
        assertEquals(AnnotationPalette.MAX_OPACITY, AnnotationPalette.clampOpacity(3.5f), 0.001f)
    }

    @Test
    fun geometryCalligraphySnapShapesPalmRejectionAndLassoMathAreAccurate() {
        val bounds = AnnotationGeometry.normalizeBounds(90f, 120f, 10f, 20f)
        assertEquals(10f, bounds.left, 0.01f)
        assertEquals(20f, bounds.top, 0.01f)
        assertEquals(90f, bounds.right, 0.01f)
        assertEquals(120f, bounds.bottom, 0.01f)

        // Arrow head
        assertNull(AnnotationGeometry.computeArrowHead(10f, 10f, 10f, 10f, 8f))
        val head = AnnotationGeometry.computeArrowHead(0f, 0f, 100f, 0f, 6f)
        assertNotNull(head)
        assertEquals(head!!.leftX, head.rightX, 0.05f)
        assertEquals(-head.leftY, head.rightY, 0.05f)

        // Line 45-degree angle snap
        val snappedHoriz = AnnotationGeometry.snapLineAngle(0f, 0f, 100f, 4f)
        assertEquals(0f, snappedHoriz.second, 0.01f)
        val unsnapped = AnnotationGeometry.snapLineAngle(0f, 0f, 100f, 35f)
        assertEquals(35f, unsnapped.second, 0.01f)

        // Triangle & 5-pointed star vertices
        val tri = AnnotationGeometry.computeTrianglePoints(AnnotationGeometry.Bounds(0f, 0f, 100f, 100f))
        assertEquals(3, tri.size)
        assertEquals(50f to 0f, tri[0])
        val star = AnnotationGeometry.computeStarPoints(AnnotationGeometry.Bounds(0f, 0f, 100f, 100f), spikes = 5)
        assertEquals(10, star.size)

        // Fountain pen calligraphy modulation (slow + high stylus pressure > fast + light)
        val slowHeavy = AnnotationGeometry.computeFountainWidth(8f, pressure = 1.4f, velocityPxPerMs = 0.05f, isStylus = true)
        val fastLight = AnnotationGeometry.computeFountainWidth(8f, pressure = 0.4f, velocityPxPerMs = 2.5f, isStylus = true)
        assertTrue(slowHeavy > fastLight * 1.8f)

        // Palm rejection heuristic
        assertTrue(AnnotationGeometry.isLikelyPalmContact(touchMajorPx = 75f, touchMinorPx = 30f, palmThresholdPx = 56f))
        assertFalse(AnnotationGeometry.isLikelyPalmContact(touchMajorPx = 22f, touchMinorPx = 18f, palmThresholdPx = 56f))

        // Point-in-polygon & distance-to-segment
        val sq = listOf(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f)
        assertTrue(AnnotationGeometry.pointInPolygon(50f, 50f, sq))
        assertFalse(AnnotationGeometry.pointInPolygon(150f, 50f, sq))
        assertEquals(5f, AnnotationGeometry.distancePointToSegment(50f, 5f, 0f, 0f, 100f, 0f), 0.01f)

        // Portrait -> Landscape remapping
        val center = AnnotationGeometry.remapPoint(50f, 100f, 100, 200, 200, 100)
        assertEquals(100f, center.first, 0.01f)
        assertEquals(50f, center.second, 0.01f)
        assertEquals(4f, AnnotationGeometry.remapStrokeWidth(8f, 100, 200, 200, 100), 0.01f)
    }

    @Test
    fun rendererDrawsFountainPencilHighlighterShapesAndClearsWithEraser() {
        val doc = AnnotationDocument()
        val line = AnnotationStroke(
            id = doc.allocateId(),
            tool = AnnotationTool.LINE,
            colorArgb = Color.RED,
            strokeWidthPx = 20f,
            points = listOf(StrokePoint(20f, 100f), StrokePoint(180f, 100f)),
            sourceWidth = 200,
            sourceHeight = 200
        )
        val eraser = AnnotationStroke(
            id = doc.allocateId(),
            tool = AnnotationTool.ERASER,
            colorArgb = Color.TRANSPARENT,
            strokeWidthPx = 20f,
            points = listOf(StrokePoint(100f, 100f), StrokePoint(100f, 100f)),
            sourceWidth = 200,
            sourceHeight = 200
        )
        doc.addStroke(line)

        val transparentBmp = AnnotationRenderer.renderTransparentBitmap(doc.snapshotStrokes(), 200, 200)
        assertEquals(0, Color.alpha(transparentBmp.getPixel(5, 5)))
        assertEquals(Color.RED, transparentBmp.getPixel(100, 100))
        transparentBmp.recycle()

        // Composite over opaque blue background with eraser on top of red stroke
        doc.addStroke(eraser)
        val bg = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        bg.eraseColor(Color.BLUE)
        val composite = AnnotationRenderer.compositeOverBackground(bg, doc.snapshotStrokes())
        assertEquals(Color.RED, composite.getPixel(40, 100))
        assertEquals(Color.BLUE, composite.getPixel(100, 100))
        bg.recycle()
        composite.recycle()

        // Exercise fountain pen, textured pencil, semi-transparent highlighter, triangle, star, and release()
        val showcaseDoc = AnnotationDocument()
        showcaseDoc.addStroke(
            sampleStroke(
                showcaseDoc,
                AnnotationTool.FOUNTAIN_PEN,
                Color.BLACK,
                listOf(
                    StrokePoint(10f, 30f, pressure = 0.6f, isStylus = true, timestampMs = 0L),
                    StrokePoint(60f, 35f, pressure = 1.3f, isStylus = true, timestampMs = 40L),
                    StrokePoint(140f, 25f, pressure = 0.4f, isStylus = true, timestampMs = 60L)
                )
            )
        )
        showcaseDoc.addStroke(
            sampleStroke(
                showcaseDoc,
                AnnotationTool.PENCIL,
                Color.DKGRAY,
                listOf(StrokePoint(20f, 70f), StrokePoint(90f, 74f), StrokePoint(160f, 70f))
            )
        )
        showcaseDoc.addStroke(
            sampleStroke(
                showcaseDoc,
                AnnotationTool.HIGHLIGHTER,
                0xFFFACC15.toInt(),
                listOf(StrokePoint(20f, 110f), StrokePoint(160f, 110f)),
                opacity = 0.36f
            )
        )
        showcaseDoc.addStroke(
            sampleStroke(
                showcaseDoc,
                AnnotationTool.TRIANGLE,
                Color.MAGENTA,
                listOf(StrokePoint(20f, 130f), StrokePoint(80f, 190f))
            )
        )
        showcaseDoc.addStroke(
            sampleStroke(
                showcaseDoc,
                AnnotationTool.STAR,
                0xFF2563EB.toInt(),
                listOf(StrokePoint(110f, 130f), StrokePoint(180f, 190f))
            )
        )
        val outBmp = AnnotationRenderer.renderTransparentBitmap(showcaseDoc.snapshotStrokes(), 200, 200)
        // Highlighter pixel should be translucent (0 < alpha < 200)
        val hlAlpha = Color.alpha(outBmp.getPixel(90, 110))
        assertTrue("Expected translucent highlighter alpha, got $hlAlpha", hlAlpha in 20..200)
        // Fountain pen & pencil rendered visible ink
        assertTrue(Color.alpha(outBmp.getPixel(60, 35)) > 128)
        assertTrue(Color.alpha(outBmp.getPixel(90, 74)) > 40)
        outBmp.recycle()

        val renderer = AnnotationRenderer()
        renderer.release()
    }

    @Test
    fun canvasIgnoresTouchWhenDisabledAndCommitsFingerWhenEnabled() {
        val doc = AnnotationDocument()
        val view = AnnotationCanvasView(context, doc)
        var changes = 0
        view.onDocumentChanged = { changes++ }
        view.layout(0, 0, 400, 800)

        val now = SystemClock.uptimeMillis()
        view.drawingEnabled = false
        val downIgnored = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 50f, 50f, 0)
        assertFalse(view.onTouchEvent(downIgnored))
        downIgnored.recycle()
        assertEquals(0, doc.strokeCount)

        view.drawingEnabled = true
        view.activeTool = AnnotationTool.BALLPOINT_PEN
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 40f, 40f, 0)
        val move = MotionEvent.obtain(now, now + 16, MotionEvent.ACTION_MOVE, 120f, 160f, 0)
        val up = MotionEvent.obtain(now, now + 32, MotionEvent.ACTION_UP, 120f, 160f, 0)
        assertTrue(view.onTouchEvent(down))
        assertTrue(view.onTouchEvent(move))
        assertTrue(view.onTouchEvent(up))
        down.recycle(); move.recycle(); up.recycle()

        assertEquals(1, doc.strokeCount)
        assertEquals(1, changes)
        assertTrue(view.undo())
        assertEquals(0, doc.strokeCount)
        assertTrue(view.redo())
        assertEquals(1, doc.strokeCount)
        assertTrue(view.clearAll())
        assertEquals(0, doc.strokeCount)

        view.release()
    }

    @Test
    fun annotationServiceManifestIsRestrictedToSideloadFlavor() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_SERVICES
        )
        val hasService = info.services.orEmpty().any {
            it.name.endsWith("ScreenAnnotationService")
        }
        assertEquals(BuildConfig.ENABLE_SCREEN_CONTROL, hasService)
        assertFalse(ScreenAnnotationService.start(context))
    }

    @Test
    fun aiDrawingPlannerRunsMultiStageCompletionAndRecoversTruncatedJson() = runBlocking {
        var callIndex = 0
        val progressEvents = ArrayList<String>()
        val planner = AiDrawingPlanner(
            apiKeyProvider = { "test-key" },
            modelRunner = { prompt, _, _ ->
                callIndex++
                when (callIndex) {
                    1 -> """
                        {
                          "object_name": "Helicopter",
                          "components": [
                            {"id": "fuselage_body", "description": "main oval cabin", "stage": "structure"},
                            {"id": "tail_boom", "description": "long tapering tail", "stage": "structure"},
                            {"id": "main_rotor_blades", "description": "wide top blades", "stage": "detail"},
                            {"id": "cockpit_windshield", "description": "curved front glass", "stage": "detail"},
                            {"id": "tail_rotor", "description": "spinning rear rotor", "stage": "detail"},
                            {"id": "landing_skid_runner", "description": "horizontal bottom skids", "stage": "detail"}
                          ]
                        }
                    """.trimIndent()
                    2 -> """
                        {"strokes":[
                          {"component":"fuselage_body","kind":"ellipse","cx":420,"cy":500,"rx":150,"ry":90,"color":"#181C23","brush_dp":4.5},
                          {"component":"tail_boom","kind":"closed_polygon","points":[[550,480],[810,465],[810,490],[550,515]],"color":"#181C23","brush_dp":4.0}
                        ]}
                    """.trimIndent()
                    3 -> """
                        {"strokes":[
                          {"component":"main_rotor_blades","kind":"line","x1":180,"y1":350,"x2":660,"y2":350,"color":"#181C23","brush_dp":5.0},
                          {"component":"cockpit_windshield","kind":"arc","cx":360,"cy":485,"rx":75,"ry":55,"start_deg":180,"end_deg":275,"color":"#0EA5E9","brush_dp":4.0}
                        ]}
                    """.trimIndent()
                    // Continuation pass fills the missing tail_rotor and landing_skid_runner!
                    else -> {
                        assertTrue("Continuation prompt should ask for tail_rotor", prompt.contains("tail_rotor"))
                        assertTrue("Continuation prompt should ask for landing_skid_runner", prompt.contains("landing_skid_runner"))
                        """
                            {"strokes":[
                              {"component":"tail_rotor","kind":"ellipse","cx":815,"cy":475,"rx":28,"ry":28,"color":"#EF4444","brush_dp":3.5},
                              {"component":"landing_skid_runner","kind":"bezier","p0":[260,625],"p1":[420,630],"p2":[560,625],"color":"#181C23","brush_dp":5.0}
                            ]}
                        """.trimIndent()
                    }
                }
            }
        )

        val result = planner.planAndGenerate(
            objectPrompt = "helicopter",
            preferredColor = "#181C23",
            onProgress = { progressEvents.add(it) }
        )
        assertTrue(result.ok)
        assertTrue("Expected at least 4 calls (plan + struct + detail + continuation), got $callIndex", callIndex >= 4)
        assertTrue(result.missingComponents.isEmpty())
        assertEquals(6, result.coveredComponents.size)
        assertEquals(6, result.strokes.size)
        assertTrue(progressEvents.isNotEmpty())
        // Verify ellipse compiled to multi-point smooth curve (>20 points)
        assertTrue(result.strokes.first().normalizedPoints.size >= 25)

        // Verify truncated JSON recovery preserves completed strokes before EOF cut
        val truncated = """
            {"strokes":[
              {"component":"a","kind":"line","x1":100,"y1":200,"x2":400,"y2":200,"color":"#181C23"},
              {"component":"b","kind":"triangle","x1":200,"y1":200,"x2":350,"y2":350,"color":"#EF4444"},
              {"component":"c","kind":"polyline","points":[[100,100],[200
        """.trimIndent()
        val recovered = AiDrawingPlanner.parseAndCompileStrokes(truncated)
        assertEquals(2, recovered.size)
        assertEquals(AnnotationTool.LINE, recovered[0].tool)
        assertEquals(AnnotationTool.TRIANGLE, recovered[1].tool)
        assertEquals("a", recovered[0].componentTag)

        // Verify completion report catches incomplete span / missing ids
        val plan = DrawingPlan(
            objectName = "Tiny",
            x1 = 100f, y1 = 100f, x2 = 800f, y2 = 800f,
            components = listOf(
                PlannedComponent("body", "body"),
                PlannedComponent("wing", "wing"),
                PlannedComponent("tail", "tail")
            )
        )
        val incomplete = AiDrawingPlanner.evaluateCompletion(
            plan,
            listOf(NormalizedStrokeSpec(AnnotationTool.LINE, Color.BLACK, 4f, listOf(100f to 100f, 120f to 110f), componentTag = "body"))
        )
        assertFalse(incomplete.complete)
        assertEquals(listOf("wing", "tail"), incomplete.missingIds)
    }

    @Test
    fun annotationBridgeParsesAllTwelveToolsOpacityAndComponentTag() {
        assertEquals(0xFFEF4444.toInt(), ScreenAnnotationBridge.parseColor("red"))
        assertEquals(0xFF38BDF8.toInt(), ScreenAnnotationBridge.parseColor("#38BDF8"))
        assertEquals(0xFFFF0000.toInt(), ScreenAnnotationBridge.parseColor("#F00"))
        assertEquals(AnnotationTool.FOUNTAIN_PEN, ScreenAnnotationBridge.parseTool("fountain_pen"))
        assertEquals(AnnotationTool.BALLPOINT_PEN, ScreenAnnotationBridge.parseTool("pen"))
        assertEquals(AnnotationTool.HIGHLIGHTER, ScreenAnnotationBridge.parseTool("highlight"))
        assertEquals(AnnotationTool.LASSO, ScreenAnnotationBridge.parseTool("select"))
        assertEquals(AnnotationTool.ARROW, ScreenAnnotationBridge.parseTool("pointer"))
        assertEquals(AnnotationTool.RECTANGLE, ScreenAnnotationBridge.parseTool("box"))
        assertEquals(AnnotationTool.CIRCLE, ScreenAnnotationBridge.parseTool("ring"))
        assertEquals(AnnotationTool.TRIANGLE, ScreenAnnotationBridge.parseTool("triangle"))
        assertEquals(AnnotationTool.STAR, ScreenAnnotationBridge.parseTool("star"))

        val raw = """
            [
              {"tool":"circle","color":"red","brush_dp":6,"cx":500,"cy":500,"r":120,"component":"body"},
              {"tool":"arrow","color":"#38BDF8","x1":100,"y1":200,"x2":450,"y2":480,"opacity":0.75},
              {"tool":"pen","color":"yellow","points":[[100,100],[200,150],[300,100]]}
            ]
        """.trimIndent()
        val parsed = ScreenAnnotationBridge.parseStrokesJson(raw)
        assertEquals(3, parsed.size)
        assertEquals(AnnotationTool.CIRCLE, parsed[0].tool)
        assertEquals("body", parsed[0].componentTag)
        assertEquals(380f to 380f, parsed[0].normalizedPoints[0])
        assertEquals(620f to 620f, parsed[0].normalizedPoints[1])
        assertEquals(AnnotationTool.ARROW, parsed[1].tool)
        assertEquals(0.75f, parsed[1].opacity, 0.001f)
        assertEquals(AnnotationTool.BALLPOINT_PEN, parsed[2].tool)
        assertEquals(3, parsed[2].normalizedPoints.size)

        val flatArgs = buildJsonObject {
            put("tool", JsonPrimitive("star"))
            put("color", JsonPrimitive("green"))
            put("x1", JsonPrimitive(100))
            put("y1", JsonPrimitive(100))
            put("x2", JsonPrimitive(800))
            put("y2", JsonPrimitive(800))
            put("clear_first", JsonPrimitive(true))
        }
        val batch = ScreenAnnotationBridge.parseDrawToolArgs(flatArgs)
        assertNotNull(batch)
        assertTrue(batch!!.clearFirst)
        assertEquals(AnnotationTool.STAR, batch.strokes[0].tool)
    }

    @Test
    fun canvasCommitsProgrammaticNormalizedStrokesAndExposesGeminiToolsByFlavor() {
        val doc = AnnotationDocument()
        val view = AnnotationCanvasView(context, doc)
        view.layout(0, 0, 400, 800)
        val spec = NormalizedStrokeSpec(
            tool = AnnotationTool.CIRCLE,
            colorArgb = Color.RED,
            brushDp = 6f,
            normalizedPoints = listOf(250f to 250f, 750f to 750f),
            opacity = 0.85f,
            componentTag = "target_ring"
        )
        assertTrue(view.commitProgrammaticStroke(spec, 400, 800))
        assertEquals(1, doc.strokeCount)
        val stroke = doc.snapshotStrokes().first()
        assertEquals(100f, stroke.points[0].x, 0.01f)
        assertEquals(200f, stroke.points[0].y, 0.01f)
        assertEquals(300f, stroke.points[1].x, 0.01f)
        assertEquals(600f, stroke.points[1].y, 0.01f)
        assertEquals(0.85f, stroke.opacity, 0.001f)
        assertEquals("target_ring", stroke.componentTag)
        view.release()

        // Line-DSL SKETCH parser accepts prompt JSON
        val cmds = ai.skydive.agent.brain.LineDslStreamParser().let { parser ->
            parser.feedChunk("""SKETCH {"prompt":"helicopter","color":"#181C23"}""" + "\n")
        }
        assertTrue(cmds.any { it is ai.skydive.agent.brain.JarvisDslCommand.Sketch })

        // Gemini Live declarations & system prompt strictly respect flavor flag
        val db = ai.skydive.agent.core.JarvisBrainMemoryDb.getInstance(context)
        val dispatcher = ai.skydive.agent.voice.JarvisLiveToolsDispatcher(context, db)
        val declared = dispatcher.buildFunctionDeclarations().map { it.toString() }
        val drawDecl = declared.firstOrNull { it.contains("\"name\":\"draw_on_screen\"") }
        val hasControl = declared.any { it.contains("\"name\":\"control_screen_drawing\"") }
        assertEquals(BuildConfig.ENABLE_SCREEN_CONTROL, drawDecl != null)
        assertEquals(BuildConfig.ENABLE_SCREEN_CONTROL, hasControl)
        if (BuildConfig.ENABLE_SCREEN_CONTROL) {
            assertTrue("draw_on_screen should advertise prompt param", drawDecl!!.contains("\"prompt\""))
        }

        val prompt = db.buildCompanionSystemInstruction(userName = "Tester", hasPhoneTools = true)
        assertEquals(BuildConfig.ENABLE_SCREEN_CONTROL, prompt.contains("draw_on_screen"))
        ai.skydive.agent.core.JarvisBrainMemoryDb.resetInstanceForTest()
    }
}
