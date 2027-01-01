package atlow.chemi.mymada.documents

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Bundle
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.DataInputStream
import java.io.IOException
import java.net.URL
import java.net.HttpURLConnection
import java.security.MessageDigest
import org.json.JSONObject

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

internal data class PageLink(val target: Int, val bounds: RectF)

// Prefer verified contents rows on every Android version. Never apply them to another edition.
internal fun indexedLinks(file: File, assets: android.content.res.AssetManager): JSONObject? {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    val hash = digest.digest().joinToString("") { "%02x".format(it) }
    return assets.open("document-links.json").bufferedReader().use { JSONObject(it.readText()).optJSONObject(hash) }
}

internal fun renderPage(file: File, index: Int, width: Int, zoom: Float = 1f,
    panX: Float = 0f, panY: Float = 0f, linkIndex: JSONObject? = null,
    links: MutableList<PageLink>? = null): Bitmap = withPdf(file) { renderer ->
    require(zoom.isFinite() && zoom in 1f..4f && panX.isFinite() && panY.isFinite())
    renderer.openPage(index).use { page ->
        // Render the zoomed region, not an enlarged low-resolution bitmap; memory stays bounded at every zoom.
        val smallHeap = Runtime.getRuntime().maxMemory() <= 64L * 1024 * 1024
        val scale = minOf(width.coerceIn(1, if (smallHeap) 720 else 1440).toFloat() / page.width,
            (if (smallHeap) 1024f else 2048f) / page.height)
        createBitmap((page.width * scale).toInt().coerceAtLeast(1),
            (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Color.WHITE)
            val transform = Matrix().apply {
                setScale(scale * zoom, scale * zoom)
                postTranslate((it.width - page.width * scale * zoom) / 2 + panX * it.width,
                    (it.height - page.height * scale * zoom) / 2 + panY * it.height)
            }
            page.render(it, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            if (links != null) {
                fun add(target: Int, bounds: RectF) {
                    if (target !in 0 until renderer.pageCount) return
                    transform.mapRect(bounds)
                    links.add(PageLink(target, bounds))
                }
                if (linkIndex == null && Build.VERSION.SDK_INT >= 35) {
                    // A malformed annotation must not prevent reading the rendered page.
                    try {
                        for (link in page.gotoLinks) for (bounds in link.bounds) {
                            add(link.destination.pageNumber, RectF(bounds))
                        }
                    } catch (_: RuntimeException) { links.clear() }
                } else linkIndex?.optJSONArray(index.toString())?.let { rows ->
                    for (i in 0 until rows.length()) {
                        val row = rows.getJSONArray(i)
                        val x = page.width / 10000f
                        val y = page.height / 10000f
                        add(row.getInt(0), RectF(row.getInt(1) * x, row.getInt(2) * y,
                            row.getInt(3) * x, row.getInt(4) * y))
                    }
                }
            }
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
