package atlow.mymadaadmin

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.VectorDrawable
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextDecoration
import dev.mymada.ui.AppFont
import dev.mymada.ui.AppBrand
import dev.mymada.ui.MyMadaTheme
import dev.mymada.ui.AppTypography
import com.google.firebase.FirebaseApp
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import com.google.firebase.analytics.FirebaseAnalytics
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import java.util.Locale
import java.io.File

class AdminHomeTest {
    private val renamed = mutableListOf<String>()
    private val events = mutableListOf<Pair<String, Bundle>>()
    private lateinit var auth: AdminSessionFixture
    private val compose = createAndroidComposeRule<MainActivity>()
    private val trace = object : ExternalResource() {
        override fun before() {
            MainActivity.traceOverride = { event, parameters -> events += event to Bundle(parameters) }
            auth = AdminSessionFixture()
            MainActivity.sessionOverride = auth.session
            MainActivity.requestsOverride = { RequestsFixture() }
            MainActivity.chatsOverride = { ChatsFixture() }
            MainActivity.usersOverride = {
                object : AdminUsersBackend {
                    override fun profileName() = Tasks.forResult("Demo")
                    override fun rename(name: String) = Tasks.forResult(Unit).also { renamed += name }
                    override fun page(filter: UserFilter, after: String?) = com.google.android.gms.tasks.Tasks.forResult(AdminUserPage(emptyList(), null))
                    override fun detail(uid: String) = com.google.android.gms.tasks.Tasks.forException<AdminUserDetail>(AdminApiException(404))
                    override fun save(user: AdminUser, grants: Set<String>) = com.google.android.gms.tasks.Tasks.forException<Unit>(AdminApiException(403))
                }
            }
        }
        override fun after() { MainActivity.traceOverride = null; MainActivity.sessionOverride = null; MainActivity.requestsOverride = null; MainActivity.usersOverride = null; MainActivity.chatsOverride = null; MainActivity.dictionaryOverride = null }
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(trace).around(compose)

    private fun capturePage(name: String, node: SemanticsNodeInteraction = compose.onRoot()) {
        val bitmap = node.captureToImage().asAndroidBitmap()
        File(compose.activity.filesDir, "admin-$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun licensesIncludeDataStoreProtobufAttribution() {
        compose.onNodeWithText(compose.activity.getString(R.string.nav_more)).performClick()
        compose.onNodeWithTag("licenses").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("license-index").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(isDialog()).assertDoesNotExist()
        capturePage("licenses")
        compose.onNodeWithTag("license-index").performScrollToNode(hasText("Protocol Buffers"))
        compose.onNodeWithText("Protocol Buffers").performClick()
        val copyright = hasText("Copyright 2008 Google Inc.", substring = true)
        compose.onNodeWithTag("license-index").performScrollToNode(copyright)
        compose.onNode(copyright).assertIsDisplayed()
        capturePage("licenses-expanded")
        compose.onNodeWithTag("license-index").performScrollToNode(hasText("Protocol Buffers"))
        compose.onNodeWithText("Protocol Buffers").performClick()
        compose.onNode(copyright).assertDoesNotExist()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("my-account").assertIsDisplayed()
    }

    @Test fun reviewAlertsOpenPendingRequestsAndDictionaryUsingDistinctActions() {
        compose.onNodeWithTag("home-grid").assertExists()
        fun tap(event: String, destination: AdminDestination?) {
            val data = mapOf("event" to event)
            assertNull(AdminAlert.resolve(data, null, null))
            assertNull(AdminAlert.resolve(data, "a", "a"))
            val alert = requireNotNull(AdminAlert.resolve(data, "a", null))
            compose.runOnUiThread {
                compose.activity.startActivity(android.content.Intent(compose.activity, MainActivity::class.java)
                    .setAction(alert.action).addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            compose.waitUntil(5_000) {
                auth.session.navigation.route == destination && compose.activity.hasWindowFocus()
            }
        }
        tap("admin_activation", AdminDestination.AdminCodes)
        compose.onNodeWithTag("filter-pending").assertIsSelected()
        compose.runOnIdle {
            MainActivity.dictionaryOverride = {
                AdminDictionary { _, _, body ->
                    assertEquals("pending", body.getString("filter"))
                    Tasks.forResult(JSONObject().put("entries", org.json.JSONArray()))
                }
            }
            auth.grants = setOf("dictionary:view")
            auth.session.refresh()
        }
        compose.waitUntil(5_000) { auth.session.state == LoginState.Ready }
        tap("admin_dictionary", AdminDestination.dicAdmin)
        compose.onNodeWithTag("dict-filter-pending").assertIsSelected()
        tap("admin_chat", AdminDestination.ChatAdmin)
        compose.onNodeWithTag("chats-screen").assertIsDisplayed()
    }

    @Test fun revokedAuthorizationHidesHomeAndLogoutReturnsToLogin() {
        compose.onNodeWithTag("home-grid").assertExists()
        compose.runOnIdle {
            auth.authorize = { com.google.android.gms.tasks.Tasks.forException(AdminApiException(403)) }
            auth.session.refresh()
        }
        compose.onNodeWithText(compose.activity.getString(R.string.login_denied)).assertIsDisplayed()
        compose.onNodeWithTag("home-grid").assertDoesNotExist()
        compose.onNodeWithTag("logout").performClick()
        compose.onNodeWithTag("google-login").assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("home-grid").assertDoesNotExist()
        compose.onNodeWithTag("google-login").assertIsDisplayed()
    }

    @Test fun vitalsValidateConfirmAndRequireReloadAfterConflict() {
        val ranges = JSONObject()
        for (age in listOf("adult", "child", "baby")) {
            val group = JSONObject()
            for (metric in listOf("pulse", "breathing", "systolic", "diastolic"))
                group.put(metric, JSONObject().put("low", 10).put("high", 20))
            ranges.put(age, group)
        }
        val writes = mutableListOf<JSONObject>()
        val store = AdminVitals { method, path, body ->
            when (method to path) {
                "GET" to "/api/vitals" -> Tasks.forResult(JSONObject().put("revision", 4 + writes.size).put("ranges", ranges))
                "PUT" to "/api/admin/vitals" -> {
                    writes += requireNotNull(body)
                    if (writes.size == 1) Tasks.forException(AdminApiException(409))
                    else Tasks.forResult(JSONObject().put("revision", 6))
                }
                else -> error("Unexpected vitals request")
            }
        }
        compose.runOnUiThread {
            compose.activity.setContent { MyMadaTheme(AppBrand.Admin) {
                androidx.compose.material3.Surface { AdminVitalsScreen(store, androidx.compose.ui.Modifier, authorized = true) }
            } }
        }
        compose.waitUntil { store.draft.isNotEmpty() }
        val low = compose.onNodeWithTag("adult.pulse.low")
        val publish = compose.onNodeWithTag("vitals-publish")
        publish.assertIsNotEnabled()
        capturePage("vitals")
        compose.onNodeWithTag("age-baby").performScrollTo().performClick()
        compose.onNodeWithTag("baby.pulse.low").performTextReplacement("21")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("age-child").performScrollTo().performClick()
        compose.onNodeWithTag("child.pulse.low").assertTextContains("10")
        publish.assertIsNotEnabled()
        compose.onNodeWithTag("age-baby").performScrollTo().performClick()
        compose.onNodeWithTag("baby.pulse.low").assertTextContains("21").performTextReplacement("10")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("age-adult").performScrollTo().performClick()
        low.performTextReplacement("21")
        publish.assertIsNotEnabled()
        fun submit() {
            low.performTextReplacement("12")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            publish.performClick()
            compose.runOnIdle { assertFalse(store.busy) }
            capturePage("vitals-confirm", compose.onNode(isDialog()))
            compose.onNodeWithTag("vitals-confirm").performScrollTo().performClick()
        }
        submit()
        compose.onNodeWithTag("vitals-reload").assertIsDisplayed()
        low.assertTextContains("12").assertIsNotEnabled()
        compose.onNodeWithTag("vitals-reload").performClick()
        low.assertTextContains("10")
        submit()
        compose.onNodeWithText(compose.activity.getString(R.string.vitals_published)).assertIsDisplayed()
        publish.assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(listOf(4, 5), writes.map { it.getInt("revision") })
            val saved = writes.last().getJSONObject("ranges")
            assertEquals(12, saved.getJSONObject("adult").getJSONObject("pulse").getInt("low"))
            assertEquals(ranges.getJSONObject("baby").toString(), saved.getJSONObject("baby").toString())
        }
    }

    @Test fun simulatorPicksOneCodePerCatalogAndPostsOnlyOnSend() {
        val posts = mutableListOf<Pair<String, String>>()
        compose.runOnUiThread {
            compose.activity.setContent {
                MyMadaTheme(AppBrand.Admin) {
                    androidx.compose.material3.Surface {
                    FakeCallScreen(androidx.compose.ui.Modifier, authorized = true) { _, title, body ->
                        posts += title to body
                        true
                    }
                    }
                }
            }
        }
        fun choose(button: String, first: String, second: String) {
            compose.onNodeWithTag(button).performScrollTo().performClick()
            val search = compose.onNodeWithTag("medical-query")
            search.performTextReplacement(first)
            compose.onNodeWithTag("medical-code-$first").performClick().assertIsSelected()
            search.performTextReplacement(second)
            compose.onNodeWithTag("medical-code-$second").performClick().assertIsSelected().performClick().assertIsSelected()
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            capturePage("$button-picker", compose.onNode(isDialog()))
            search.performTextReplacement(first)
            compose.onNodeWithTag("medical-code-$first").assertIsNotSelected()
            compose.onNodeWithTag("medical-done").performClick()
        }
        capturePage("simulator")
        for (mode in Simulation.entries) {
            compose.onNodeWithTag("sim-${mode.name}").performScrollTo().performClick().assertIsSelected()
            if (mode.prefix == null) {
                compose.onNodeWithTag("sim-send").assertIsNotEnabled()
                compose.onNodeWithTag("sim-message").performScrollTo().performTextReplacement(mode.name)
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.onNodeWithTag("sim-send").assertIsEnabled()
            }
        }
        compose.onNodeWithTag("sim-Free").performScrollTo().performClick()
        compose.onNodeWithTag("sim-message").assertTextContains("Free")
        capturePage("simulator-free")
        compose.onNodeWithTag("sim-Responder").performScrollTo().performClick()
        choose("sim-dispatch", "11", "12")
        choose("sim-medical", "2000", "2003")
        compose.runOnIdle { assertTrue(posts.isEmpty()) }
        compose.onNodeWithTag("sim-send").assertIsDisplayed().performClick()
        compose.runOnIdle {
            val (title, body) = posts.single()
            assertTrue(title.startsWith("*אירוע חדש*"))
            assertTrue(Regex("מונה: [0-9]{2} כתובת:").containsMatchIn(body))
            assertTrue(body.endsWith("קוד הזנקה: שריפה. קוד רפואי: הכשת נחש."))
        }
    }

    @Test fun simulatorKeepsListenerMarkersIndependentOfUiLanguage() {
        fun event(mode: Simulation) = simulatedCall(mode, "Test", "A", "B", "message", "9:01", 42)
        assertEquals("*אירוע חדש*9:01" to "message", event(Simulation.Free))
        assertEquals("*הודעה מנהלתית חדשה*9:01" to "message", event(Simulation.Administrative))
        assertTrue(event(Simulation.Group).second.startsWith("הודעת קבוצת התראה צוות. 9:01 מונה: 42"))
        assertTrue(event(Simulation.Crew).second.startsWith("הודעת צוות. 9:01 מונה: 42"))
    }

    @Test fun dictionaryPagesSearchesAndDiscardsLateResponses() {
        val calls = mutableListOf<JSONObject>()
        val delayed = com.google.android.gms.tasks.TaskCompletionSource<JSONObject>()
        fun page(name: String, more: Boolean = false) = JSONObject().apply {
            put("entries", org.json.JSONArray().apply {
                put(JSONObject().put("id", name).put("name", name).put("preview", "Definition")
                    .put("source", "term").put("state", "edits"))
            })
            if (more) put("next", JSONObject().put("id", name))
        }
        compose.runOnIdle {
            auth.session.navigation.navigate(AdminDestination.dicAdmin)
            auth.session.navigation.dictionary = AdminDictionary { _, _, body ->
                calls += body
                when {
                    body.getString("search").isNotEmpty() -> Tasks.forResult(page("Match"))
                    body.getString("filter") == "edits" -> delayed.task
                    body.has("after") -> Tasks.forResult(page("Second"))
                    else -> Tasks.forResult(page("First", more = true))
                }
            }
        }
        compose.onNodeWithText("Second").assertIsDisplayed()
        capturePage("dictionary")
        compose.runOnIdle {
            assertEquals(2, calls.size)
            assertEquals("First", calls.last().getJSONObject("after").getString("id"))
        }
        compose.onNodeWithTag("dict-filter-edits").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("dictionary-search").performClick()
        compose.onNodeWithTag("search-query").performTextInput("needle")
        compose.onNodeWithTag("search-query").performImeAction()
        compose.onNodeWithText("Match").assertIsDisplayed()
        capturePage("dictionary-search")
        compose.runOnIdle {
            assertEquals("edits", calls.last().getString("filter"))
            assertEquals("needle", calls.last().getString("search"))
            assertFalse(calls.last().has("after"))
            delayed.setResult(page("Stale"))
        }
        compose.onNodeWithText("Stale").assertDoesNotExist()
        compose.onNodeWithText("Match").assertExists()
        compose.runOnIdle { auth.session.refresh() }
        compose.waitUntil(5_000) { auth.session.navigation.dictionary == null }
        compose.onNodeWithText("Match").assertDoesNotExist()
        compose.onNodeWithTag("dictionary-search").assertDoesNotExist()
    }

    @Test fun dictionaryReviewsFullDefinitionsAndRetriesExactDecision() {
        val commands = mutableListOf<String>()
        val term = JSONObject().put("id", "term").put("name", "Original").put("source", "term")
            .put("preview", "Short").put("state", "edits").put("current_revision_id", "published")
            .put("definition", "Complete definition")
        val proposal = JSONObject().put("id", "change").put("name", "Edited")
            .put("definition", "Replacement").put("version", "reviewed")
        compose.runOnIdle {
            auth.grants = setOf("dictionary:view", "dictionary:approve")
            MainActivity.dictionaryOverride = {
                AdminDictionary { _, path, body ->
                    when (path) {
                        "/api/dictionary/directory" -> Tasks.forResult(JSONObject().put("entries", org.json.JSONArray().put(term)))
                        "/api/dictionary/detail" -> if (body.getString("source") == "history")
                            Tasks.forResult(JSONObject().put("items", org.json.JSONArray()
                                .put(JSONObject(term.toString()).put("published_at", 1700100000000L))
                                .put(JSONObject(term.toString()).put("id", "older").put("definition", "Historical")
                                    .put("published_at", 1700000000000L))))
                        else Tasks.forResult(JSONObject().put("entry", term).put("items", org.json.JSONArray().put(proposal)))
                        else -> {
                            assertEquals("/api/dictionary/commands", path)
                            commands += body.toString()
                            if (commands.size == 1) Tasks.forException(java.io.IOException())
                            else Tasks.forResult(JSONObject().put("id", body.getString("id")).put("result", "accepted"))
                        }
                    }
                }
            }
            auth.session.refresh()
        }
        compose.waitUntil(5_000) { auth.session.state == LoginState.Ready }
        compose.runOnIdle { auth.session.navigation.navigate(AdminDestination.dicAdmin) }
        compose.onNodeWithTag("dict-term:term").performClick()
        compose.onNodeWithText("Complete definition").assertExists()
        compose.onNodeWithTag("dict-approve-change").assertIsDisplayed()
        capturePage("dictionary-term")
        compose.onNodeWithTag("dictionary-detail").performScrollToNode(hasTestTag("dict-history"))
        compose.onNodeWithTag("dict-history").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Historical Complete definition").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(compose.activity.getString(R.string.dict_current)).assertIsDisplayed()
        capturePage("dictionary-history")
        compose.onNodeWithTag("dict-diff-term").performScrollTo().performClick()
        compose.onNodeWithText("Complete definition").assertExists()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("dictionary-detail").performScrollToNode(hasTestTag("dict-diff-change"))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Original Edited").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("dict-approve-change").assertIsDisplayed().performClick()
        capturePage("dictionary-confirm", compose.onNode(isDialog()))
        compose.onNodeWithTag("dict-confirm").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.retry)).performClick()
        compose.onNodeWithTag("dictionary-list").assertExists()
        compose.runOnIdle {
            assertEquals(2, commands.size)
            assertEquals(commands.first(), commands.last())
            val body = JSONObject(commands.first())
            assertEquals("approve", body.getString("kind"))
            assertEquals("reviewed", body.getString("suggestion_version"))
            assertEquals("published", body.getString("current_revision_id"))
        }
    }

    @Test fun dictionaryViewerEditsOwnProposalWithoutModerationAndKeepsDraftAfterRateLimit() {
        val commands = mutableListOf<JSONObject>()
        val creation = JSONObject().put("id", "new").put("name", "Term").put("source", "creation")
            .put("state", "creation").put("preview", "Short").put("version", "v1")
            .put("definition", "Existing proposal").put("own_id", "new")
        compose.runOnIdle {
            auth.session.navigation.navigate(AdminDestination.dicAdmin)
            auth.session.navigation.dictionary = AdminDictionary { _, path, body ->
                Tasks.forResult(when (path) {
                    "/api/dictionary/directory" -> JSONObject().put("entries", org.json.JSONArray().put(creation))
                    "/api/dictionary/detail" -> JSONObject().put("entry", creation).put("items", org.json.JSONArray())
                    else -> {
                        commands += body
                        JSONObject().put("id", body.getString("id")).put("result", "rate_limited")
                    }
                })
            }
        }
        compose.onNodeWithTag("dict-creation:new").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.dict_yours)).assertExists()
        compose.onNodeWithTag("dictionary-detail").performScrollToNode(hasTestTag("dict-edit"))
        compose.onNodeWithTag("dict-approve-new").assertDoesNotExist()
        compose.onNodeWithTag("dict-reject-new").assertDoesNotExist()
        compose.onNodeWithTag("dict-edit").performScrollTo().performClick()
        compose.onNodeWithTag("dict-definition").assertTextContains("Existing proposal").performTextReplacement("Updated")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("dict-publish").assertDoesNotExist()
        compose.onNodeWithTag("dict-submit").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("Expected one save after Submit", 1, commands.size) }
        val rateLimit = compose.activity.getString(R.string.dict_rate)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(rateLimit).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(rateLimit).assertIsDisplayed()
        compose.onNodeWithTag("dictionary-detail").performScrollToNode(hasTestTag("dict-definition"))
        compose.onNodeWithTag("dict-definition").assertTextContains("Updated").assertIsEnabled()
        compose.runOnIdle {
            val save = commands.single()
            assertEquals("save", save.getString("kind"))
            assertEquals("new", save.getString("suggestion_id"))
            assertTrue(save.isNull("term_id"))
            assertEquals("Updated", save.getString("definition"))
        }
    }

    @Test fun dictionaryDiffKeepsSharedHebrewAndMarksOnlyChanges() {
        val diff = dictionaryDiff("ACLS: שלב ראשון\nסיום", "ACLS: שלב שני\nסיום")
        assertEquals("ACLS: שלב ראשון שני\nסיום", diff.text)
        assertEquals(listOf("ראשון", "שני"), diff.spanStyles.map { diff.text.substring(it.start, it.end) })
        assertEquals(listOf(TextDecoration.LineThrough, TextDecoration.Underline),
            diff.spanStyles.map { it.item.textDecoration })
        assertEquals("ACLS", dictionaryDiff("ACLS", "ACLS").text)
        assertEquals(TextDecoration.LineThrough, dictionaryDiff("A", "").spanStyles.single().item.textDecoration)
        assertEquals(TextDecoration.Underline, dictionaryDiff("", "B").spanStyles.single().item.textDecoration)
    }

    @Test fun dictionaryPublishRetriesTheSameAtomicCommand() {
        val commands = mutableListOf<JSONObject>()
        val term = JSONObject().put("id", "acls").put("name", "ACLS").put("source", "term")
            .put("preview", "Old").put("state", "published").put("current_revision_id", "reviewed")
            .put("definition", "Old")
        compose.runOnIdle {
            auth.grants = setOf("dictionary:view", "dictionary:approve")
            MainActivity.dictionaryOverride = {
                AdminDictionary { _, path, body ->
                    when (path) {
                        "/api/dictionary/directory" -> Tasks.forResult(JSONObject().put("entries", org.json.JSONArray().put(term)))
                        "/api/dictionary/detail" -> Tasks.forResult(JSONObject().put("entry", term).put("items", org.json.JSONArray()))
                        else -> {
                            commands += JSONObject(body.toString())
                            if (commands.size == 1) Tasks.forException(java.io.IOException())
                            else Tasks.forResult(JSONObject().put("id", body.getString("id")).put("result", "accepted"))
                        }
                    }
                }
            }
            auth.session.refresh()
        }
        compose.waitUntil(5_000) { auth.session.state == LoginState.Ready }
        compose.runOnIdle { auth.session.navigation.navigate(AdminDestination.dicAdmin) }
        compose.onNodeWithTag("dict-term:acls").performClick()
        compose.onNodeWithTag("dictionary-detail").performScrollToNode(hasTestTag("dict-edit"))
        compose.onNodeWithTag("dict-edit").performScrollTo().performClick()
        compose.onNodeWithTag("dict-definition").performTextReplacement("Combined")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        capturePage("dictionary-actions")
        assertEquals(compose.onNodeWithTag("dict-submit").fetchSemanticsNode().boundsInRoot.height,
            compose.onNodeWithTag("dict-publish").fetchSemanticsNode().boundsInRoot.height, 1f)
        compose.onNodeWithTag("dict-publish").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(commands.isEmpty()) }
        compose.onNodeWithTag("dict-confirm").performClick()
        val unconfirmed = compose.activity.getString(R.string.dict_unconfirmed)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(unconfirmed).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(unconfirmed).assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, commands.size) }
        compose.onNodeWithText(compose.activity.getString(R.string.retry)).performClick()
        compose.onNodeWithTag("dictionary-list").assertExists()
        compose.runOnIdle {
            assertEquals(listOf("publish", "publish"), commands.map { it.getString("kind") })
            assertEquals("Combined", commands[0].getString("definition"))
            assertEquals("acls", commands[0].getString("term_id"))
            assertTrue(commands[0].isNull("suggestion_id"))
            assertTrue(commands[0].isNull("suggestion_version"))
            assertEquals("reviewed", commands[1].getString("current_revision_id"))
            assertEquals(commands[0].toString(), commands[1].toString())
        }
    }

    @Test fun suspiciousDictionaryReviewSuppressesGeneratedTextAndReloadClearsIt() {
        val term = JSONObject("""{"id":"term","name":"Original","definition":"Text","current_revision_id":"r"}""")
        val response = JSONObject("""{"items":[],"ai_review":{"recommendation":"draft","suspicious":true,
            "reason":"Hidden","draft":{"name":"Hidden","definition":"Hidden"}}}""").put("entry", term)
        val detail = DictionaryDetail(DictionarySummary("term", "term", "Original", "Text", R.string.dict_published),
            { _, path, _ ->
                assertEquals("/api/dictionary/detail", path)
                Tasks.forResult(response)
            }, { fail("Unexpected action") })
        compose.runOnIdle { detail.load() }
        compose.waitUntil(5_000) { !detail.busy }
        compose.runOnIdle {
            assertEquals(DictionaryReview(R.string.dict_ai_suspicious, null, false, null), detail.review)
            response.remove("ai_review")
            detail.reload()
        }
        compose.waitUntil(5_000) { !detail.busy }
        compose.runOnIdle {
            assertNull(detail.review)
            assertEquals("Original", detail.entry?.name)
        }
    }

    @Test fun dictionaryReviewAndRetiredHistoryRemainReadOnlyAcrossThemes() {
        for (language in listOf("he", "en")) for (scale in listOf(1f, 2f)) {
            val current = JSONObject("""{"id":"term","name":"Demo","definition":"Published","current_revision_id":"r"}""")
            val proposal = JSONObject("""{"id":"edit","name":"Demo","definition":"Change","version":"v1"}""")
            val result = JSONObject().put("entry", current).put("items", org.json.JSONArray().put(proposal))
                .put("ai_review", JSONObject("""{"recommendation":"keep","reason":"Keep the broader wording"}"""))
            val store = AdminDictionary { method, _, body ->
                assertEquals("QUERY", method)
                Tasks.forResult(if (body.optString("source") == "history")
                    JSONObject("""{"items":[{"id":"r","name":"Demo","definition":"Retired text","published_at":1700100000000}]}""")
                    else result)
            }
            val row = DictionarySummary("term", "term", "Demo", "Published", R.string.dict_edits)
            compose.runOnIdle { store.open(row) }
            compose.accessContent(language, scale) {
                AdminDictionaryScreen(store, androidx.compose.ui.Modifier, authorized = true, approve = false)
            }
            fun advice() {
                compose.onNodeWithTag("dictionary-detail").performScrollToNode(hasTestTag("dict-advice"))
                compose.onNodeWithTag("dict-advice").performScrollTo().performClick()
                compose.onNodeWithTag("dict-publish").assertDoesNotExist()
            }
            advice()
            compose.onNodeWithText("Keep the broader wording").performScrollTo().assertIsDisplayed()
            capturePage("dictionary-keep-$language-$scale")
            compose.runOnIdle {
                result.put("ai_review", JSONObject("""{"suspicious":true,"reason":"Hidden","recommendation":"draft"}"""))
                store.detail!!.reload()
            }
            advice()
            compose.onNodeWithText("Hidden").assertDoesNotExist()
            compose.onNodeWithTag("dict-use-draft").assertDoesNotExist()
            capturePage("dictionary-suspicious-$language-$scale")
            compose.runOnIdle {
                store.back()
                store.back()
                result.remove("ai_review")
                result.put("items", org.json.JSONArray())
                store.open(row.copy(source = "retired", badge = R.string.dict_retired_term))
            }
            compose.onNodeWithTag("dict-edit").assertDoesNotExist()
            compose.onNodeWithTag("dictionary-detail").performScrollToNode(hasTestTag("dict-history"))
            compose.onNodeWithTag("dict-history").performScrollTo().performClick()
            compose.onNodeWithText("Retired text").performScrollTo().assertIsDisplayed()
            capturePage("dictionary-retired-$language-$scale")
        }
    }

    @Test fun dictionaryAiDraftRequiresHumanConfirmationAndPreservesCreationVersion() {
        val commands = mutableListOf<JSONObject>()
        val creation = JSONObject("""{"id":"new","source":"creation","state":"creation","name":"Term",
            "definition":"Original","preview":"Original","version":"v1"}""")
        val detail = JSONObject("""{"items":[],"ai_review":{"recommendation":"draft","reason":"בדיקה",
            "disagreement":true,"suspicious":false,"draft":{"name":"Edited","definition":"Suggested"}},
            "duplicate_check":{"complete":false,"matches":[{"id":"ref","current_revision_id":"r",
            "name":"Term","definition":"Published text","exact":true,"relation":"unchecked"},
            {"id":"other","name":"Related","definition":"Related text","relation":"related"}]}}""").put("entry", creation)
        compose.runOnIdle {
            auth.grants = setOf("dictionary:view", "dictionary:approve")
            MainActivity.dictionaryOverride = {
                AdminDictionary { _, path, body ->
                    Tasks.forResult(when (path) {
                        "/api/dictionary/directory" -> JSONObject().put("entries", org.json.JSONArray().put(creation))
                        "/api/dictionary/detail" -> detail
                        else -> {
                            commands += body
                            JSONObject().put("id", body.getString("id")).put("result", "accepted")
                        }
                    })
                }
            }
            auth.session.refresh()
        }
        compose.waitUntil(5_000) { auth.session.state == LoginState.Ready }
        compose.runOnIdle { auth.session.navigation.navigate(AdminDestination.dicAdmin) }
        compose.onNodeWithTag("dict-creation:new").performClick()
        capturePage("dictionary-warnings")
        compose.onNodeWithTag("dictionary-detail").performScrollToNode(hasTestTag("dict-advice"))
        compose.onNodeWithTag("dict-advice").performScrollTo().performClick()
        compose.onNodeWithTag("dict-approve-new").assertDoesNotExist()
        for (message in listOf(R.string.dict_ai_disclosure, R.string.dict_ai_incomplete,
            R.string.dict_ai_exact, R.string.dict_ai_disagreement)) {
            compose.onNodeWithText(compose.activity.getString(message)).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithTag("dict-compare-ref").performScrollTo().performClick()
        compose.onNodeWithTag("dict-diff-ref").performScrollTo().assertExists()
        capturePage("dictionary-duplicate")
        compose.onNodeWithTag("dict-compare-ref").performScrollTo().performClick()
        compose.onNodeWithTag("dict-compare-other").performScrollTo().performClick()
        compose.onNodeWithTag("dict-diff-other").performScrollTo().assertIsDisplayed()
        capturePage("dictionary-related")
        compose.onNodeWithTag("dict-compare-other").performScrollTo().performClick()
        compose.onNodeWithTag("dict-diff-ai-draft").performScrollTo().assertExists()
        compose.onNodeWithTag("dict-use-draft").performScrollTo()
        capturePage("dictionary-draft")
        compose.onNodeWithTag("dict-use-draft").performClick()
        compose.onNodeWithTag("dict-name").assertTextContains("Edited")
        compose.onNodeWithTag("dict-definition").assertTextContains("Suggested").performTextReplacement("Human edit")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        capturePage("dictionary-edit")
        compose.onNodeWithTag("dict-submit").assertDoesNotExist()
        compose.onNodeWithTag("dict-publish").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(commands.isEmpty()) }
        compose.onNodeWithTag("dict-confirm").performClick()
        compose.runOnIdle {
            val body = commands.single()
            assertEquals("publish", body.getString("kind"))
            assertEquals("new", body.getString("suggestion_id"))
            assertEquals("v1", body.getString("suggestion_version"))
            assertTrue(body.has("current_revision_id") && body.isNull("current_revision_id"))
            assertEquals("Human edit", body.getString("definition"))
            assertFalse(body.has("ai_review"))
        }
    }

    @Test fun launchStencilKeepsTransparentPulseAndArcsInBothThemes() {
        compose.runOnIdle {
            val launcher = compose.activity.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
            fun checkMark(mark: android.graphics.drawable.Drawable, name: String, ink: Int) {
                val bitmap = Bitmap.createBitmap(348, 348, Bitmap.Config.ARGB_8888)
                mark.setBounds(0, 0, bitmap.width, bitmap.height)
                mark.draw(android.graphics.Canvas(bitmap))
                fun pixel(x: Int, y: Int) = bitmap.getPixel(2 * (37 + x), 2 * (37 + y))
                assertEquals(ink, pixel(50, 12))
                assertEquals(ink, pixel(30, 44))
                assertEquals(0, pixel(50, 22))
                assertEquals(0, pixel(30, 51))
                assertEquals(0, pixel(50, 79))
                File(compose.activity.filesDir, "admin-launch-$name.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            checkMark(launcher.foreground, "launcher", android.graphics.Color.WHITE)
            for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
                val config = Configuration(compose.activity.resources.configuration)
                config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
                val context = compose.activity.createConfigurationContext(config)
                val ink = context.getColor(R.color.launch_ink)
                checkMark(requireNotNull(context.getDrawable(R.drawable.launch_mark)), "static-$night", ink)
                val pulse = context.getDrawable(R.drawable.launch_pulse) as android.graphics.drawable.AnimatedVectorDrawable
                checkMark(pulse, "pulse-$night", ink)
            }
        }
    }

    @Test fun everyRecoveredTileTracesClickAndBack() {
        assertEquals(listOf("FakeCall", "AdminUsers", "AdminCodes", "VitalsAdmin", "ChatAdmin", "dicAdmin", "LogOut", "More"),
            AdminDestination.entries.map { it.name })
        compose.waitForIdle()
        assertEquals(listOf("Home"), screens())
        compose.runOnIdle {
            assertEquals(26, compose.activity.applicationInfo.minSdkVersion)
            val launcher = compose.activity.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
            assertTrue(launcher.foreground is VectorDrawable)
            assertTrue(launcher.background is VectorDrawable)
        }
        val tiles = listOf(
            AdminDestination.FakeCall to R.string.home_simulation,
            AdminDestination.AdminUsers to R.string.home_users,
            AdminDestination.AdminCodes to R.string.home_codes,
            AdminDestination.VitalsAdmin to R.string.home_vitals,
            AdminDestination.ChatAdmin to R.string.nav_chats,
            AdminDestination.dicAdmin to R.string.home_dictionary,
        )
        tiles.forEachIndexed { index, (destination, label) ->
            compose.runOnIdle {
                assertTrue("Home symbols must be density-independent vectors",
                    compose.activity.getDrawable(destination.image) is VectorDrawable)
            }
            compose.onNodeWithTag("home-grid").performScrollToNode(hasTestTag(destination.name))
            assertSharedFont(compose.onNode(hasText(compose.activity.getString(label)) and
                hasAnyAncestor(hasTestTag(destination.name)), useUnmergedTree = true))
            compose.onNodeWithTag(destination.name).assertHasClickAction().performClick()
            compose.onNodeWithTag(when (destination) {
                AdminDestination.AdminCodes -> "requests-screen"
                AdminDestination.AdminUsers -> "users-screen"
                AdminDestination.ChatAdmin -> "chats-screen"
                AdminDestination.VitalsAdmin -> "vitals-screen"
                AdminDestination.FakeCall -> "simulation-screen"
                AdminDestination.dicAdmin -> "dictionary-screen"
                AdminDestination.LogOut, AdminDestination.More -> error("Not a Home tile")
            }).assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(destination.name, screens().last())
                assertEquals(destination.name, clicks().last())
                assertEquals("admin_home", events.last { it.first == FirebaseAnalytics.Event.SELECT_CONTENT }
                    .second.getString(FirebaseAnalytics.Param.CONTENT_TYPE))
            }
            if (index % 2 == 0) compose.onNodeWithTag("back").performClick()
            else compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithTag("home-grid").assertExists()
            compose.runOnIdle {
                assertEquals("Home", screens().last())
                assertEquals("Back", clicks().last())
            }
        }
        compose.runOnIdle {
            assertEquals(13, screens().size)
            assertEquals(12, clicks().size)
            assertTrue("Injected tests must not initialize production Firebase", FirebaseApp.getApps(compose.activity).isEmpty())
        }
        compose.onNodeWithText(compose.activity.getString(R.string.nav_more)).performClick()
        compose.onNodeWithTag("LogOut").performScrollTo().performClick()
        compose.onNode(hasText(compose.activity.getString(R.string.logout)) and
            hasAnyAncestor(isDialog()) and hasClickAction()).performClick()
        compose.onNodeWithTag("google-login").assertIsDisplayed()
        compose.onNodeWithTag("home-grid").assertDoesNotExist()
        capturePage("login")
        compose.runOnIdle { assertEquals("LogOut", clicks().last()) }
    }

    @Test fun tabsRouteBetweenListsAndMoreWithoutDuplicatingHome() {
        compose.runOnIdle {
            auth.account = AdminAccount("a", "admin@example.test") { Tasks.forResult("a-bearer") }
            auth.grants = setOf("codes:view", "chat:view_all", "chat:reply", "admin_permissions:view")
            auth.session.refresh()
        }
        fun tab(label: Int) = compose.onNode(hasText(compose.activity.getString(label)) and
            hasAnyAncestor(hasTestTag("admin-tabs")))
        tab(R.string.nav_home).assertIsSelected()
        tab(R.string.nav_chats).performClick()
        compose.onNodeWithTag("chats-screen").assertIsDisplayed()
        tab(R.string.nav_requests).performClick()
        compose.onNodeWithTag("requests-screen").assertIsDisplayed()
        tab(R.string.nav_more).performClick()
        compose.activityRule.scenario.recreate()
        tab(R.string.nav_more).assertIsSelected()
        compose.onNodeWithTag("AdminUsers").assertDoesNotExist()
        compose.onNodeWithTag("dicAdmin").assertDoesNotExist()
        capturePage("more")
        compose.onNodeWithTag("my-account").performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithTag("profile-page").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.expectedEmail("admin@example.test")).assertIsDisplayed()
        compose.onNodeWithTag("profile-grant-chat:reply").assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.users_self)).performScrollTo().assertIsDisplayed()
        capturePage("profile")
        compose.onNodeWithTag("profile-save").assertIsNotEnabled()
        compose.onNodeWithTag("profile-name").performScrollTo().performTextReplacement("  New name  ")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("profile-save").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("New name"), renamed) }
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("LogOut").performScrollTo().performClick()
        capturePage("logout", compose.onNode(isDialog()))
        compose.onNodeWithText(compose.activity.getString(R.string.invites_cancel)).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.requests_cancel)).performClick()
        tab(R.string.nav_home).performClick()
        compose.onNodeWithTag("home-grid").assertIsDisplayed()
    }

    @Test fun appearancePersistsAndSwitchingKeepsTheProfileDraft() {
        val prefs = compose.activity.getSharedPreferences("admin-display", 0)
        val previous = prefs.getString("appearance", null)
        try {
            compose.onNodeWithText(compose.activity.getString(R.string.nav_more)).performClick()
            compose.onNodeWithTag("my-account").performClick()
            compose.onNodeWithTag("profile-name").performTextReplacement("Unsaved")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.onNodeWithText(compose.activity.getString(dev.mymada.ui.R.string.appearance)).assertDoesNotExist()
            compose.onNodeWithTag("back").performClick()
            fun center(option: dev.mymada.ui.AppAppearance) = compose.onNodeWithText(
                compose.activity.getString(option.label)).fetchSemanticsNode().boundsInRoot.center.x
            val light = center(dev.mymada.ui.AppAppearance.Light)
            val dark = center(dev.mymada.ui.AppAppearance.Dark)
            assertEquals((light + dark) / 2, center(dev.mymada.ui.AppAppearance.System), 1f)
            for (option in listOf(dev.mymada.ui.AppAppearance.Dark, dev.mymada.ui.AppAppearance.Light,
                    dev.mymada.ui.AppAppearance.System)) {
                val choice = compose.onNodeWithText(compose.activity.getString(option.label))
                choice.performScrollTo().performClick().assertIsSelected()
                compose.onNodeWithTag("my-account").assertExists()
                assertEquals(option.name, prefs.getString("appearance", null))
                capturePage("appearance-${option.name}")
                compose.activityRule.scenario.recreate()
                choice.performScrollTo().assertIsSelected()
                compose.onNodeWithTag("my-account").performScrollTo().performClick()
                compose.onNodeWithTag("profile-name").assertTextContains("Unsaved")
                compose.onNodeWithTag("back").performClick()
            }
            compose.runOnIdle { assertTrue(renamed.isEmpty()) }
        } finally {
            prefs.edit().putString("appearance", previous).apply()
        }
    }

    @Test fun recreatedUsersRetainsDestinationWithoutReplayingClick() {
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithTag("users-screen").assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("users-screen").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf("AdminUsers"), clicks())
            assertEquals(listOf("Home", "AdminUsers", "AdminUsers"), screens())
        }
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("home-grid").assertExists()
    }

    @Test fun captureAdminLandingInBothLanguagesAndThemes() {
        for (language in listOf("he", "en")) for (dark in listOf(false, true)) {
            val config = Configuration(compose.activity.resources.configuration).apply {
                setLocale(Locale(language))
                fontScale = 1f
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            val context = compose.activity.createConfigurationContext(config)
            compose.runOnUiThread {
                compose.activity.setContent {
                    CompositionLocalProvider(
                        LocalContext provides context, LocalConfiguration provides config,
                        LocalDensity provides Density(context.resources.displayMetrics.density, 1f),
                        LocalLayoutDirection provides if (language == "he") LayoutDirection.Rtl else LayoutDirection.Ltr,
                    ) {
                        MyMadaTheme(AppBrand.Admin) { AdminLanding(unread = 3, select = {}) }
                    }
                }
            }
            compose.onNodeWithText(context.getString(R.string.chat_unread_count, 3), useUnmergedTree = true)
                .assertIsDisplayed()
            val codes = compose.onNodeWithTag("AdminCodes").fetchSemanticsNode().boundsInRoot
            val users = compose.onNodeWithTag("AdminUsers").fetchSemanticsNode().boundsInRoot
            assertEquals(language == "he", codes.left > users.left)
            val dictionary = compose.onNodeWithTag("dicAdmin").fetchSemanticsNode().boundsInRoot
            val vitals = compose.onNodeWithTag("VitalsAdmin").fetchSemanticsNode().boundsInRoot
            val gap = maxOf(dictionary.left, vitals.left) - minOf(dictionary.right, vitals.right)
            assertEquals(context.resources.displayMetrics.density, gap, 1f)
            val mode = if (dark) "dark" else "light"
            val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            File(compose.activity.filesDir, "admin-home-$language-$mode.png").outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            compose.onNodeWithTag("home-grid").performScrollToKey("FakeCall")
            val button = compose.onNodeWithTag("FakeCall").fetchSemanticsNode().boundsInRoot
            val group = compose.onNodeWithTag("simulator-label", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val icon = compose.onNodeWithTag("simulator-icon", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertEquals(button.center.y, group.center.y, 1f)
            assertEquals(button.center.y, icon.center.y, 1f)
            val leading = if (language == "he") button.right - icon.right else icon.left - button.left
            assertEquals(16f * context.resources.displayMetrics.density, leading, 1f)
            fun baseline(label: Int): Float {
                val node = compose.onNodeWithText(context.getString(label), useUnmergedTree = true)
                val results = mutableListOf<TextLayoutResult>()
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
                return node.fetchSemanticsNode().positionInRoot.y + results.single().firstBaseline
            }
            assertEquals("$language simulator labels", baseline(R.string.home_simulation),
                baseline(R.string.home_check), 1f)
        }
    }

    @Test fun nativeLocaleResourcesRemainReadableInBothDirectionsAtLargeFont() {
        for ((language, title, empty) in listOf(
            Triple("he", "משתמשים", "לא נמצאו מונחים מתאימים"),
            Triple("en", "Users", "No matching terms"),
        )) {
            compose.runOnUiThread {
                val context = compose.activity.createConfigurationContext(
                    Configuration(compose.activity.resources.configuration).apply {
                        setLocale(Locale(language))
                        fontScale = 2f
                    })
                compose.activity.setContent {
                    CompositionLocalProvider(LocalContext provides context,
                        LocalDensity provides Density(context.resources.displayMetrics.density, 2f),
                        LocalLayoutDirection provides if (language == "he") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        MaterialTheme(typography = AppTypography) {
                            AdminHome(MainActivity.traceOverride!!, dictionary = {
                                AdminDictionary { _, _, _ -> Tasks.forResult(JSONObject().put("entries", org.json.JSONArray())) }
                            })
                        }
                    }
                }
            }
            compose.onNodeWithTag("home-grid").performScrollToNode(hasTestTag("AdminUsers"))
            compose.onNodeWithText(title).assertExists()
            assertSharedFont(compose.onNodeWithText(title, useUnmergedTree = true))
            val labels = compose.onAllNodes(hasAnyAncestor(hasTestTag("admin-tabs")) and
                SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Text),
                useUnmergedTree = true).assertCountEquals(4)
            repeat(4) { index ->
                val results = mutableListOf<TextLayoutResult>()
                labels[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
                val layout = results.single()
                assertEquals(layout.layoutInput.text.text, 1, layout.lineCount)
                assertFalse("$language ${layout.layoutInput.text}: ${layout.size} vs " +
                    "${layout.multiParagraph.width} × ${layout.multiParagraph.height}", layout.hasVisualOverflow)
            }
            compose.waitForIdle()
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { bitmap ->
                File(compose.activity.filesDir, "admin-home-$language-font2.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                bitmap.recycle()
            }
            compose.onNodeWithTag("home-grid").performScrollToKey("medical")
            compose.onNodeWithTag("dicAdmin").performClick()
            compose.onNodeWithText(empty).assertIsDisplayed()
            assertSharedFont(compose.onNodeWithText(empty))
            compose.onNodeWithTag("back").performClick()
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun systemAppLanguagesResolveResourcesAndMirroredBackAfterRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(android.app.LocaleManager::class.java)
        val previous = manager.applicationLocales
        val supported = requireNotNull(android.app.LocaleConfig(context).supportedLocales)
        assertEquals(setOf("he", "en"), (0 until supported.size()).map { supported[it].toLanguageTag() }.toSet())
        try {
            for ((language, title) in listOf("en" to "Manage users", "he" to "נהל משתמשים")) {
                compose.runOnUiThread {
                    manager.applicationLocales = android.os.LocaleList.forLanguageTags(language)
                }
                compose.waitUntil(5_000) {
                    compose.activity.resources.configuration.locales[0].toLanguageTag() == language
                }
                compose.onNodeWithTag("AdminUsers").performClick()
                compose.onNodeWithText(title).assertIsDisplayed()
                compose.activityRule.scenario.recreate()
                compose.onNodeWithTag("users-screen").assertIsDisplayed()
                compose.onNodeWithTag("back").assertHasClickAction()
                    .assertContentDescriptionEquals(compose.activity.getString(R.string.back))
                compose.onNodeWithText(compose.activity.getString(R.string.back)).assertDoesNotExist()
                val back = compose.onNodeWithTag("back").fetchSemanticsNode().boundsInRoot
                compose.runOnIdle {
                    val rtl = language == "he"
                    assertEquals(if (rtl) android.view.View.LAYOUT_DIRECTION_RTL else android.view.View.LAYOUT_DIRECTION_LTR,
                        compose.activity.resources.configuration.layoutDirection)
                    assertTrue(compose.activity.getDrawable(dev.mymada.ui.R.drawable.ic_back)!!.isAutoMirrored)
                    val width = compose.activity.window.decorView.width
                    assertEquals(rtl, back.center.x > width / 2f)
                    assertEquals(language, manager.applicationLocales[0].toLanguageTag())
                    assertEquals(title, compose.activity.getString(R.string.admin_users))
                }
                compose.onNodeWithTag("back").performClick()
                compose.onNodeWithTag("home-grid").assertIsDisplayed()
            }
        } finally {
            compose.runOnUiThread { manager.applicationLocales = previous }
        }
    }

    private fun screens() = events.filter { it.first == FirebaseAnalytics.Event.SCREEN_VIEW }
        .map { it.second.getString(FirebaseAnalytics.Param.SCREEN_NAME) }
    private fun clicks() = events.filter { it.first == FirebaseAnalytics.Event.SELECT_CONTENT }
        .map { it.second.getString(FirebaseAnalytics.Param.ITEM_ID) }

    private fun assertSharedFont(node: SemanticsNodeInteraction) {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(AppFont, layouts.single().layoutInput.style.fontFamily)
    }
}
