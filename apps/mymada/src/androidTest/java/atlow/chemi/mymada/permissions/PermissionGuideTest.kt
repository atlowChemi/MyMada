package atlow.chemi.mymada.permissions

import android.os.Build
import android.provider.Settings
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.HomePage
import atlow.chemi.mymada.TestShell.shell
import atlow.chemi.mymada.calls.DetectionStatus
import atlow.chemi.mymada.calls.ListenerAccess
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.integrations.SdkAnalytics
import atlow.chemi.mymada.settings.DetectionControls
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Uses the existing native-listener lane; only overlay access is missing. */
class PermissionGuideTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext


    @Test fun notificationSettingsTargetsCurrentAppAndHandlesUnavailableSystemUi() {
        val intent = PermissionGuide.settingsIntent(context, PermissionStep.NOTIFICATIONS)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, intent.action)
        assertEquals(context.packageName, intent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals(context.packageName, intent.getStringExtra("app_package"))
        assertEquals(context.applicationInfo.uid, intent.getIntExtra("app_uid", -1))
        assertFalse(PermissionGuide.tryPermissionLaunch { throw android.content.ActivityNotFoundException() })
        assertFalse(PermissionGuide.tryPermissionLaunch { throw SecurityException() })
    }

    @Test fun optionalAudioRequestsRuntimeAccessAndReturnsActualGrant() {
        shell("pm revoke ${context.packageName} ${PermissionGuide.audioPermission()}")
        context.getSharedPreferences("permissionStatus", 0).edit().remove(PermissionGuide.audioPermission()).commit()
        context.getSharedPreferences("Settings", 0).edit().putBoolean("oldU", true)
            .putBoolean("privacy", true).putBoolean("Mapp", false).commit()
        instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        ActivityScenario.launch(HomePage::class.java).use { scenario ->
            var result: Boolean? = null
            scenario.onActivity {
                it.supportFragmentManager.setFragmentResultListener("audio-test", it) { _, data ->
                    result = data.getBoolean("granted")
                }
                PermissionGuide.requestAudio(it.supportFragmentManager, "audio-test")
            }
            compose.onNodeWithTag("permission-audio").assertExists()
            compose.onNodeWithTag("permission-listener").assertDoesNotExist()
            scenario.recreate()
            scenario.onActivity {
                it.supportFragmentManager.setFragmentResultListener("audio-test", it) { _, data ->
                    result = data.getBoolean("granted")
                }
            }
            compose.onNodeWithTag("dialog-positive").performClick()
            fun allow(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (node == null) return null
                if (node.viewIdResourceName?.endsWith(":id/permission_allow_button") == true) return node
                for (index in 0 until node.childCount) allow(node.getChild(index))?.let { return it }
                return null
            }
            compose.waitUntil(10_000) { allow(instrumentation.uiAutomation.rootInActiveWindow) != null }
            assertTrue(allow(instrumentation.uiAutomation.rootInActiveWindow)!!
                .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            compose.waitUntil(10_000) { result != null }
            assertEquals(true, result)
            assertTrue(PermissionGuide.granted(context, PermissionStep.AUDIO))
            compose.onNodeWithTag("permission-guide").assertDoesNotExist()
        }
    }

    @Test fun homeRequestsOverlayDirectlyAndCancellationDoesNotLoop() {
        if (Build.VERSION.SDK_INT >= 33) shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        assertNotNull(ListenerAccess.selected(context))
        assertTrue(NotificationPermission.granted(context))
        val preferences = context.getSharedPreferences("Settings", 0)
        val original = SdkAnalytics.eventSink
        val events = mutableListOf<Pair<String, String?>>()
        try {
            SdkAnalytics.eventSink = { _, name, params ->
                if (name.startsWith("detection_setup_")) {
                    assertEquals("Home", params.getString("setup_source"))
                    events += name to params.getString("result")
                }
            }
            for (language in listOf("en", "he")) {
                events.clear()
                shell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW deny")
                instrumentation.runOnMainSync { LocalHelper.setLocale(context, language) }
                preferences.edit().putBoolean("oldU", true).putBoolean("privacy", true).putBoolean("Mapp", true)
                    .putBoolean("win", false).putBoolean("not", true).putBoolean("Napp", false).putBoolean("NappT4", false)
                    .putBoolean("cut", false).commit()
                ActivityScenario.launch(HomePage::class.java).use { scenario ->
                    compose.onNodeWithTag("permission-overlay").assertExists()
                    val system = context.applicationContext
                    compose.onNodeWithTag("permission-overlay").assertTextContains(
                        system.applicationInfo.loadLabel(system.packageManager).toString(), substring = true)
                    compose.onNodeWithTag("permission-listener").assertDoesNotExist()
                    compose.onNodeWithTag("permission-notifications").assertDoesNotExist()
                    compose.onNodeWithTag("permission-audio").assertDoesNotExist()
                    scenario.recreate()
                    compose.onNodeWithTag("permission-overlay").performScrollTo().assertIsDisplayed()
                    if (InstrumentationRegistry.getArguments().getString("capture") == "true") {
                        instrumentation.uiAutomation.takeScreenshot().let { image ->
                            java.io.File(context.filesDir, "permission-guide-$language.png").outputStream().use {
                                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                            }
                            image.recycle()
                        }
                    }
                    lateinit var beforeSettings: HomePage
                    scenario.onActivity { beforeSettings = it }
                    compose.onNodeWithTag("dialog-positive").performClick()
                    compose.waitUntil(10_000) {
                        instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == "com.android.settings"
                    }
                    // ActivityScenario.recreate waits for RESUMED, which is impossible while
                    // Settings is foreground. Recreate the stopped owner without that wait.
                    instrumentation.runOnMainSync { beforeSettings.recreate() }
                    compose.waitUntil(10_000) {
                        var restored = false
                        instrumentation.runOnMainSync {
                            val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                            restored = androidx.test.runner.lifecycle.Stage.values().any { stage ->
                                monitor.getActivitiesInStage(stage).any { it is HomePage && it !== beforeSettings }
                            }
                        }
                        restored
                    }
                    assertEquals("com.android.settings", instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString())
                    assertTrue(instrumentation.uiAutomation.performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("permission-interrupted").fetchSemanticsNodes().isNotEmpty()
                    }
                    assertFalse(Settings.canDrawOverlays(context))
                    scenario.recreate()
                    compose.onNodeWithTag("permission-interrupted").assertExists()
                    compose.onNodeWithTag("dialog-negative").performClick()
                    compose.onNodeWithTag("permission-guide").assertDoesNotExist()
                    // A resumed Home must not reopen the declined flow.
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    compose.onNodeWithTag("permission-guide").assertDoesNotExist()

                    assertTrue(events.isEmpty())
                    scenario.onActivity {
                        DetectionStatus.stop(it)
                        DetectionControls.toggle(it, android.widget.PopupMenu(it, android.view.View(it)).menu.add("test"))
                    }
                    compose.onNodeWithTag("permission-overlay").assertExists()
                    assertFalse(preferences.getBoolean("Mapp", true))
                    scenario.recreate()
                    // Grant fixture separately: the app must re-read the OS, not a saved result boolean.
                    shell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
                    compose.onNodeWithTag("dialog-positive").performClick()
                    compose.onNodeWithTag("permission-guide").assertDoesNotExist()
                    assertTrue(preferences.getBoolean("Mapp", false))
                    scenario.onActivity { PermissionGuide.show(it) }
                    compose.onNodeWithTag("dialog-negative").assertDoesNotExist()
                    compose.onNodeWithTag("dialog-positive").performClick()
                    compose.onNodeWithTag("permission-guide").assertDoesNotExist()
                    val success = listOf("detection_setup_started" to null, "detection_setup_finished" to "completed")
                    assertEquals(success, events)
                    scenario.onActivity {
                        val item = android.widget.PopupMenu(it, android.view.View(it)).menu.add("test")
                        DetectionControls.toggle(it, item)
                        assertEquals(success, events)
                        DetectionControls.toggle(it, item)
                        assertEquals(success + success, events)
                    }
                }
            }
            val overlay = PermissionGuide.settingsIntent(context, PermissionStep.OVERLAY)
            assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, overlay.action)
            assertEquals(if (Build.VERSION.SDK_INT >= 30) null else "package:${context.packageName}", overlay.dataString)
        } finally {
            SdkAnalytics.eventSink = original
            DetectionStatus.stop(context)
            shell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        }
    }
}
