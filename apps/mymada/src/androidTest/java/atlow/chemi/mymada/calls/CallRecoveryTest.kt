package atlow.chemi.mymada.calls

import android.app.Notification
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.Process
import android.os.Build
import android.os.ParcelFileDescriptor
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.integrations.SafeDiagnostics
import org.junit.Assert.*
import org.junit.Test

/** Persistence/queue policy; external owned-device harness separately kills the actual listener. */
class CallRecoveryTest {
    @Test fun baselinePendingAckStopAndRebootPolicies() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val settings = context.getSharedPreferences("Settings", 0)
        val ledger = context.getSharedPreferences("CallRecovery", 0)
        fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)).use { it.readBytes() }
        val component = ListenerAccess.components(context).first().flattenToString()
        if (Build.VERSION.SDK_INT >= 27) shell("cmd notification allow_listener $component")
        else shell("settings put secure enabled_notification_listeners $component")
        if (Build.VERSION.SDK_INT >= 33) shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        assertNotNull("Harness grants a listener", ListenerAccess.selected(context))
        try {
            // Recovery state is main-thread owned. Keep the policy sequence on that
            // thread so a real listener bind cannot baseline between assertions.
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                settings.edit().putBoolean("Mapp", true).commit()
                CallRecovery.stop(context)
                try {
                    assertFalse("First connection baselines", CallRecovery.connected(context))
                    assertTrue("Same boot/grants reconnects", CallRecovery.connected(context))
                    // Deterministic recent revision after the baseline, without sleeping at an age boundary.
                    val now = System.currentTimeMillis()
                    ledger.edit().putLong("floor", now - 10).commit()
                    val notification = Notification.Builder(context).setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setWhen(now).setContentTitle("*אירוע חדש*").setContentText("הודעת צוות בדיקה").build()
                    val posted = StatusBarNotification("atlow.mymadaadmin", "atlow.mymadaadmin", 1, "tag",
                        Process.myUid(), 1, 0, notification, Process.myUserHandle(), now)
                    val live = Intent("MADA_APP")
                    assertTrue(CallRecovery.track(context, posted, "title", "body", live, false))
                    assertFalse("Queued live callback must not also reconcile", CallRecovery.track(context, posted, "title", "body", Intent(), true))
                    CallRecovery.handled(context, live)
                    assertEquals(1, ledger.getStringSet("handled", emptySet())!!.size)
                    assertTrue(CallRecovery.connected(context))
                    assertFalse("Durable handled revision", CallRecovery.track(context, posted, "title", "body", Intent(), true))
                    assertTrue("Live identical repeat still alerts", CallRecovery.track(context, posted, "title", "body", Intent(), false))
                    val update = Intent()
                    assertTrue("Same ID/post-time but changed content is a different revision", CallRecovery.track(context, posted, "title", "updated", update, true))
                    assertTrue(CallRecovery.allow(context, update))
                    CallRecovery.stop(context)
                    assertFalse("Stop invalidates queued recovery", CallRecovery.allow(context, update))
                    assertFalse(CallRecovery.connected(context))
                    ledger.edit().putInt("boot", -1).commit()
                    assertFalse("Reboot does not replay history", CallRecovery.connected(context))
                    assertFalse("Existing revision predates new baseline", CallRecovery.track(context, posted, "title", "updated", Intent(), true))

                    // An unreadable ledger baselines instead of replaying, even when its report cannot be recorded.
                    val reporter = SafeDiagnostics.shared
                    val reports = mutableListOf<Throwable>()
                    SafeDiagnostics.shared = SafeDiagnostics { reports += it; error("Crashlytics unavailable") }
                    try {
                        ledger.edit().putStringSet("handled", setOf("PRIVATE_RECORD:" + "a".repeat(64))).commit()
                        assertFalse("Unreadable history baselines", CallRecovery.connected(context))
                        assertFalse(ledger.contains("handled"))
                        assertTrue("Baseline persisted", CallRecovery.connected(context))
                        assertTrue("Live delivery continues", CallRecovery.track(context, posted, "title", "body", Intent(), false))
                        val report = reports.single()
                        assertEquals("call_recovery_read:invalid_state", report.message)
                        assertNull(report.cause)
                        val trace = Log.getStackTraceString(report)
                        assertTrue("Frames locate the reader", trace.contains(CallRecovery::class.java.name))
                        assertFalse(trace.contains("PRIVATE_RECORD") || trace.contains("NumberFormatException"))
                    } finally { SafeDiagnostics.shared = reporter }
                } finally {
                    settings.edit().putBoolean("Mapp", false).commit()
                    CallRecovery.stop(context)
                }
            }
        } finally {
            if (Build.VERSION.SDK_INT >= 27) shell("cmd notification disallow_listener $component")
            else shell("settings delete secure enabled_notification_listeners")
        }
    }

    @Test fun unwritableLedgerReportsOnceAndKeepsLiveDeliveryWhenReportingFails() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ledger = context.getSharedPreferences("CallRecovery", 0)
        val unwritable = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val real = super.getSharedPreferences(name, mode)
                if (name != "CallRecovery") return real
                return object : SharedPreferences by real {
                    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by real.edit() {
                        override fun clear(): SharedPreferences.Editor = this
                        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
                        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
                        override fun commit() = false
                    }
                }
            }
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val reporter = SafeDiagnostics.shared
            val reports = mutableListOf<String?>()
            SafeDiagnostics.shared = SafeDiagnostics { reports += it.message; error("Crashlytics unavailable") }
            try {
                val now = System.currentTimeMillis()
                ledger.edit().clear().putString("epoch", "epoch").putLong("floor", now - 10).commit()
                val notification = Notification.Builder(context).setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setWhen(now).build()
                val posted = StatusBarNotification("atlow.mymadaadmin", "atlow.mymadaadmin", 1, "tag",
                    Process.myUid(), 1, 0, notification, Process.myUserHandle(), now)
                val live = Intent("MADA_APP")
                assertTrue(CallRecovery.track(unwritable, posted, "title", "body", live, false))
                assertTrue(CallRecovery.allow(unwritable, live))
                CallRecovery.handled(unwritable, live, dispatched = true)
                CallRecovery.stop(unwritable)
                assertEquals("Failed writes leave the ledger intact", setOf("epoch", "floor"), ledger.all.keys)
                assertEquals(listOf("call_recovery_write:storage"), reports)
                assertTrue("Live delivery continues", CallRecovery.track(unwritable, posted, "title", "body", Intent(), false))
            } finally {
                SafeDiagnostics.shared = reporter
                CallRecovery.stop(context)
            }
        }
    }
}
