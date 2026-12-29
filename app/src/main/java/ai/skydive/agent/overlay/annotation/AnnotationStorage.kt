package ai.skydive.agent.overlay.annotation

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AnnotationSaveResult(
    val ok: Boolean,
    val displayPath: String = "",
    val uriString: String? = null,
    val detail: String
)

/**
 * Persists transparent drawing PNGs and annotated screenshots into `Pictures/Deepx Annotations`
 * using scoped MediaStore on Android 10+ (zero storage permission prompt) and safe fallback
 * on Android 8–9.
 */
object AnnotationStorage {

    private const val SUBDIR_NAME = "Deepx Annotations"

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    fun exportDrawingPng(
        context: Context,
        strokes: List<AnnotationStroke>,
        width: Int,
        height: Int
    ): AnnotationSaveResult {
        if (strokes.isEmpty()) {
            return AnnotationSaveResult(ok = false, detail = "Nothing to export yet — draw something first.")
        }
        val bitmap = try {
            AnnotationRenderer.renderTransparentBitmap(strokes, width, height)
        } catch (_: OutOfMemoryError) {
            return AnnotationSaveResult(ok = false, detail = "Not enough memory to export PNG.")
        }
        return try {
            val fileName = "Deepx_Drawing_${timestamp()}.png"
            savePng(context, bitmap, fileName, successLabel = "Saved transparent PNG")
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    fun saveAnnotatedScreenshot(
        context: Context,
        backgroundBitmap: Bitmap,
        strokes: List<AnnotationStroke>
    ): AnnotationSaveResult {
        val composite = try {
            AnnotationRenderer.compositeOverBackground(backgroundBitmap, strokes)
        } catch (_: OutOfMemoryError) {
            return AnnotationSaveResult(ok = false, detail = "Not enough memory to save screenshot.")
        }
        return try {
            val fileName = "Deepx_Annotated_${timestamp()}.png"
            savePng(context, composite, fileName, successLabel = "Saved annotated screenshot")
        } finally {
            if (!composite.isRecycled) composite.recycle()
        }
    }

    private fun savePng(
        context: Context,
        bitmap: Bitmap,
        fileName: String,
        successLabel: String
    ): AnnotationSaveResult {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$SUBDIR_NAME")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = appContext.contentResolver
            val uri = runCatching {
                resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            }.getOrNull() ?: return AnnotationSaveResult(
                ok = false,
                detail = "Couldn't create PNG entry in Pictures."
            )
            return try {
                val stream = resolver.openOutputStream(uri)
                    ?: throw java.io.IOException("OutputStream unavailable")
                stream.use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG compression failed" }
                }
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
                val friendlyPath = "Pictures/$SUBDIR_NAME/$fileName"
                AnnotationSaveResult(
                    ok = true,
                    displayPath = friendlyPath,
                    uriString = uri.toString(),
                    detail = "$successLabel to $friendlyPath"
                )
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                AnnotationSaveResult(ok = false, detail = "Failed to save PNG: ${e.message ?: "I/O error"}")
            }
        }

        // Android 8.0–9.0 (API 26–28): prefer public Pictures if allowed, else app-specific Pictures
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            SUBDIR_NAME
        )
        val hasWritePerm = androidx.core.content.ContextCompat.checkSelfPermission(
            appContext,
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val targetDir = if (hasWritePerm && (publicDir.exists() || publicDir.mkdirs())) {
            publicDir
        } else {
            File(appContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: appContext.filesDir, SUBDIR_NAME)
                .apply { mkdirs() }
        }
        val outFile = File(targetDir, fileName)
        val tmpFile = File(targetDir, "$fileName.tmp")
        return try {
            FileOutputStream(tmpFile).use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG compression failed" }
            }
            check(tmpFile.renameTo(outFile)) { "Could not finalize file" }
            MediaScannerConnection.scanFile(appContext, arrayOf(outFile.absolutePath), arrayOf("image/png"), null)
            AnnotationSaveResult(
                ok = true,
                displayPath = outFile.absolutePath,
                uriString = null,
                detail = "$successLabel: $fileName"
            )
        } catch (e: Exception) {
            tmpFile.delete()
            AnnotationSaveResult(ok = false, detail = "Failed to save PNG: ${e.message ?: "I/O error"}")
        }
    }
}
