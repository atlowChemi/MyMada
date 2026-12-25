package atlow.chemi.mymada.calls

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Rect
import android.media.AudioManager
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import android.view.MotionEvent
import android.view.InputDevice
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.InfoActivityKt
import atlow.chemi.mymada.recieversAndServices.FloatingWidgetService
import org.junit.Assert.*
import org.junit.Test

/** Disposable emulator with SYSTEM_ALERT_WINDOW explicitly granted by the harness. */
class OverlayLifecycleTest {
    @get:org.junit.Rule val alerts = CallAlertAnalyticsFixture()
    @org.junit.Before fun fixture() = configureCallFixture()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private fun find(node: AccessibilityNodeInfo?, id: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.viewIdResourceName?.endsWith(":id/$id") == true) return node
        for (index in 0 until node.childCount) find(node.getChild(index), id)?.let { return it }
        return null
    }
    private fun node(id: String) = instrumentation.uiAutomation.windows.firstNotNullOfOrNull { find(it.root, id) }
    private fun await(predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        // A refreshed accessibility snapshot can disappear on the very next read.
        while (!predicate()) {
            assertTrue("Overlay condition timed out after 5s", SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(30)
        }
    }
    private fun intent(seconds: String) = Intent(context, FloatingWidgetService::class.java)
        .putExtra("sou", false).putExtra("vib", false).putExtra("ShabbatM", true).putExtra("timeK", seconds)
        .putExtra(CallAlertAnalytics.PATH, "live")
    private val attached = "presentation alert_surface=overlay delivery_path=live result=attached"
    private val silent = "playback alert_surface=overlay delivery_path=live result=off"
    private val closed = "action action=close alert_surface=overlay delivery_path=live"

    @Test fun deniedOverlayStopsWithoutWindows() {
        // Run independently after the harness resets SYSTEM_ALERT_WINDOW to default.
        assertFalse(Settings.canDrawOverlays(context))
        ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
            scenario.onActivity { it.startService(intent("10")) }
            instrumentation.waitForIdleSync()
            await {
                val dump = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                    "dumpsys activity services ${context.packageName}")).bufferedReader().use { it.readText() }
                !dump.contains("ServiceRecord{") || !dump.contains("FloatingWidgetService")
            }
            alerts.expect("presentation alert_surface=overlay delivery_path=live result=blocked")
        }
    }

    @Test fun replacementCancelsOldTimerAndCloseRemovesWindows() {
        assertTrue("Harness must grant overlay access", Settings.canDrawOverlays(context))
        instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
            try {
                scenario.onActivity { it.startService(intent("1")) }
                await { node("close_floating_view") != null }
                scenario.onActivity { it.startService(intent("10")) }
                SystemClock.sleep(1300)
                assertTrue(requireNotNull(node("root_container")).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                await { node("close_expanded_view") != null }
                assertTrue(requireNotNull(node("close_expanded_view")).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                await { node("close_floating_view") != null }
                val close = requireNotNull(node("close_floating_view"))
                assertTrue("Superseded alert timer must not close the replacement", close.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                await { node("close_floating_view") == null }
                alerts.expect(attached, silent, attached, silent,
                    "action action=expand alert_surface=overlay delivery_path=live", closed)
                scenario.onActivity { it.startService(intent("1")) }
                alerts.expect(attached, silent, "action action=timeout alert_surface=overlay delivery_path=live")
            } finally { context.stopService(intent("0")) }
        }
    }

    @Test fun attachFailureAndRedeliveryDoNotReportAnAttachedAlert() {
        assertTrue("Harness must grant overlay access", Settings.canDrawOverlays(context))
        val real = context.getSystemService(android.view.WindowManager::class.java)
        val windows = java.lang.reflect.Proxy.newProxyInstance(android.view.WindowManager::class.java.classLoader,
            arrayOf(android.view.WindowManager::class.java)) { _, method, args ->
            if (method.name == "addView") throw android.view.WindowManager.BadTokenException("fixture")
            method.invoke(real, *(args ?: emptyArray()))
        }
        val base = object : android.content.ContextWrapper(context) {
            override fun getSystemService(name: String): Any? =
                if (name == WINDOW_SERVICE) windows else super.getSystemService(name)
        }
        instrumentation.runOnMainSync {
            val service = FloatingWidgetService()
            android.content.ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
                .apply { isAccessible = true }.invoke(service, base)
            service.onCreate()
            assertEquals(android.app.Service.START_NOT_STICKY, service.onStartCommand(intent("10"), 0, 1))
            service.onStartCommand(intent("10"), android.app.Service.START_FLAG_REDELIVERY, 2)
            service.onDestroy()
        }
        alerts.expect("presentation alert_surface=overlay delivery_path=live result=failed")
    }

    @Test fun failedPlaybackRestoresAlarmVolumeAndMalformedTimerDoesNotCrash() {
        assertTrue(Settings.canDrawOverlays(context))
        instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val audio = context.getSystemService(AudioManager::class.java)
        val original = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val preferences = context.getSharedPreferences("Settings", 0)
        val override = preferences.getBoolean("volumeApp", true)
        val volume = preferences.getInt("volumeAppNum", audio.getStreamMaxVolume(AudioManager.STREAM_ALARM))
        val selected = if (original == 1) 2 else 1
        preferences.edit().putBoolean("volumeApp", true).putInt("volumeAppNum", selected).commit()
        ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
            try {
                scenario.onActivity { it.startService(intent("invalid").putExtra("sou", true).putExtra("loop", true)
                    .putExtra("uri", "file:///missing-offline-alert")) }
                // The fallback retains the override until the owning overlay stops.
                await { node("close_floating_view") != null }
                assertEquals(selected, audio.getStreamVolume(AudioManager.STREAM_ALARM))
                scenario.onActivity { it.stopService(intent("0")) }
                await { audio.getStreamVolume(AudioManager.STREAM_ALARM) == original }
                assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))
                alerts.expect(attached, "playback alert_surface=overlay delivery_path=live result=fallback")
            } finally {
                context.stopService(intent("0"))
                preferences.edit().putBoolean("volumeApp", override).putInt("volumeAppNum", volume).commit()
                audio.setStreamVolume(AudioManager.STREAM_ALARM, original, 0)
            }
        }
    }

    @Test fun removalResizesRestoresAndCancelsWithoutDismissing() {
        assertTrue("Harness must grant overlay access", Settings.canDrawOverlays(context))
        instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        }
        fun bounds(id: String) = Rect().also { requireNotNull(node(id)) { "Missing overlay node $id" }.getBoundsInScreen(it) }
        fun assertTargetContained(label: String) {
            // Accessibility can clip an off-root child; inspect its actual layout as well.
            if (android.os.Build.VERSION.SDK_INT >= 29) instrumentation.runOnMainSync {
                val target = android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .firstNotNullOf { it.findViewById<android.view.View>(atlow.chemi.mymada.R.id.remove_relativelayout) }
                val icon = target.findViewById<android.view.View>(atlow.chemi.mymada.R.id.remove_img)
                assertTrue("$label: target must contain the entire removal icon",
                    icon.left >= 0 && icon.top >= 0 && icon.right <= target.width && icon.bottom <= target.height)
            }
            val directory = java.io.File(context.getExternalFilesDir(null), "overlay-rtl").apply { mkdirs() }
            val image = instrumentation.uiAutomation.takeScreenshot()
            java.io.File(directory, "$label.png").outputStream().use {
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            image.recycle()
        }
        var down = 0L
        fun touch(action: Int, x: Float, y: Float) {
            if (action == MotionEvent.ACTION_DOWN) down = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
            instrumentation.waitForIdleSync()
        }
        ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
            try {
                scenario.onActivity { it.startService(intent("60")) }
                await { node("root_container") != null }
                val start = bounds("root_container")
                touch(MotionEvent.ACTION_DOWN, start.exactCenterX(), start.exactCenterY())
                SystemClock.sleep(650)
                await { node("remove_img") != null }
                val normal = bounds("remove_img")
                val normalWindow = bounds("remove_relativelayout")
                assertTargetContained("normal")
                val x = normal.exactCenterX()
                val y = normal.exactCenterY()
                touch(MotionEvent.ACTION_MOVE, x, y)
                await { bounds("remove_img").width() == (normal.width() * 1.5).toInt() }
                val enlarged = bounds("remove_img")
                assertEquals((normal.height() * 1.5).toInt(), enlarged.height())
                val enlargedWindow = bounds("remove_relativelayout")
                assertTargetContained("highlighted")
                assertEquals("The window must grow, not just a scaled child",
                    normalWindow.width() + enlarged.width() - normal.width(), enlargedWindow.width())
                assertEquals(normalWindow.height() + enlarged.height() - normal.height(), enlargedWindow.height())
                await { bounds("root_container").centerY() >= normal.top }
                val bubble = bounds("root_container")
                touch(MotionEvent.ACTION_MOVE, x, y)
                assertEquals("Repeated MOVE must not shift the snapped bubble", bubble, bounds("root_container"))
                touch(MotionEvent.ACTION_MOVE, start.exactCenterX(), start.exactCenterY())
                await { bounds("remove_img").width() == normal.width() }
                touch(MotionEvent.ACTION_MOVE, x, y)
                await { bounds("remove_img").width() == enlarged.width() }
                touch(MotionEvent.ACTION_CANCEL, x, y)
                assertNotNull("Cancel must retain the alert", node("close_floating_view"))
                // Snap bounces across the edge for 500ms. Clipped accessibility bounds
                // can already touch that edge while the bubble is still moving.
                // Require its full original size and a settled position before DOWN.
                val retained = Rect()
                var stableSince = SystemClock.uptimeMillis()
                await {
                    val root = node("root_container")
                    val current = Rect()
                    val refreshed = root != null && root.refresh()
                    if (refreshed) root!!.getBoundsInScreen(current)
                    if (!refreshed || current != retained) {
                        retained.set(current)
                        stableSince = SystemClock.uptimeMillis()
                    }
                    refreshed && retained.width() == start.width() && retained.height() == start.height() &&
                        (retained.left == 0 || retained.right == context.resources.displayMetrics.widthPixels) &&
                        SystemClock.uptimeMillis() - stableSince >= 500
                }
                touch(MotionEvent.ACTION_DOWN, retained.exactCenterX(), retained.exactCenterY())
                SystemClock.sleep(650)
                await { node("remove_img") != null }
                assertEquals("New drag must start at base size", normal.width(), bounds("remove_img").width())
                touch(MotionEvent.ACTION_MOVE, x, y)
                touch(MotionEvent.ACTION_UP, x, y)
                await { node("close_floating_view") == null }
                alerts.expect(attached, silent, closed)
            } finally { context.stopService(intent("0")) }
        }
    }
}
