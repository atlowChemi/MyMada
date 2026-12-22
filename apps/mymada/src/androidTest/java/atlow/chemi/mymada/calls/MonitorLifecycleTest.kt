package atlow.chemi.mymada.calls

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.InfoActivityKt
import atlow.chemi.mymada.R
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.integrations.SdkAnalytics
import atlow.chemi.mymada.settings.DetectionControls
import atlow.chemi.mymada.recieversAndServices.ActionReceiver
import atlow.chemi.mymada.recieversAndServices.BootCompleteReceiver
import atlow.chemi.mymada.recieversAndServices.SMSMonitorService
import org.junit.Assert.*
import org.junit.Test

/** Ordinary status/Stop controls; real OS kill/reboot checks live in the device evidence. */
class MonitorLifecycleTest {
    @org.junit.Before fun fixture() = configureCallFixture()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val preferences = context.getSharedPreferences("Settings", 0)
    private fun allowNotifications() {
        assertNotNull("Harness must grant a native/RN listener", ListenerAccess.selected(context))
        if (Build.VERSION.SDK_INT >= 33) ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} ${Manifest.permission.POST_NOTIFICATIONS}")).use { it.readBytes() }
    }
    private fun await(predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        while (!predicate() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(30)
        if (!predicate()) {
            // Capture before finally disables Mapp and removes notification 78.
            android.util.Log.e("MonitorLifecycleTest",
                "Timed out: Mapp=${preferences.getBoolean("Mapp", false)}, " +
                    "notificationIds=${context.getSystemService(NotificationManager::class.java).activeNotifications.map { it.id }}")
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                "dumpsys activity broadcasts"
            )).bufferedReader().useLines { lines ->
                lines.forEach { android.util.Log.e("MonitorLifecycleTest", it) }
            }
            fail("Monitor state did not settle within 5 seconds; see pre-cleanup broadcast evidence")
        }
    }

    @Test fun repeatedStartAndNotificationStopCleanUpOnlyTheMonitor() {
        allowNotifications()
        val manager = context.getSystemService(NotificationManager::class.java)
        ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
            val original = SdkAnalytics.eventSink
            val states = mutableListOf<String>()
            val stops = mutableListOf<String>()
            try {
                SdkAnalytics.eventSink = { _, name, params ->
                    when (name) {
                        "detection_state_changed" -> {
                            assertEquals(setOf("result"), params.keySet())
                            states += requireNotNull(params.getString("result"))
                            error("Analytics unavailable")
                        }
                        "detection_stopped" -> {
                            assertEquals(setOf("reason"), params.keySet())
                            stops += requireNotNull(params.getString("reason"))
                            error("Analytics unavailable")
                        }
                    }
                }
                scenario.onActivity {
                    DetectionStatus.stop(it, reason = null)
                    states.clear()
                    preferences.edit().putBoolean("Mapp", true).apply()
                    val selected = requireNotNull(ListenerAccess.selected(it))
                    DetectionStatus.report(it, selected, callback = ListenerAccess.components(it).first { it != selected })
                    assertTrue(states.isEmpty())
                    DetectionStatus.refresh(it)
                    DetectionStatus.refresh(it)
                    assertTrue(states.single() in setOf("configured", "connected", "disconnected"))
                    assertTrue(stops.isEmpty())
                }
                await { manager.activeNotifications.count { it.id == 78 } == 1 }
                val notification = manager.activeNotifications.single { it.id == 78 }.notification
                assertNull("Detection status must not request sound", notification.sound)
                assertNull("Detection status must not request vibration", notification.vibrate)
                assertEquals(0, notification.defaults and (android.app.Notification.DEFAULT_SOUND or android.app.Notification.DEFAULT_VIBRATE))
                if (Build.VERSION.SDK_INT >= 26) {
                    assertEquals(LocalHelper.onAttach(context).getString(R.string.channel_background_description),
                        manager.getNotificationChannel("runInBg").description)
                    assertEquals(android.app.Notification.GROUP_ALERT_SUMMARY, notification.groupAlertBehavior)
                }
                assertEquals(0, manager.activeNotifications.single { it.id == 78 }.notification.flags and android.app.Notification.FLAG_FOREGROUND_SERVICE)
                manager.cancel(78)
                await { manager.activeNotifications.none { it.id == 78 } }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                await { manager.activeNotifications.any { it.id == 78 } }
                val stopped = mutableListOf<String?>()
                val forwarding = object : ContextWrapper(context) {
                    override fun stopService(service: Intent): Boolean {
                        stopped += service.component?.className
                        return super.stopService(service)
                    }
                }
                ActionReceiver().onReceive(forwarding, Intent().putExtra("action", "runInBG"))
                assertEquals(listOf(SMSMonitorService::class.java.name), stopped)
                assertFalse(preferences.getBoolean("Mapp", true))
                await { manager.activeNotifications.none { it.id == 78 } }
                preferences.edit().putBoolean("Mapp", true).commit()
                scenario.onActivity { DetectionStatus.refresh(it) }
                await { manager.activeNotifications.any { it.id == 78 } }
                manager.activeNotifications.single { it.id == 78 }.notification.actions.single().actionIntent.send()
                await { !preferences.getBoolean("Mapp", true) && manager.activeNotifications.none { it.id == 78 } }
                scenario.onActivity { DetectionStatus.refresh(it) }
                assertTrue(manager.activeNotifications.none { it.id == 78 })
                scenario.onActivity {
                    ActionReceiver().onReceive(it, Intent().putExtra("action", "runInBG"))
                    preferences.edit().putBoolean("Mapp", true).apply()
                    DetectionControls.toggle(it, android.widget.PopupMenu(it, android.view.View(it)).menu.add("test"))
                    assertEquals(listOf("notification_action", "notification_action", "user"), stops)
                }
            } finally {
                SdkAnalytics.eventSink = original
                preferences.edit().putBoolean("Mapp", false).commit()
                DetectionStatus.stop(context)
            }
        }
    }

    @Test fun bootAndOwnUpdateRespectOptInAndIgnoreOtherPackages() {
        allowNotifications()
        val starts = mutableListOf<Intent>()
        val recording = object : ContextWrapper(context) {
            override fun startService(service: Intent) = service.component.also { starts += service }
            override fun startForegroundService(service: Intent) = startService(service)
        }
        val receiver = BootCompleteReceiver()
        try {
            preferences.edit().putBoolean("Mapp", false).commit()
            receiver.onReceive(recording, Intent(Intent.ACTION_BOOT_COMPLETED))
            assertTrue(starts.isEmpty())
            preferences.edit().putBoolean("Mapp", true).commit()
            receiver.onReceive(recording, Intent(Intent.ACTION_PACKAGE_ADDED))
            receiver.onReceive(recording, null)
            assertTrue(starts.isEmpty())
            receiver.onReceive(recording, Intent(Intent.ACTION_BOOT_COMPLETED))
            receiver.onReceive(recording, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            assertTrue("Boot/update must never start a service", starts.isEmpty())
            await { context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == 78 } }
        } finally { DetectionStatus.stop(context) }
    }
}
