package atlow.chemi.mymada.documents

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.R
import atlow.chemi.mymada.UtillitiesAndTools
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.selectShellDestination
import atlow.chemi.mymada.retainedFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException

/** Run only on a disposable, firewalled emulator. Downloads are local fixtures, never backend writes. */
class DocumentsTest {
    @get:org.junit.Rule val analytics = atlow.chemi.mymada.ToolAnalyticsFixture()
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun prepare(language: String = "en") {
        instrumentation.runOnMainSync { LocalHelper.setLocale(context, language) }
        context.getSharedPreferences("Settings", 0).edit().putString("lng", language)
            .putBoolean("Mapp", false).putBoolean("WasLangChanged", false)
            .putStringSet("Tools", setOf("metro", "prot")).commit()
    }

    private fun fixture(file: File, pages: Int = 3) {
        file.parentFile!!.mkdirs()
        val pdf = PdfDocument()
        try {
            repeat(pages) { index ->
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(300, 400, index + 1).create())
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawRect(20f, 20f, 280f, 200f, Paint().apply { color = Color.rgb(180, 30 + index * 40, 30) })
                page.canvas.drawText("Document fixture ${index + 1}", 20f, 240f, Paint().apply { textSize = 20f })
                pdf.finishPage(page)
            }
            file.outputStream().use { pdf.writeTo(it) }
        } finally {
            pdf.close()
        }
    }

    @Test fun concurrentPageCountsAndRendersKeepIndependentDocumentsIntact(): Unit = runBlocking {
        val files = (1..2).map { pages ->
            File.createTempFile("concurrent-pdf-", ".pdf", context.cacheDir).also { fixture(it, pages) }
        }
        val start = CompletableDeferred<Unit>()
        try {
            val workers = (0..3).map { worker ->
                async(Dispatchers.IO) {
                    start.await()
                    val file = files[worker % files.size]
                    repeat(12) {
                        assertEquals(worker % files.size + 1, pageCount(file))
                        val image = renderPage(file, 0, 300)
                        try {
                            assertEquals(Color.rgb(180, 30, 30), image.getPixel(100, 100))
                            assertEquals(Color.WHITE, image.getPixel(10, 10))
                        } finally { image.recycle() }
                    }
                }
            }
            start.complete(Unit)
            workers.awaitAll()
        } finally { files.forEach { it.delete() } }
    }

    @Test fun cacheDownloadCorruptionCancellationAndRefreshAreAtomic(): Unit = runBlocking {
        val root = File(context.cacheDir, "documents-store-test").apply { deleteRecursively(); mkdirs() }
        val events = mutableListOf<Pair<String, Bundle>>()
        val store = DocumentStore(root) { name, parameters ->
            events += name to parameters
            error("Analytics unavailable")
        }
        for (kind in DocumentKind.entries) {
            events.clear()
            val loaded = store.load(kind) { name, output ->
                assertEquals(kind.objectName, name)
                fixture(output)
            }
            assertFalse(loaded.cached)
            assertEquals(3, loaded.pageCount)
            val original = loaded.file.readBytes()
            assertTrue(store.load(kind) { _, _ -> fail("Offline cache must not access the network") }.cached)
            assertEquals(listOf("document_download", "document_cache_hit"), events.map { it.first })
            assertEquals(original.size.toLong(), events.last().second.getLong("bytes"))
            for (cancel in listOf(false, true)) {
                try {
                    store.load(kind, if (cancel) DocumentAction.RETRY else DocumentAction.REFRESH) { _, output ->
                        output.writeText("partial PDF")
                        if (cancel) throw CancellationException("left screen") else throw DownloadFailure(DownloadCategory.TIMEOUT)
                    }
                    fail("Failed download must propagate")
                } catch (_: IOException) { } catch (_: CancellationException) { }
                assertArrayEquals(original, loaded.file.readBytes())
                assertFalse(root.listFiles()!!.any { it.name.startsWith("download-") })
            }
            try {
                store.load(kind, DocumentAction.REFRESH) { _, output -> output.writeText("not a PDF") }
                fail("Invalid replacement must fail")
            } catch (error: IOException) {
                assertEquals("Missing PDF header", error.message)
            }
            assertArrayEquals(original, loaded.file.readBytes())
            loaded.file.writeText("corrupt old copy")
            assertEquals(2, store.load(kind) { _, output -> fixture(output, 2) }.pageCount)
            val downloads = events.filter { it.first == "document_download" }.map { it.second }
            assertEquals(listOf("success", "failure", "cancelled", "failure", "success"),
                downloads.map { it.getString("result") })
            assertEquals(listOf("missing", "refresh", "retry", "refresh", "corrupt_cache"),
                downloads.map { it.getString("reason") })
            assertEquals(listOf(null, "timeout", null, "validation", null),
                downloads.map { it.getString("failure_category") })
            val keys = setOf("file_name", "result", "reason", "bytes", "duration_ms")
            downloads.forEach {
                assertEquals(if (it.getString("result") == "failure") keys + "failure_category" else keys, it.keySet())
            }
            assertEquals(6, events.size)
            assertTrue(events.all { it.second.getString("file_name") == kind.objectName })
            assertTrue(downloads.all { it.getLong("duration_ms") >= 0 })
        }
        root.deleteRecursively()
        root.writeText("not a directory")
        events.clear()
        try {
            store.load(DocumentKind.BLS) { _, _ -> fail("Storage failed before transfer") }
            fail("Expected storage failure")
        } catch (_: IllegalStateException) {
            assertEquals("storage", events.single().second.getString("failure_category"))
        } finally { root.delete() }
    }

    private fun assertRender(kind: DocumentKind, failure: String? = null) {
        val render = analytics.documents.single { it.first == "document_render" }.second
        val keys = setOf("file_name", "result", "duration_ms")
        assertEquals(if (failure == null) keys else keys + "failure_category", render.keySet())
        assertEquals(kind.objectName, render.getString("file_name"))
        assertEquals(if (failure == null) "success" else "failure", render.getString("result"))
        assertEquals(failure, render.getString("failure_category"))
        assertTrue(render.getLong("duration_ms") >= 0)
    }

    @Test fun failedFirstPageCountsOnceEvenAfterSuccessfulPageRetry() {
        prepare()
        val file = File(context.cacheDir, "invalid-render.pdf").apply { writeText("not PDF") }
        ActivityScenario.launch(UtillitiesAndTools::class.java).use { scenario ->
            compose.waitForIdle()
            scenario.onActivity { activity ->
                activity.setContent { DocumentsScreen(DocumentKind.ALS) { StoredDocument(file, 1, true) } }
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty() }
            assertRender(DocumentKind.ALS, "io")
            fixture(file, 1)
            compose.onNodeWithText("Retry").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Page 1 of 1").fetchSemanticsNodes().isNotEmpty() }
            assertRender(DocumentKind.ALS, "io")
        }
    }

    @Test fun loadingErrorRetryRefreshOfflineAndPageNavigation() {
        prepare()
        val pending = CompletableDeferred<StoredDocument>()
        val refresh = CompletableDeferred<StoredDocument>()
        val file = File(context.cacheDir, "documents-ui.pdf").also { fixture(it) }
        val calls = mutableListOf<DocumentAction>()
        ActivityScenario.launch(UtillitiesAndTools::class.java).use { scenario ->
            compose.waitForIdle()
            scenario.onActivity { activity ->
                activity.setContent {
                    DocumentsScreen(DocumentKind.BLS) {
                        calls += it
                        when (calls.size) {
                            1 -> pending.await()
                            2 -> StoredDocument(file, 3, true)
                            else -> refresh.await()
                        }
                    }
                }
            }
            compose.onNodeWithTag("documentLoading").assertIsDisplayed()
            screenshot("fixture-loading")
            pending.completeExceptionally(IOException("offline first load"))
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("documentError").fetchSemanticsNodes().isNotEmpty() }
            screenshot("fixture-error")
            assertTrue(analytics.documents.isEmpty())
            compose.onNodeWithText("Retry").performClick()
            compose.onNodeWithText("Saved offline").assertIsDisplayed()
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Page 1 of 3").fetchSemanticsNodes().isNotEmpty() }
            val controls = compose.onNodeWithTag("documentControls").getUnclippedBoundsInRoot()
            compose.onNodeWithText("Page 1 of 3").assertIsDisplayed()
            compose.onNodeWithContentDescription("Zoom in").performClick()
            compose.onNodeWithContentDescription("Zoom out").performClick()
            compose.onNodeWithTag("documentPages").performScrollToIndex(2)
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Page 3 of 3").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Page 3 of 3").assertIsDisplayed()
            assertEquals(controls, compose.onNodeWithTag("documentControls").getUnclippedBoundsInRoot())
            compose.onNodeWithContentDescription("Zoom in").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasContentDescription("Page 3 of 3") and
                    SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "150%")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("Zoom out").performClick()
            screenshot("fixture-offline-page3")
            val page = compose.onNodeWithContentDescription("Page 3 of 3")
            val before = page.getUnclippedBoundsInRoot()
            compose.onNodeWithText("Refresh").performClick()
            compose.onNodeWithTag("documentLoading").assertIsDisplayed()
            assertEquals(before, page.getUnclippedBoundsInRoot())
            refresh.completeExceptionally(IOException("offline refresh"))
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("documentError").assertIsDisplayed()
            compose.onNodeWithText("Page 3 of 3").assertIsDisplayed()
            assertEquals(before, page.getUnclippedBoundsInRoot())
            assertEquals(controls, compose.onNodeWithTag("documentControls").getUnclippedBoundsInRoot())
            assertEquals(listOf(DocumentAction.INITIAL, DocumentAction.RETRY, DocumentAction.REFRESH), calls)
            assertRender(DocumentKind.BLS)
        }
    }

    @Test fun allDrawerRoutesRecreationAndBackInBothLocales() {
        val root = File(context.filesDir, "documents")
        DocumentKind.entries.forEachIndexed { index, kind -> fixture(File(root, kind.objectName), 3 + index) }
        for (language in listOf("en", "he")) {
            prepare(language)
            analytics.reset()
            ActivityScenario.launch(UtillitiesAndTools::class.java).use { scenario ->
                for ((index, route) in listOf(R.id.bls, R.id.als, R.id.death).withIndex()) {
                    compose.selectShellDestination(route)
                    val label = if (language == "en") "Page 1 of ${3 + index}" else "עמוד 1 מתוך ${3 + index}"
                    compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
                    val pages = compose.onNodeWithTag("documentPages").getUnclippedBoundsInRoot()
                    val image = compose.onNodeWithContentDescription(label).getUnclippedBoundsInRoot()
                    val strip = compose.onNodeWithTag("documentControls").getUnclippedBoundsInRoot()
                    assertTrue("Keep the controls compact", strip.bottom - strip.top <= 64.dp)
                    assertEquals(strip.bottom, image.top)
                    assertEquals(pages.left, image.left)
                    assertEquals(pages.right, image.right)
                    val controls = hasAnyAncestor(hasTestTag("documentControls"))
                    val buttons = compose.onAllNodes(controls and hasClickAction()).assertCountEquals(4)
                    repeat(4) {
                        val node = buttons[it].assertIsDisplayed().fetchSemanticsNode()
                        val minimum = with(node.layoutInfo.density) { 48.dp.roundToPx() }
                        assertTrue(node.touchBoundsInRoot.minDimension >= minimum)
                    }
                    screenshot("fixture-$language-${DocumentKind.entries[index]}")
                    assertEquals(listOf("document_cache_hit", "document_render"), analytics.documents.map { it.first })
                    assertRender(DocumentKind.entries[index])
                    if (index == 0) {
                        assertEquals(listOf("tool_selected previous_tool=metronome tool_name=protocols",
                            "tool_used tool_name=protocols usage_type=open"), analytics.events)
                    } else assertFalse(analytics.events.any { it.startsWith("tool_selected") })
                    analytics.reset()
                    scenario.recreate()
                    compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
                    assertEquals(listOf("document_cache_hit", "document_render"), analytics.documents.map { it.first })
                    assertRender(DocumentKind.entries[index])
                    assertTrue(analytics.events.isEmpty())
                    analytics.reset()
                    scenario.onActivity {
                        assertEquals(if (language == "he") 1 else 0, it.resources.configuration.layoutDirection)
                    }
                }
                compose.waitUntil(5_000) {
                    var focused = false
                    scenario.onActivity { focused = it.hasWindowFocus() }
                    focused
                }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitUntil(5_000) { scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
            }
        }
    }

    @Test fun existingProductionDocumentsRenderFirstMiddleLastAndOffline() {
        // Host-fetched read-only Storage objects, supplied outside git. Missing inputs FAIL, never fake acceptance.
        val root = File(context.cacheDir, "documents-live-test").apply { deleteRecursively(); mkdirs() }
        for (kind in DocumentKind.entries) {
            val original = retainedFixture(kind.objectName, "live-documents")
            assertTrue("Supply the actual Storage object: ${kind.objectName}", original.isFile)
            val loaded = runBlocking { DocumentStore(root).load(kind) { _, output -> original.copyTo(output, overwrite = true) } }
            assertTrue(loaded.pageCount > 0)
            for (page in setOf(0, loaded.pageCount / 2, loaded.pageCount - 1)) {
                val image = renderPage(loaded.file, page, 1080)
                assertTrue(image.width in 1..1440)
                assertTrue(image.height in 1..2048)
                try {
                    val pixels = IntArray(image.width)
                    val hasInk = (0 until image.height).any { y ->
                        image.getPixels(pixels, 0, image.width, 0, y, image.width, 1)
                        pixels.any { it != Color.WHITE }
                    }
                    assertTrue("Actual page must contain ink: $kind/$page", hasInk)
                    val evidence = File(context.getExternalFilesDir("documents-evidence"), "$kind-page-${page + 1}.png")
                    evidence.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                } finally { image.recycle() }
            }
            assertTrue(runBlocking { DocumentStore(root).load(kind) { _, _ -> fail("Offline must use saved copy") } }.cached)
            android.util.Log.i("DocumentsEvidence", "$kind bytes=${original.length()} pages=${loaded.pageCount}")
        }
        root.deleteRecursively()
    }

    @Test fun actualDocumentsOpenThroughDrawerOffline() {
        prepare()
        val root = File(context.filesDir, "documents").apply { mkdirs() }
        val counts = DocumentKind.entries.map { kind ->
            val source = retainedFixture(kind.objectName, "live-documents")
            assertTrue("Actual document required", source.isFile)
            source.copyTo(File(root, kind.objectName), overwrite = true)
            pageCount(source)
        }
        ActivityScenario.launch(UtillitiesAndTools::class.java).use { scenario ->
            for ((index, route) in listOf(R.id.bls, R.id.als, R.id.death).withIndex()) {
                compose.selectShellDestination(route)
                val label = "Page 1 of ${counts[index]}"
                compose.waitUntil(30_000) { compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
                screenshot("actual-${DocumentKind.entries[index]}-offline")
                if (route == R.id.death) {
                    compose.onNodeWithText(label).performClick()
                    compose.onNodeWithTag("pageNumber").assertIsDisplayed()
                    compose.onNodeWithTag("documentContents").assertDoesNotExist()
                    compose.onNodeWithTag("pageCancel").performClick()
                    continue
                }
                val target = if (route == R.id.bls) 5 else 24
                val file = File(root, DocumentKind.entries[index].objectName)
                val linkIndex = requireNotNull(indexedLinks(file, context.assets))
                val links = mutableListOf<PageLink>()
                val bitmap = renderPage(file, 2, 720, linkIndex = linkIndex, links = links)
                try {
                    assertEquals(target - 1, links.first { it.bounds.contains(bitmap.width * .53f, bitmap.height * .227f) }.target)
                    if (route == R.id.als) {
                        assertEquals(6, links.first { it.bounds.contains(bitmap.width * .73f, bitmap.height * .20f) }.target)
                    }
                } finally { bitmap.recycle() }
                compose.onNodeWithText(label).performClick()
                val input = compose.onNodeWithTag("pageNumber")
                val go = compose.onNodeWithTag("pageGo").assertIsNotEnabled()
                for (invalid in listOf("0", "-1", "1.5", "${counts[index] + 1}", "999999999999")) {
                    input.performTextReplacement(invalid)
                    go.assertIsNotEnabled()
                }
                input.performTextReplacement(counts[index].toString())
                go.assertIsEnabled()
                input.performTextReplacement("3")
                go.performClick()
                val contents = "Page 3 of ${counts[index]}"
                compose.waitUntil(30_000) { compose.onAllNodesWithContentDescription(contents).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(contents).assertIsDisplayed()
                // Tap the page-number column, outside the PDF's original text annotation.
                val page = compose.onNodeWithContentDescription(contents)
                val size = page.fetchSemanticsNode().size
                page.performTouchInput {
                    click(androidx.compose.ui.geometry.Offset(size.width * .73f, size.height * .227f))
                }
                val destination = "Page $target of ${counts[index]}"
                compose.waitUntil(30_000) { compose.onAllNodesWithContentDescription(destination).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(destination).assertIsDisplayed().performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("documentContents").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("מבוא והנחיות כלליות").assertIsDisplayed()
                screenshot("actual-${DocumentKind.entries[index]}-contents")
                val (title, number) = if (route == R.id.bls) "אספירין" to 120 else "קבלת לידה" to 80
                compose.onNodeWithTag("documentContents").performScrollToNode(hasText(title))
                compose.onNode(hasText(title) and hasText(number.toString())).performClick()
                compose.onNodeWithTag("pageNumber").assertDoesNotExist()
                val selected = "Page $number of ${counts[index]}"
                compose.waitUntil(30_000) { compose.onAllNodesWithContentDescription(selected).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(selected).assertIsDisplayed()
            }
        }
    }

    @Test fun actualSmallTextZoomRerendersWithoutCoveringControls() {
        prepare()
        for ((kind, page) in listOf(DocumentKind.BLS to 68, DocumentKind.ALS to 145, DocumentKind.KUNTRES to 15)) {
            val file = retainedFixture(kind.objectName, "live-documents")
            assertTrue("Actual document required", file.isFile)
            val count = pageCount(file)
            ActivityScenario.launch(UtillitiesAndTools::class.java).use { scenario ->
                compose.waitForIdle()
                scenario.onActivity { activity ->
                    activity.setContent {
                        // Replacing ToolsWindow removes its status-bar inset. Keep the clock out of the header crop.
                        Box(Modifier.statusBarsPadding()) {
                            DocumentsScreen(kind) { StoredDocument(file, count, true) }
                        }
                    }
                }
                compose.onNodeWithTag("documentPages").performScrollToIndex(page)
                val label = "Page ${page + 1} of $count"
                fun rendered(percent: String) = compose.onAllNodes(
                    hasContentDescription(label) and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, percent)
                ).fetchSemanticsNodes().isNotEmpty()
                compose.waitUntil(30_000) { rendered("100%") }
                screenshot("$kind-small-text-1x")
                val captureGeometry = mutableListOf<String>()
                fun headerImage(): android.graphics.Bitmap {
                    compose.waitForIdle()
                    // Activity window transitions also move pixels, outside Compose's idling clock.
                    instrumentation.uiAutomation.waitForIdle(500, 5_000)
                    val bounds = compose.onNodeWithText(label).fetchSemanticsNode().boundsInWindow
                    val screen = instrumentation.uiAutomation.takeScreenshot()!!
                    scenario.onActivity {
                        val location = IntArray(2)
                        it.window.decorView.getLocationOnScreen(location)
                        captureGeometry += "bounds=$bounds window=${location.toList()} screen=${screen.width}x${screen.height}"
                    }
                    return try {
                        android.graphics.Bitmap.createBitmap(screen, bounds.left.toInt(), bounds.top.toInt(),
                            bounds.width.toInt(), bounds.height.toInt())
                    } finally { screen.recycle() }
                }
                val header = headerImage()
                repeat(6) { compose.onAllNodesWithContentDescription("Zoom in")[0].performClick() }
                compose.waitUntil(30_000) { rendered("400%") }
                val zoomedHeader = headerImage()
                screenshot("$kind-small-text-4x")
                if (!header.sameAs(zoomedHeader)) {
                    for ((phase, image) in listOf("before" to header, "after" to zoomedHeader)) {
                        File(context.getExternalFilesDir("documents-evidence"), "$kind-header-$phase.png")
                            .outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    }
                    File(context.getExternalFilesDir("documents-evidence"), "$kind-header-geometry.txt")
                        .writeText(captureGeometry.joinToString("\n"))
                }
                assertTrue("Zoom must not draw over its own controls", header.sameAs(zoomedHeader))
                header.recycle()
                zoomedHeader.recycle()
                compose.onNodeWithContentDescription(label).performTouchInput { swipeRight() }
                compose.waitForIdle()
                screenshot("$kind-small-text-4x-panned")
                repeat(6) { compose.onAllNodesWithContentDescription("Zoom out")[0].performClick() }
                compose.waitUntil(30_000) { rendered("100%") }
                // Raster allocation must not grow with zoom, and the crop must contain newly rendered detail.
                val normal = renderPage(file, page, 720)
                val zoomed = renderPage(file, page, 720, 4f)
                try {
                    assertEquals(normal.allocationByteCount, zoomed.allocationByteCount)
                    assertFalse(normal.sameAs(zoomed))
                } finally { normal.recycle(); zoomed.recycle() }
            }
        }
    }

    @Test fun realOfflineStorageFailureRetainsPublishedErrorArtwork() {
        File(context.filesDir, "documents").deleteRecursively()
        for (language in listOf("en", "he")) {
            prepare(language)
            ActivityScenario.launch(UtillitiesAndTools::class.java).use { scenario ->
                lateinit var activity: UtillitiesAndTools
                scenario.onActivity { activity = it }
                compose.selectShellDestination(R.id.bls)
                compose.waitUntil(60_000) { compose.onAllNodesWithTag("documentError").fetchSemanticsNodes().isNotEmpty() }
                // Wait for the local asset to render before capturing the production comparison.
                val painted = java.util.concurrent.atomic.AtomicBoolean(false)
                compose.waitUntil(10_000) {
                    // err.html continuously animates its ECG bar. API24 may never
                    // satisfy onActivity's main-queue idle wait while it is visible.
                    instrumentation.runOnMainSync {
                        findWeb(activity.window.decorView)?.let { web ->
                            web.evaluateJavascript("Boolean(document.getElementById('header'))") { present ->
                                if (present == "true") web.postVisualStateCallback(0,
                                    object : android.webkit.WebView.VisualStateCallback() {
                                        override fun onComplete(requestId: Long) { painted.set(true) }
                                    })
                            }
                        }
                    }
                    painted.get()
                }
                val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    File(context.getExternalFilesDir("documents-evidence"), "candidate-$language-bls-offline.png")
                        .outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                } finally { image.recycle() }
                // close() first waits for an idle main queue on API24. Finish on
                // main so Compose releases the animated WebView before that wait.
                instrumentation.runOnMainSync { activity.finish() }
            }
        }
    }

    private fun findWeb(view: android.view.View): android.webkit.WebView? {
        if (view is android.webkit.WebView) return view
        if (view is android.view.ViewGroup) for (index in 0 until view.childCount) {
            findWeb(view.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(context.getExternalFilesDir("documents-evidence"), "$name.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }
}
