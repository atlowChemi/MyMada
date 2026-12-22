package atlow.chemi.mymada.documents

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.os.Bundle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.DataInputStream
import java.io.IOException
import java.net.URL
import java.net.HttpURLConnection

internal enum class DocumentKind(val objectName: String) {
    BLS("bls[1].pdf"), ALS("als[1].pdf"), KUNTRES("kuntres.pdf")
}
internal enum class DocumentAction { INITIAL, RETRY, REFRESH }

internal data class StoredDocument(val file: File, val pageCount: Int, val cached: Boolean,
    val revision: Long = file.lastModified())

/** Public HTTPS downloads; validated copies remain in app-private storage. */
internal class DocumentStore(private val directory: File,
    private val track: (String, Bundle) -> Unit = { _, _ -> }) {
    suspend fun load(kind: DocumentKind, action: DocumentAction = DocumentAction.INITIAL,
        download: suspend (String, File) -> Unit = { path, file ->
            downloadDocument(URL(PublicAssets.url(path)).openConnection() as HttpURLConnection, file)
        }): StoredDocument = withContext(Dispatchers.IO) {
        val destination = File(directory, kind.objectName)
        if (action == DocumentAction.INITIAL && destination.exists()) {
            try {
                val stored = StoredDocument(destination, pageCount(destination), true)
                record("document_cache_hit", kind, Bundle().apply { putLong("bytes", destination.length()) })
                return@withContext stored
            } catch (_: Exception) {
                // An interrupted/invalid old copy must not prevent a fresh download.
            }
        }
        var temporary: File? = null
        val started = System.nanoTime()
        val reason = if (action != DocumentAction.INITIAL) action.name.lowercase()
            else if (destination.exists()) "corrupt_cache" else "missing"
        var result = "failure"
        var stage = DownloadCategory.STORAGE
        var bytes = 0L
        try {
            check(directory.isDirectory || directory.mkdirs())
            temporary = File.createTempFile("download-", ".pdf", directory)
            stage = DownloadCategory.NETWORK
            download(kind.objectName, temporary)
            ensureActive()
            stage = DownloadCategory.VALIDATION
            val pages = pageCount(temporary)
            bytes = temporary.length()
            stage = DownloadCategory.STORAGE
            check(temporary.renameTo(destination)) { "Cannot save document" }
            result = "success"
            StoredDocument(destination, pages, false)
        } catch (cancelled: CancellationException) {
            result = "cancelled"
            throw cancelled
        } catch (error: DownloadFailure) {
            stage = error.category
            throw error
        } finally {
            record("document_download", kind, Bundle().apply {
                putString("result", result)
                putString("reason", reason)
                if (result == "failure") putString("failure_category", stage.name.lowercase())
                putLong("bytes", if (result == "success") bytes else temporary?.length() ?: 0L)
                putLong("duration_ms", (System.nanoTime() - started) / 1_000_000)
            })
            temporary?.delete()
        }
    }

    private fun record(event: String, kind: DocumentKind, parameters: Bundle) {
        parameters.putString("file_name", kind.objectName)
        // Telemetry must never break cache reads, cleanup or a successful download.
        runCatching { track(event, parameters) }
    }
}

internal fun pageCount(file: File): Int = withPdf(file) { renderer ->
    require(renderer.pageCount > 0) { "Empty PDF" }
    renderer.pageCount
}

internal fun renderPage(file: File, index: Int, width: Int, zoom: Float = 1f,
    panX: Float = 0f, panY: Float = 0f): Bitmap = withPdf(file) { renderer ->
    require(zoom.isFinite() && zoom in 1f..4f && panX.isFinite() && panY.isFinite())
    renderer.openPage(index).use { page ->
        // Render the zoomed region, not an enlarged low-resolution bitmap; memory stays bounded at every zoom.
        val smallHeap = Runtime.getRuntime().maxMemory() <= 64L * 1024 * 1024
        val scale = minOf(width.coerceIn(1, if (smallHeap) 720 else 1440).toFloat() / page.width,
            (if (smallHeap) 1024f else 2048f) / page.height)
        Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1),
            (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Color.WHITE)
            val transform = Matrix().apply {
                setScale(scale * zoom, scale * zoom)
                postTranslate((it.width - page.width * scale * zoom) / 2 + panX * it.width,
                    (it.height - page.height * scale * zoom) / 2 + panY * it.height)
            }
            page.render(it, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }
}

// Android 7's PDFium calls share native state across renderer instances.
// ponytail: process-wide lock; revisit only if supported runtimes safely allow parallel PDF work.
private val pdfLock = Any()

private inline fun <T> withPdf(file: File, block: (PdfRenderer) -> T): T = synchronized(pdfLock) {
    // Android 7 finalizes a failed PdfRenderer constructor by closing PDFium a second time.
    // Reject non-PDF responses before entering native code. This is not full PDF validation.
    val header = ByteArray(minOf(file.length(), 1024L).toInt())
    DataInputStream(file.inputStream()).use { it.readFully(header) }
    if (!header.toString(Charsets.ISO_8859_1).contains("%PDF-")) throw IOException("Missing PDF header")
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
        PdfRenderer(descriptor).use { block(it) }
    }
}
