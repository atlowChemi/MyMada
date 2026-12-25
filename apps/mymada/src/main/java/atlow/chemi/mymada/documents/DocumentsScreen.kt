package atlow.chemi.mymada.documents

import android.graphics.Bitmap
import android.os.Bundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.viewinterop.AndroidView
import atlow.chemi.mymada.R
import atlow.chemi.mymada.integrations.SdkAnalytics
import atlow.chemi.mymada.ui.AppDialogContent
import atlow.chemi.mymada.ui.AppDialogButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
        val ready = document
        if (ready == null) Column(Modifier.fillMaxSize()) {
            if (loading) {
                Box(Modifier.fillMaxSize().testTag("documentLoading"), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (failed) {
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
                TextButton(onClick = { action = DocumentAction.RETRY; attempt++ }) { Text(stringResource(R.string.retry)) }
            }
        } else key(ready) {
            Box(Modifier.fillMaxSize().background(Color.White)) {
                // Refresh feedback must not resize the viewport and change the most-visible page.
                Column {
                    // Keep the first outcome even if LazyColumn disposes and recreates page zero.
                    var reported by remember { mutableStateOf(false) }
                    val pages = rememberLazyListState()
                    val scope = rememberCoroutineScope()
                    val linkIndex = remember {
                        lazy { if (kind == DocumentKind.KUNTRES) null else indexedLinks(ready.file, context.assets) }
                    }
                    var picking by rememberSaveable { mutableStateOf(false) }
                    fun jump(index: Int) {
                        picking = false
                        scope.launch { pages.scrollToItem(index) }
                    }
                    if (picking) PagePicker(ready.pageCount, linkIndex, { picking = false }, ::jump)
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
                        Column(Modifier.weight(1f).clickable(role = Role.Button,
                            onClickLabel = stringResource(R.string.document_go_to_page)) { picking = true }
                            .heightIn(min = 48.dp).padding(start = 8.dp), verticalArrangement = Arrangement.Center) {
                            Text(stringResource(R.string.document_page, current + 1, ready.pageCount),
                                style = MaterialTheme.typography.labelLarge, textDecoration = TextDecoration.Underline)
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
                                linkIndex = linkIndex, onJump = ::jump,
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
                if (loading) {
                    val label = stringResource(R.string.document_loading)
                    CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("documentLoading")
                        .semantics { contentDescription = label })
                } else if (failed) {
                    val host = remember { SnackbarHostState() }
                    val message = stringResource(R.string.document_refresh_failed)
                    val retry = stringResource(R.string.retry)
                    LaunchedEffect(host) {
                        if (host.showSnackbar(message, retry, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                            action = DocumentAction.RETRY
                            attempt++
                        }
                    }
                    SnackbarHost(host, Modifier.align(Alignment.BottomCenter).testTag("documentError"))
                }
            }
        }
    }
}

@Composable
private fun PagePicker(count: Int, linkIndex: Lazy<org.json.JSONObject?>, dismiss: () -> Unit, onJump: (Int) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val target = input.toIntOrNull()?.takeIf { it in 1..count && input.all(Char::isDigit) }
    val contents by produceState<org.json.JSONArray?>(null, linkIndex) {
        value = withContext(Dispatchers.IO) { linkIndex.value?.optJSONArray("contents") }
    }
    fun submit() { if (target != null) onJump(target - 1) }
    Dialog(onDismissRequest = dismiss) {
        AppDialogContent(title = stringResource(R.string.document_go_to_page), scrollContent = false, buttons = {
            AppDialogButton(android.R.string.cancel, "pageCancel", onClick = dismiss)
            AppDialogButton(R.string.ok, "pageGo", enabled = target != null, onClick = ::submit)
        }) {
            OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth().padding(horizontal = 24.dp).testTag("pageNumber"),
                singleLine = true, isError = input.isNotEmpty() && target == null,
                label = { Text(stringResource(R.string.document_page_range, count)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }))
            contents?.let { entries ->
                Text(stringResource(R.string.document_contents), style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).semantics { heading() })
                LazyColumn(Modifier.weight(1f, fill = false).testTag("documentContents")) {
                    items(entries.length()) { index ->
                        val entry = entries.optJSONArray(index)
                        if (entry == null) {
                            Text(entries.getString(index), style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(horizontal = 24.dp, vertical = 10.dp).semantics { heading() })
                        } else {
                            val number = entry.getInt(0)
                            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onJump(number - 1) }
                                .heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(entry.getString(1), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Text(number.toString(), Modifier.padding(start = 12.dp),
                                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DocumentPage(document: StoredDocument, index: Int, zoom: Float, offset: Offset,
    linkIndex: Lazy<org.json.JSONObject?>, onJump: (Int) -> Unit,
    onTransform: (Float, Offset, Int, Float) -> Unit, onRender: (Long, String?) -> Unit) {
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var links by remember { mutableStateOf<List<PageLink>>(emptyList()) }
    val resources = LocalResources.current
    val jump by rememberUpdatedState(onJump)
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
                val targets = mutableListOf<PageLink>()
                bitmap = withContext(rasterDispatcher) {
                    renderPage(document.file, index, width, zoom, offset.x / width, offset.y / height,
                        linkIndex.value, targets)
                }
                links = targets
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
                val taps = if (links.isEmpty()) Modifier else Modifier.pointerInput(image) {
                    detectTapGestures { position ->
                        val x = position.x * image.width / size.width
                        val y = position.y * image.height / size.height
                        links.firstOrNull { it.bounds.contains(x, y) }?.let { jump(it.target) }
                    }
                }
                Image(image.asImageBitmap(), label, Modifier.fillMaxWidth()
                    .aspectRatio(image.width.toFloat() / image.height)
                    .then(taps)
                    .transformable(transform, canPan = { zoom > 1f })
                    .semantics {
                        stateDescription = "${(renderedZoom * 100).toInt()}%"
                        customActions = links.distinctBy { it.target }.take(32).map { link ->
                            CustomAccessibilityAction(resources.getString(R.string.document_page, link.target + 1, document.pageCount)) {
                                jump(link.target)
                                true
                            }
                        }
                    })
            } ?: Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
    }
}
