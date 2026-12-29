package ai.skydive.agent

import ai.skydive.agent.overlay.annotation.AnnotationCanvasView
import ai.skydive.agent.overlay.annotation.AnnotationDocument
import ai.skydive.agent.overlay.annotation.AnnotationGeometry
import ai.skydive.agent.overlay.annotation.AnnotationPalette
import ai.skydive.agent.overlay.annotation.AnnotationRenderer
import ai.skydive.agent.overlay.annotation.AnnotationStroke
import ai.skydive.agent.overlay.annotation.AnnotationTool
import ai.skydive.agent.overlay.annotation.ScreenAnnotationService
import ai.skydive.agent.overlay.annotation.StrokePoint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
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

    private fun sampleStroke(doc: AnnotationDocument, tool: AnnotationTool, color: Int = Color.CYAN): AnnotationStroke =
        AnnotationStroke(
            id = doc.allocateId(),
            tool = tool,
            colorArgb = color,
            strokeWidthPx = 8f,
            points = listOf(StrokePoint(20f, 20f), StrokePoint(120f, 120f)),
            sourceWidth = 200,
            sourceHeight = 200
        )

    @Test
    fun allEightDrawingToolsAreConfigured() {
        assertEquals(
            setOf(
                AnnotationTool.PEN,
                AnnotationTool.HIGHLIGHTER,
                AnnotationTool.PENCIL,
                AnnotationTool.ERASER,
                AnnotationTool.LINE,
                AnnotationTool.ARROW,
                AnnotationTool.RECTANGLE,
                AnnotationTool.CIRCLE
            ),
            AnnotationTool.entries.toSet()
        )
        assertTrue(AnnotationTool.HIGHLIGHTER.widthMultiplier() > AnnotationTool.PEN.widthMultiplier())
        assertTrue(AnnotationTool.PENCIL.widthMultiplier() < AnnotationTool.PEN.widthMultiplier())
        assertTrue(AnnotationTool.HIGHLIGHTER.defaultAlphaMultiplier() < 0.6f)
        assertTrue(AnnotationTool.ERASER.isEraser)
        assertTrue(AnnotationTool.ARROW.isShape)
    }

    @Test
    fun documentSupportsUndoRedoAndUndoableClearAll() {
        val doc = AnnotationDocument(maxHistory = 5)
        assertFalse(doc.canUndo)
        assertFalse(doc.canRedo)
        assertFalse(doc.hasContent)

        val s1 = sampleStroke(doc, AnnotationTool.PEN)
        val s2 = sampleStroke(doc, AnnotationTool.RECTANGLE)
        doc.addStroke(s1)
        doc.addStroke(s2)
        assertEquals(2, doc.strokeCount)
        assertTrue(doc.canUndo)
        assertFalse(doc.canRedo)

        assertTrue(doc.undo())
        assertEquals(1, doc.strokeCount)
        assertTrue(doc.canRedo)

        assertTrue(doc.redo())
        assertEquals(2, doc.strokeCount)

        // Undoable clear-all
        assertTrue(doc.clearAll())
        assertEquals(0, doc.strokeCount)
        assertTrue(doc.canUndo)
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
    fun hsvRoundTripAndHexFormattingWorkAccurately() {
        val testColors = intArrayOf(
            0xFF38BDF8.toInt(),
            0xFFEF4444.toInt(),
            0xFF34D399.toInt(),
            0xFFFBBF24.toInt(),
            0xFFA78BFA.toInt(),
            0xFFFFFFFF.toInt(),
            0xFF000000.toInt()
        )
        for (color in testColors) {
            val hsv = AnnotationPalette.argbToHsv(color)
            val reconstructed = AnnotationPalette.hsvToArgb(hsv[0], hsv[1], hsv[2], 255)
            assertTrue("R channel mismatch for ${AnnotationPalette.formatHex(color)}", abs(Color.red(color) - Color.red(reconstructed)) <= 2)
            assertTrue("G channel mismatch for ${AnnotationPalette.formatHex(color)}", abs(Color.green(color) - Color.green(reconstructed)) <= 2)
            assertTrue("B channel mismatch for ${AnnotationPalette.formatHex(color)}", abs(Color.blue(color) - Color.blue(reconstructed)) <= 2)
        }
        assertEquals("#38BDF8", AnnotationPalette.formatHex(0xFF38BDF8.toInt()))
        assertEquals("#8038BDF8", AnnotationPalette.formatHex(0x8038BDF8.toInt(), includeAlpha = true))
        assertEquals(AnnotationPalette.MIN_BRUSH_DP, AnnotationPalette.clampBrushDp(0.1f), 0.001f)
        assertEquals(AnnotationPalette.MAX_BRUSH_DP, AnnotationPalette.clampBrushDp(999f), 0.001f)
    }

    @Test
    fun geometryArrowHeadBoundsAndRotationRemappingAreAccurate() {
        val bounds = AnnotationGeometry.normalizeBounds(90f, 120f, 10f, 20f)
        assertEquals(10f, bounds.left, 0.01f)
        assertEquals(20f, bounds.top, 0.01f)
        assertEquals(90f, bounds.right, 0.01f)
        assertEquals(120f, bounds.bottom, 0.01f)

        assertNull(AnnotationGeometry.computeArrowHead(10f, 10f, 10f, 10f, 8f))
        val head = AnnotationGeometry.computeArrowHead(0f, 0f, 100f, 0f, 6f)
        assertNotNull(head)
        assertTrue(head!!.leftX < 100f && head.rightX < 100f)
        assertEquals(head.leftX, head.rightX, 0.05f)
        assertEquals(-head.leftY, head.rightY, 0.05f)

        // Portrait 100x200 -> Landscape 200x100 keeps center centered and preserves aspect ratio
        val center = AnnotationGeometry.remapPoint(50f, 100f, 100, 200, 200, 100)
        assertEquals(100f, center.first, 0.01f)
        assertEquals(50f, center.second, 0.01f)
        assertEquals(4f, AnnotationGeometry.remapStrokeWidth(8f, 100, 200, 200, 100), 0.01f)

        assertTrue(AnnotationGeometry.clampPressure(0.4f, isStylus = true) < 0.5f)
        assertTrue(AnnotationGeometry.clampPressure(0.1f, isStylus = false) >= 0.85f)
    }

    @Test
    fun rendererExportsTransparentPngAndErasesWithoutOpaqueArtifacts() {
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

        // Composite over opaque blue background with eraser on top of red stroke:
        // eraser must clear ink ONLY and leave the blue background intact!
        doc.addStroke(eraser)
        val bg = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        bg.eraseColor(Color.BLUE)
        val composite = AnnotationRenderer.compositeOverBackground(bg, doc.snapshotStrokes())
        assertEquals(Color.RED, composite.getPixel(40, 100))
        assertEquals(Color.BLUE, composite.getPixel(100, 100))
        bg.recycle()
        composite.recycle()
    }

    @Test
    fun canvasIgnoresTouchWhenDisabledAndCommitsFingerAndStylusWhenEnabled() {
        val doc = AnnotationDocument()
        val view = AnnotationCanvasView(context, doc)
        var changes = 0
        view.onDocumentChanged = { changes++ }
        view.layout(0, 0, 400, 800)

        val now = SystemClock.uptimeMillis()
        // Drawing disabled -> must return false and add zero strokes
        view.drawingEnabled = false
        val downIgnored = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 50f, 50f, 0)
        assertFalse(view.onTouchEvent(downIgnored))
        downIgnored.recycle()
        assertEquals(0, doc.strokeCount)

        // Drawing enabled -> finger stroke commits cleanly
        view.drawingEnabled = true
        view.activeTool = AnnotationTool.PEN
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 40f, 40f, 0)
        val move = MotionEvent.obtain(now, now + 16, MotionEvent.ACTION_MOVE, 120f, 160f, 0)
        val up = MotionEvent.obtain(now, now + 32, MotionEvent.ACTION_UP, 120f, 160f, 0)
        assertTrue(view.onTouchEvent(down))
        assertTrue(view.onTouchEvent(move))
        assertTrue(view.onTouchEvent(up))
        down.recycle(); move.recycle(); up.recycle()

        assertEquals(1, doc.strokeCount)
        assertEquals(1, changes)

        // Undo & redo update document state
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
        // Without overlay permission in Robolectric default state, start() safely returns false
        assertFalse(ScreenAnnotationService.start(context))
    }

    @Test
    fun annotationBridgeParsesStrokesJsonNamedColorsAndShapes() {
        val bridge = ai.skydive.agent.overlay.annotation.ScreenAnnotationBridge
        assertEquals(0xFFEF4444.toInt(), bridge.parseColor("red"))
        assertEquals(0xFF38BDF8.toInt(), bridge.parseColor("#38BDF8"))
        assertEquals(0xFFFF0000.toInt(), bridge.parseColor("#F00"))
        assertEquals(AnnotationTool.HIGHLIGHTER, bridge.parseTool("highlight"))
        assertEquals(AnnotationTool.ARROW, bridge.parseTool("pointer"))
        assertEquals(AnnotationTool.RECTANGLE, bridge.parseTool("box"))
        assertEquals(AnnotationTool.CIRCLE, bridge.parseTool("ring"))

        val raw = """
            [
              {"tool":"circle","color":"red","brush_dp":6,"cx":500,"cy":500,"r":120},
              {"tool":"arrow","color":"#38BDF8","x1":100,"y1":200,"x2":450,"y2":480},
              {"tool":"pen","color":"yellow","points":[[100,100],[200,150],[300,100]]}
            ]
        """.trimIndent()
        val parsed = bridge.parseStrokesJson(raw)
        assertEquals(3, parsed.size)
        assertEquals(AnnotationTool.CIRCLE, parsed[0].tool)
        assertEquals(380f to 380f, parsed[0].normalizedPoints[0])
        assertEquals(620f to 620f, parsed[0].normalizedPoints[1])
        assertEquals(AnnotationTool.ARROW, parsed[1].tool)
        assertEquals(AnnotationTool.PEN, parsed[2].tool)
        assertEquals(3, parsed[2].normalizedPoints.size)

        // Flat single-shape tool args work too
        val flatArgs = kotlinx.serialization.json.buildJsonObject {
            put("tool", kotlinx.serialization.json.JsonPrimitive("arrow"))
            put("color", kotlinx.serialization.json.JsonPrimitive("green"))
            put("x1", kotlinx.serialization.json.JsonPrimitive(100))
            put("y1", kotlinx.serialization.json.JsonPrimitive(100))
            put("x2", kotlinx.serialization.json.JsonPrimitive(800))
            put("y2", kotlinx.serialization.json.JsonPrimitive(800))
            put("clear_first", kotlinx.serialization.json.JsonPrimitive(true))
        }
        val batch = bridge.parseDrawToolArgs(flatArgs)
        assertNotNull(batch)
        assertTrue(batch!!.clearFirst)
        assertEquals(1, batch.strokes.size)
        assertEquals(AnnotationTool.ARROW, batch.strokes[0].tool)
    }

    @Test
    fun canvasCommitsProgrammaticNormalizedStrokesAndExposesGeminiToolsByFlavor() {
        val doc = AnnotationDocument()
        val view = AnnotationCanvasView(context, doc)
        view.layout(0, 0, 400, 800)
        val spec = ai.skydive.agent.overlay.annotation.NormalizedStrokeSpec(
            tool = AnnotationTool.CIRCLE,
            colorArgb = Color.RED,
            brushDp = 6f,
            normalizedPoints = listOf(250f to 250f, 750f to 750f)
        )
        assertTrue(view.commitProgrammaticStroke(spec, 400, 800))
        assertEquals(1, doc.strokeCount)
        val stroke = doc.snapshotStrokes().first()
        assertEquals(100f, stroke.points[0].x, 0.01f)
        assertEquals(200f, stroke.points[0].y, 0.01f)
        assertEquals(300f, stroke.points[1].x, 0.01f)
        assertEquals(600f, stroke.points[1].y, 0.01f)
        view.release()

        // Line-DSL SKETCH parser
        val cmds = ai.skydive.agent.brain.LineDslStreamParser().let { parser ->
            parser.feedChunk("""SKETCH [{"tool":"line","color":"red","x1":0,"y1":0,"x2":500,"y2":500}]""" + "\n")
        }
        assertTrue(cmds.any { it is ai.skydive.agent.brain.JarvisDslCommand.Sketch })

        // Gemini Live declarations & system prompt strictly respect flavor flag
        val db = ai.skydive.agent.core.JarvisBrainMemoryDb.getInstance(context)
        val dispatcher = ai.skydive.agent.voice.JarvisLiveToolsDispatcher(context, db)
        val declared = dispatcher.buildFunctionDeclarations().map {
            it.toString()
        }
        val hasDraw = declared.any { it.contains("\"name\":\"draw_on_screen\"") }
        val hasControl = declared.any { it.contains("\"name\":\"control_screen_drawing\"") }
        assertEquals(BuildConfig.ENABLE_SCREEN_CONTROL, hasDraw)
        assertEquals(BuildConfig.ENABLE_SCREEN_CONTROL, hasControl)

        val prompt = db.buildCompanionSystemInstruction(userName = "Tester", hasPhoneTools = true)
        assertEquals(BuildConfig.ENABLE_SCREEN_CONTROL, prompt.contains("draw_on_screen"))
        ai.skydive.agent.core.JarvisBrainMemoryDb.resetInstanceForTest()
    }
}
