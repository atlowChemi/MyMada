package atlow.chemi.mymada.documents

import android.graphics.Bitmap
import android.os.Bundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import atlow.chemi.mymada.R
import atlow.chemi.mymada.integrations.SdkAnalytics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

// A cancelled gesture render finishes before the newest one starts, bounding transient bitmap memory too.
private val rasterDispatcher = Dispatchers.IO.limitedParallelism(1)

@Composable
internal fun DocumentsScreen(kind: DocumentKind,
    onReady: () -> Unit = {},
    load: (suspend (DocumentAction) -> StoredDocument)? = null) {
    val context = LocalContext.current
    val store = remember {
        DocumentStore(File(context.filesDir, "documents")) { event, parameters ->
            SdkAnalytics.event(context, event, parameters)
        }
    }
    var attempt by remember { mutableIntStateOf(0) }
    var action by remember { mutableStateOf(DocumentAction.INITIAL) }
    var document by remember { mutableStateOf<StoredDocument?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(kind, attempt) {
        loading = true
        failed = false
        try {
            document = load?.invoke(action) ?: store.load(kind, action)
            onReady()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    atlow.chemi.mymada.ui.AppTheme {
        Column(Modifier.fillMaxSize().then(if (document != null) Modifier.background(Color.White) else Modifier)) {
            if (loading && document == null) {
                Box(Modifier.fillMaxSize().testTag("documentLoading"), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (loading) {
                Row(Modifier.fillMaxWidth().padding(16.dp).testTag("documentLoading"),
                    verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(32.dp))
                    Text(stringResource(R.string.document_loading), Modifier.padding(start = 12.dp))
                }
            }
            if (failed) {
                if (document == null) {
                    // Retain the published local ECG error artwork/locale; it never loads network content.
                    AndroidView(factory = { context ->
                        android.webkit.WebView(context).apply {
                            layoutParams = android.view.ViewGroup.LayoutParams(-1, -1)
                            settings.javaScriptEnabled = true
                            settings.blockNetworkLoads = true
                            val language = context.resources.configuration.locales[0].language
                            loadUrl("file:///android_asset/err.html?lng=$language")
                        }
                    }, onRelease = { it.destroy() }, modifier = Modifier.weight(1f).fillMaxWidth().testTag("documentError"))
                } else Text(stringResource(R.string.document_error), Modifier.padding(16.dp).testTag("documentError"))
                TextButton(onClick = { action = DocumentAction.RETRY; attempt++ }) { Text(stringResource(R.string.retry)) }
            }
            document?.let { ready ->
                // Key a refreshed file separately so visible page rasters are replaced too.
                key(ready) {
                    // Keep the first outcome even if LazyColumn disposes and recreates page zero.
                    var reported by remember { mutableStateOf(false) }
                    val pages = rememberLazyListState()
                    val current by remember {
                        derivedStateOf {
                            val layout = pages.layoutInfo
                            layout.visibleItemsInfo.maxByOrNull {
                                minOf(it.offset + it.size, layout.viewportEndOffset) -
                                    maxOf(it.offset, layout.viewportStartOffset)
                            }?.index ?: pages.firstVisibleItemIndex
                        }
                    }
                    var zooms by rememberSaveable { mutableStateOf(mapOf<Int, Float>()) }
                    val offsets = remember { mutableStateMapOf<Int, Offset>() }
                    fun zoom(index: Int) = zooms[index] ?: 1f
                    fun setZoom(index: Int, value: Float) {
                        zooms = zooms + (index to value.coerceIn(1f, 4f))
                    }
                    Row(Modifier.fillMaxWidth().testTag("documentControls"), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(stringResource(R.string.document_page, current + 1, ready.pageCount),
                                style = MaterialTheme.typography.labelLarge)
                            if (ready.cached) Text(stringResource(R.string.document_cached),
                                style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(onClick = { action = DocumentAction.REFRESH; attempt++ }, enabled = !loading) {
                            Text(stringResource(R.string.document_refresh))
                        }
                        val out = stringResource(R.string.document_zoom_out)
                        val into = stringResource(R.string.document_zoom_in)
                        IconButton(onClick = { setZoom(current, zoom(current) - .5f); offsets.remove(current) },
                            modifier = Modifier.semantics { contentDescription = out }) { Text("−", style = MaterialTheme.typography.titleLarge) }
                        IconButton(onClick = { setZoom(current, zoom(current) + .5f) },
                            modifier = Modifier.semantics { contentDescription = into }) { Text("+", style = MaterialTheme.typography.titleLarge) }
                    }
                    LazyColumn(Modifier.fillMaxSize().testTag("documentPages"), state = pages) {
                        items((0 until ready.pageCount).toList(), key = { it }) { index ->
                            DocumentPage(ready, index, zoom(index), offsets[index] ?: Offset.Zero,
                                onTransform = { factor, pan, width, height ->
                                    setZoom(index, zoom(index) * factor)
                                    val scale = (zoom(index) - 1) / 2
                                    val next = (offsets[index] ?: Offset.Zero) + pan
                                    offsets[index] = Offset(next.x.coerceIn(-width * scale, width * scale),
                                        next.y.coerceIn(-height * scale, height * scale))
                                }) { duration, failure ->
                                if (!reported) {
                                    reported = true
                                    SdkAnalytics.event(context, "document_render", Bundle().apply {
                                        putString("file_name", kind.objectName)
                                        putString("result", if (failure == null) "success" else "failure")
                                        putLong("duration_ms", duration)
                                        if (failure != null) putString("failure_category", failure)
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DocumentPage(document: StoredDocument, index: Int, zoom: Float, offset: Offset,
    onTransform: (Float, Offset, Int, Float) -> Unit, onRender: (Long, String?) -> Unit) {
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var renderedZoom by remember { mutableFloatStateOf(1f) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val label = stringResource(R.string.document_page, index + 1, document.pageCount)
    BoxWithConstraints(Modifier.fillMaxWidth().clipToBounds()) {
        val width = constraints.maxWidth
        LaunchedEffect(document, index, width, retry, zoom, offset) {
            failed = false
            val started = System.nanoTime()
            var failure: String? = null
            try {
                val height = bitmap?.let { width.toFloat() * it.height / it.width } ?: 1f
                bitmap = withContext(rasterDispatcher) {
                    renderPage(document.file, index, width, zoom, offset.x / width, offset.y / height)
                }
                renderedZoom = zoom
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                failed = true
                failure = if (error is IOException) "io" else "renderer"
            }
            if (index == 0) onRender((System.nanoTime() - started) / 1_000_000, failure)
        }
        Column(Modifier.fillMaxWidth()) {
            if (failed) {
                Text(stringResource(R.string.document_error), Modifier.padding(16.dp))
                TextButton(onClick = { retry++ }) { Text(stringResource(R.string.retry)) }
            } else bitmap?.let { image ->
                val height = width.toFloat() * image.height / image.width
                val transform = rememberTransformableState { factor, pan, _ ->
                    onTransform(factor, pan, width, height)
                }
                Image(image.asImageBitmap(), label, Modifier.fillMaxWidth()
                    .aspectRatio(image.width.toFloat() / image.height)
                    .transformable(transform, canPan = { zoom > 1f })
                    .semantics { stateDescription = "${(renderedZoom * 100).toInt()}%" })
            } ?: Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
    }
}
