package atlow.chemi.mymada.integrations

import android.app.Application
import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.widget.EditText
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import atlow.chemi.mymada.*
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.helpers.MyFirebaseMessagingService
import com.google.android.gms.tasks.TaskCompletionSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Run only on the owned offline emulator. All backend outcomes here are fixtures, not live delivery. */
class ActivationIntegrationTest {
    @get:Rule val analytics = SubmissionAnalyticsFixture()
    @get:Rule val offlineIdentity = OfflineActivationRule()
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val preferences = context.getSharedPreferences("Settings", 0)
    private class Backend : OfflineActivationBackend() {
        var tokenResult = TaskCompletionSource<String>()
        var requestResult = TaskCompletionSource<String>()
        var activationResult = TaskCompletionSource<ActivationContract.Result>()
        var historyResult = TaskCompletionSource<List<AccessRequest>>()
        var requests = 0
        var activations = 0
        var historyCalls = 0
        var payload: Map<String, Any>? = null
        var identity: String? = null
        override fun token() = tokenResult.task
        override fun request(payload: Map<String, Any>) = requestResult.task.also { requests++; this.payload = payload }
        override fun activate(key: String, code: String) = activationResult.task.also { activations++; identity = key }
        override fun history() = historyResult.task.also { historyCalls++ }
    }
    private fun main(action: () -> Unit) { instrumentation.runOnMainSync(action); instrumentation.waitForIdleSync() }
    private fun prepare() {
        preferences.edit().putBoolean("realM", false).putBoolean("Mapp", false)
            .remove(ActivationContract.KEY).remove(ActivationContract.REQUEST_KEY)
            .remove("accessSubmission").remove("accessSubmissionId").remove("fcm").remove("chatIdentity").commit()
        main { LocalHelper.setLocale(context, "en") }
    }

    @Test fun requestAwaitsTokenAndAcknowledgementAndAllowsRetry() {
        prepare()
        val backend = Backend()
        lateinit var model: ActivationModel
        main {
            model = ActivationModel(context.applicationContext as Application).apply { this.backend = backend }
            preferences.edit().putString(ActivationContract.KEY, "old-identity").commit()
            model.request("a@example.org", "שם", "& #\nfixture")
            model.request("duplicate@example.org", "duplicate", "duplicate")
            assertTrue(model.state.value!!.busy)
            assertEquals(0, backend.requests)
            backend.tokenResult.setResult("fresh-token")
        }
        main {
            assertEquals(1, backend.requests)
            assertEquals(setOf("id", "name", "email", "reason"), backend.payload!!.keys)
            assertTrue(ActivationContract.validRequestId(backend.payload!!["id"] as String))
            assertEquals("old-identity", preferences.getString(ActivationContract.KEY, ""))
            backend.requestResult.setException(IllegalStateException("fixture write rejected"))
        }
        main {
            assertFalse(model.state.value!!.busy)
            assertEquals(R.string.emailBad, model.state.value!!.message)
            assertEquals("old-identity", preferences.getString(ActivationContract.KEY, ""))
            backend.requestResult = TaskCompletionSource()
            model.request("a@example.org", "שם", "retry")
        }
        main { backend.requestResult.setResult("new-identity") }
        main {
            assertEquals("new-identity", preferences.getString(ActivationContract.REQUEST_KEY, ""))
            assertEquals("old-identity", preferences.getString(ActivationContract.KEY, ""))
            assertEquals(R.string.requestGood, model.state.value!!.message)
            assertEquals(listOf("activation_request result=attempted", "activation_request failure_category=internal result=failed",
                "activation_request result=attempted", "activation_request result=acknowledged"), analytics.events)
        }
    }

    @Test fun activationDoesNotGrantBeforeAckAndRotationDoesNotRepeatWork() {
        prepare()
        val requestId = "12345678-1234-4234-8234-123456789abc"
        preferences.edit().putString(ActivationContract.REQUEST_KEY, requestId).commit()
        val backend = Backend()
        ActivityScenario.launch(codeC::class.java).use { scenario ->
            lateinit var original: Activity
            lateinit var retained: ActivationModel
            scenario.onActivity {
                original = it
                val model = ViewModelProvider(it)[ActivationModel::class.java]
                retained = model
                model.backend = backend
                model.activate("0012", null)
                assertFalse(preferences.getBoolean("realM", false))
                assertEquals(requestId, backend.identity)
            }
            // ActivityScenario.recreate waits for an idle queue; API24's indeterminate
            // progress animation never idles. Observe the actual lifecycle instead.
            val resumed = CountDownLatch(1)
            var recreated: codeC? = null
            val callback = ActivityLifecycleCallback { activity, stage ->
                if (activity is codeC && activity !== original && stage == Stage.RESUMED) {
                    recreated = activity
                    resumed.countDown()
                }
            }
            ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(callback)
            try {
                instrumentation.runOnMainSync { original.recreate() }
                assertTrue(resumed.await(5, TimeUnit.SECONDS))
                instrumentation.runOnMainSync {
                    assertSame(retained, ViewModelProvider(recreated!!)[ActivationModel::class.java])
                    retained.activate("0012", null)
                    assertEquals(1, backend.activations)
                    backend.activationResult.setException(IllegalStateException("fixture rejection"))
                }
                instrumentation.waitForIdleSync()
            } finally { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(callback) }
            scenario.onActivity {
                val model = ViewModelProvider(it)[ActivationModel::class.java]
                assertFalse(preferences.getBoolean("realM", false))
                assertEquals(R.string.emailBad, model.state.value!!.message)
                backend.activationResult = TaskCompletionSource()
                model.activate("0012", null)
            }
            main { backend.activationResult.setResult(ActivationContract.Result.READY) }
            scenario.onActivity {
                assertTrue(preferences.getBoolean("realM", false))
                assertTrue(ViewModelProvider(it)[ActivationModel::class.java].state.value!!.activated)
                assertEquals(listOf("result=attempted", "failure_category=internal result=failed", "result=attempted", "result=acknowledged")
                    .map { "activation_redeem delivery_path=code $it" }, analytics.events)
            }
        }
    }

    @Test fun sharedCallAndPushRegistrationPreservesExistingChannelSettings() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        atlow.chemi.mymada.permissions.NotificationChannels.calls(context)
        atlow.chemi.mymada.permissions.NotificationChannels.push(context)
        // Preserve an already-installed background channel's OS-owned settings too.
        val backgroundBefore = manager.getNotificationChannel("runInBg")
        atlow.chemi.mymada.permissions.NotificationChannels.background(context)
        if (backgroundBefore != null) {
            val background = manager.getNotificationChannel("runInBg")
            assertEquals(backgroundBefore.sound, background.sound)
            assertEquals(backgroundBefore.shouldVibrate(), background.shouldVibrate())
        }
        val before = listOf("notWithWin", "Push", "runInBg").associateWith { manager.getNotificationChannel(it) }
        // Both registration orders must preserve the settings already stored by Android.
        atlow.chemi.mymada.permissions.NotificationChannels.push(context)
        atlow.chemi.mymada.permissions.NotificationChannels.calls(context)
        atlow.chemi.mymada.permissions.NotificationChannels.background(context)
        for ((id, original) in before) {
            val current = manager.getNotificationChannel(id)
            assertEquals(original.importance, current.importance)
            assertEquals(original.sound, current.sound)
            assertEquals(original.audioAttributes, current.audioAttributes)
            assertEquals(original.shouldVibrate(), current.shouldVibrate())
            assertEquals(original.canShowBadge(), current.canShowBadge())
        }
        val calls = manager.getNotificationChannel("notWithWin")
        val strings = LocalHelper.onAttach(context)
        assertEquals(strings.getString(R.string.channel_calls), calls.name.toString())
        assertEquals(strings.getString(R.string.channel_calls_description), calls.description)
        assertEquals("grpTog", calls.group)
        val push = manager.getNotificationChannel("Push")
        assertEquals(strings.getString(R.string.channel_push), push.name.toString())
        assertEquals(strings.getString(R.string.channel_push_description), push.description)
        assertEquals("grpOthers", push.group)
        assertEquals(strings.getString(R.string.channel_background_description), manager.getNotificationChannel("runInBg").description)
    }

    @Test fun notificationTextFollowsAppLocaleAndPreservesChannelSettings() {
        val originalLanguage = LocalHelper.getLanguage(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        val hadPermission = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!hadPermission) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        try {
            for (language in listOf("en", "he")) {
                main { LocalHelper.setLocale(context, language) }
                sharedCallAndPushRegistrationPreservesExistingChannelSettings()
                if (Build.VERSION.SDK_INT >= 26) {
                    assertEquals(if (language == "en") "Push notifications" else "הודעות פוש",
                        manager.getNotificationChannel("Push").name.toString())
                }
                val route = PushRoute.parse(mapOf("type" to "codeApproval", "code" to "0012", "key" to "locale-fixture"))!!
                val id = (route.key + route.code).hashCode()
                manager.cancel(id)
                MyFirebaseMessagingService.publish(context, route)
                compose.waitUntil(5_000) { manager.activeNotifications.any { it.id == id } }
                val extras = manager.activeNotifications.single { it.id == id }.notification.extras
                assertEquals(if (language == "en") "Activation code approved" else "קוד ההפעלה אושר",
                    extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
                assertEquals(if (language == "en") "Your activation code is: 0012" else "קוד ההפעלה שלך הינו: 0012",
                    extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString())
                manager.cancel(id)
            }
            assertEquals(List(2) { "push_publication result=requested" }, analytics.push)
        } finally {
            main { LocalHelper.setLocale(context, originalLanguage) }
        }
    }

    @Test fun coldApprovalHasValidatedIntentAndCannotGrantFromPayloadAlone() {
        prepare()
        val route = PushRoute.parse(mapOf("type" to "codeApproval", "code" to "0012"))!!
        val intent = MyFirebaseMessagingService.destination(context, route)!!
        assertEquals("0012", intent.getStringExtra("code"))
        assertNotEquals(intent.action, MyFirebaseMessagingService.destination(context, route.copy(code = "0013"))!!.action)
        val first = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val second = PendingIntent.getActivity(context, 0, MyFirebaseMessagingService.destination(context, route.copy(code = "0013"))!!,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        assertNotEquals(first, second)
        ActivityScenario.launch<codeC>(intent).use { scenario ->
            compose.onNodeWithTag("integration-error-message").assertTextEquals(LocalHelper.onAttach(context).getString(R.string.codeNotExist))
            assertFalse(preferences.getBoolean("realM", false))
            scenario.recreate()
            compose.onNodeWithTag("integration-error-message").assertTextEquals(LocalHelper.onAttach(context).getString(R.string.codeNotExist))
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        val notificationId = (route.key + route.code).hashCode()
        try {
            MyFirebaseMessagingService.publish(context, route)
            if (Build.VERSION.SDK_INT >= 26) assertNotNull(manager.getNotificationChannel("Push"))
        } finally {
            // This heads-up notification must not intercept a later test's editor tap.
            manager.cancel(notificationId)
        }
        compose.waitUntil(5_000) { manager.activeNotifications.none { it.id == notificationId } }
        val malformed = Intent(context, codeC::class.java).putExtra("toCode", true).putExtra("code", "abcd")
        ActivityScenario.launch<codeC>(malformed).use {
            compose.onNodeWithTag("integration-error-message").assertTextEquals(LocalHelper.onAttach(context).getString(R.string.codeBad))
            assertFalse(preferences.getBoolean("realM", false))
        }
        val monitor = instrumentation.addMonitor(codeC::class.java.name, null, false)
        try {
            context.startActivity(Intent(context, HomePage::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("type", "codeApproval").putExtra("code", "0012"))
            val activity = instrumentation.waitForMonitorWithTimeout(monitor, 5000)
            assertNotNull("FCM launcher cold entry must reach activation", activity)
            assertEquals("0012", activity.intent.getStringExtra("code"))
            assertFalse(preferences.getBoolean("realM", false))
            main { activity.finish() }
            assertEquals(listOf("push_entry delivery_path=push push_destination=activation",
                "push_entry delivery_path=launcher push_destination=activation"),
                analytics.push.filter { it.startsWith("push_entry ") })
        } finally { instrumentation.removeMonitor(monitor); first.cancel(); second.cancel() }
    }

    @Test fun duplicateHintIsSilentEvenWhenPermissionBlocksPublication() {
        val denied = object : android.content.ContextWrapper(context) {
            override fun checkPermission(permission: String, pid: Int, uid: Int) =
                if (permission == android.Manifest.permission.POST_NOTIFICATIONS)
                    android.content.pm.PackageManager.PERMISSION_DENIED else super.checkPermission(permission, pid, uid)
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences(if (name == "ChatHints") "test-hints" else name, mode)
        }
        val hints = denied.getSharedPreferences("ChatHints", 0)
        val route = PushRoute(PushRoute.Kind.CHAT, "", "private", messageId = java.util.UUID.randomUUID().toString())
        try {
            repeat(2) { MyFirebaseMessagingService.publish(denied, route) }
            val outcome = if (Build.VERSION.SDK_INT >= 33) "reason=permission result=blocked" else "result=requested"
            MyFirebaseMessagingService().onMessageReceived(com.google.firebase.messaging.RemoteMessage.Builder("fixture")
                .addData("event", "chat_message").addData("msg", "private").build())
            assertEquals(listOf("push_publication $outcome", "push_publication reason=payload result=unsupported"), analytics.push)
        } finally {
            context.getSystemService(NotificationManager::class.java).cancel(route.messageId.hashCode())
            hints.edit().clear().commit()
        }
    }

    @Test fun legacyLauncherAndValidatedAppLinkCountOnlyAtDestination() {
        prepare()
        lateinit var forwarded: Intent
        val launcher = object : android.content.ContextWrapper(context) {
            override fun startActivity(intent: Intent) { forwarded = intent }
        }
        assertTrue(MyFirebaseMessagingService.routeLauncher(launcher, Intent()
            .putExtra("target", "ActivateCode").putExtra("code", "0012").putExtra("firebaseKey", "offline-key")))
        assertTrue(analytics.push.isEmpty())
        ActivityScenario.launch<codeC>(forwarded).use { it.recreate() }
        val link = "${BuildConfig.BACKEND_URL}/activate#id=12345678-1234-4234-8234-123456789abc&token=${"a".repeat(43)}"
        val backend = Backend().apply { activationResult.setResult(ActivationContract.Result.USED) }
        ActivationModel.backendFactory = { backend }
        fun view(value: String) = Intent(context, codeC::class.java).setAction(Intent.ACTION_VIEW)
            .setData(android.net.Uri.parse(value))
        ActivityScenario.launch<codeC>(view("$link!")).use { it.recreate() }
        ActivityScenario.launch<codeC>(view(link)).use { it.recreate() }
        assertEquals(1, backend.activations)
        assertEquals(listOf("push_entry delivery_path=launcher push_destination=activation",
            "push_entry delivery_path=app_link push_destination=activation"), analytics.push)
    }

    @Test fun tokenRotationPreservesExistingConversationIdentity() {
        prepare()
        preferences.edit().putString("fcm", "historical-conversation").commit()
        MyFirebaseMessagingService.saveToken(context, "fresh-delivery-token")
        MyFirebaseMessagingService.saveToken(context, "second-delivery-token")
        assertEquals("historical-conversation", MyFirebaseMessagingService.chatIdentity(context))
        assertEquals("second-delivery-token", preferences.getString("fcm", ""))
    }

    @Test fun requestDetectionTracksExternalStopAndMenuRecreation() {
        prepare()
        preferences.edit().putBoolean("Mapp", true).commit()
        try {
            ActivityScenario.launch(codeRequest::class.java).use { scenario ->
                compose.onNodeWithTag("activation-request-confirm").performClick()
                assertNativeDetectionUpdates(scenario)
            }
        } finally {
            preferences.edit().putBoolean("Mapp", false).commit()
        }
    }

    @Test fun requestValidationAndConfirmationSurviveRecreationWithoutSending() {
        prepare()
        val language = InstrumentationRegistry.getArguments().getString("captureLanguage", "en")
        main { LocalHelper.setLocale(context, language) }
        ActivityScenario.launch(codeRequest::class.java).use { scenario ->
            fun assertLocalizedTitle() = scenario.onActivity { activity ->
                val expected = activity.getString(R.string.title_activity_code)
                assertEquals(expected, activity.title.toString())
                assertEquals(expected, activity.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar).title.toString())
            }
            assertLocalizedTitle()
            compose.onNodeWithTag("activation-request-confirm").performClick()
            closeSoftKeyboard()
            compose.onNodeWithTag("activation-request-submit").performClick()
            onView(withText(LocalHelper.onAttach(context).getString(R.string.emailNone))).check(matches(isDisplayed()))
            compose.onNodeWithTag("activation-request-0").performScrollTo().performTextReplacement("fixture@example.org")
            compose.onNodeWithTag("activation-request-1").performScrollTo().performTextReplacement("Fixture Name")
            compose.onNodeWithTag("activation-request-2").performScrollTo().performTextReplacement("A&B#\nשלום")
            closeSoftKeyboard()
            compose.onNodeWithTag("activation-request-submit").performClick()
            scenario.recreate()
            assertLocalizedTitle()
            assertEquals(listOf("activation_validation reason=form result=blocked"), analytics.events)
            val text = compose.onNodeWithTag("activation-request-summary").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single()
            val label = text.text.indexOf(LocalHelper.onAttach(context).getString(R.string.msg))
            assertTrue(text.spanStyles.any { it.start == label && it.item.color == androidx.compose.ui.graphics.Color(0xff238bad) })
            assertTrue(text.text.contains("A&B#\nשלום"))
            instrumentation.uiAutomation.waitForIdle(500, 5000)
            val image = instrumentation.uiAutomation.takeScreenshot()
            val directory = File(context.getExternalFilesDir(null), "integrations").apply { mkdirs() }
            File(directory, "confirmation-$language.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
            compose.onNodeWithTag("activation-request-cancel").assertIsDisplayed().performClick()
            compose.onNodeWithTag("activation-request-2").assertTextContains("A&B#\nשלום")
            assertFalse(preferences.contains(ActivationContract.KEY))
        }
    }

    @Test fun capturePublishedLayoutStates() {
        prepare()
        val language = InstrumentationRegistry.getArguments().getString("captureLanguage", "en")
        main { LocalHelper.setLocale(context, language) }
        fun capture(name: String) {
            instrumentation.waitForIdleSync()
            instrumentation.uiAutomation.waitForIdle(500, 5000)
            val image = instrumentation.uiAutomation.takeScreenshot()
            val directory = File(context.getExternalFilesDir(null), "integrations").apply { mkdirs() }
            File(directory, "$name-$language.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
        ActivityScenario.launch(lockPage::class.java).use { capture("gate") }
        ActivityScenario.launch(codeC::class.java).use { capture("activation") }
        ActivityScenario.launch(codeRequest::class.java).use {
            capture("disclaimer")
            compose.onNodeWithTag("activation-request-confirm").performClick()
            capture("request")
            closeSoftKeyboard()
            capture("request-full")
        }
    }

    @Test fun privateHistoryRestoresAndExpiredRequestAllowsReapplicationInBothLocales() {
        prepare()
        for (language in listOf("en", "he")) {
            main { LocalHelper.setLocale(context, language) }
            val backend = Backend()
            val row = AccessRequest("12345678-1234-4234-8234-123456789abc", "pending",
                "שם", "fixture@example.test", "A&B#\nreason", 100)
            ActivityScenario.launch(codeRequest::class.java).use { scenario ->
                compose.onNodeWithTag("activation-request-confirm").performClick()
                scenario.onActivity {
                    val model = ViewModelProvider(it)[ActivationModel::class.java]
                    model.backend = backend
                    model.loadHistory()
                    backend.historyResult.setResult(listOf(row))
                }
                compose.onNodeWithText(LocalHelper.onAttach(context).getString(R.string.accessPending)).assertIsDisplayed()
                compose.onNodeWithTag("activation-request-submit").assertDoesNotExist()
                compose.onNodeWithText(LocalHelper.onAttach(context).getString(R.string.codeNote)).assertDoesNotExist()
                scenario.recreate()
                compose.onNodeWithText("fixture@example.test").assertIsDisplayed()
                scenario.onActivity {
                    backend.historyResult = TaskCompletionSource()
                    ViewModelProvider(it)[ActivationModel::class.java].loadHistory()
                    backend.historyResult.setResult(listOf(row.copy(state = "expired")))
                }
                compose.onNodeWithText(LocalHelper.onAttach(context).getString(R.string.accessExpired)).assertIsDisplayed()
                compose.onNodeWithTag("activation-request-submit").assertIsDisplayed()
                compose.onNodeWithText(LocalHelper.onAttach(context).getString(R.string.codeNote)).assertExists()
            }
        }
    }

    @Test fun approvalNotificationRefreshesColdAndWarmRequestScreenIncludingAnInFlightRead() {
        prepare()
        val backend = Backend()
        val row = AccessRequest("12345678-1234-4234-8234-123456789abc", "pending",
            "שם", "fixture@example.test", "reason", 100)
        val factory = ActivationModel.backendFactory
        main { ActivationModel.backendFactory = { backend } }
        try {
            fun intent() = MyFirebaseMessagingService.destination(context,
                PushRoute.parse(mapOf("event" to "activation_email_sent"))!!)!!
            ActivityScenario.launch<codeRequest>(intent()).use { scenario ->
                lateinit var original: codeRequest
                scenario.onActivity { original = it; assertEquals(1, backend.historyCalls) }
                compose.onNodeWithTag("activation-request-confirm").performClick()
                main { backend.historyResult.setResult(listOf(row)) }
                compose.onNodeWithText(LocalHelper.onAttach(context).getString(R.string.accessPending)).assertIsDisplayed()
                main { backend.historyResult = TaskCompletionSource() }
                context.startActivity(intent().putExtra("delivery", "first"))
                compose.waitUntil(5_000) { original.intent.getStringExtra("delivery") == "first" && backend.historyCalls == 2 }
                // A second notification while a read is outstanding must queue a fresh read.
                context.startActivity(intent().putExtra("delivery", "second"))
                compose.waitUntil(5_000) { original.intent.getStringExtra("delivery") == "second" }
                main {
                    val pending = backend.historyResult
                    backend.historyResult = TaskCompletionSource<List<AccessRequest>>().apply { setResult(listOf(row.copy(state = "approved"))) }
                    pending.setResult(listOf(row))
                }
                compose.onNodeWithText(LocalHelper.onAttach(context).getString(R.string.accessApproved)).assertIsDisplayed()
                scenario.onActivity { assertSame(original, it) }
                assertEquals(List(3) { "push_entry delivery_path=push push_destination=access_status" }, analytics.push)
            }
        } finally { main { ActivationModel.backendFactory = factory } }
    }
}
