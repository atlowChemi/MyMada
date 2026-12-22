package atlow.chemi.mymada.integrations

import org.junit.rules.ExternalResource

class SubmissionAnalyticsFixture : ExternalResource() {
    private val original = SdkAnalytics.eventSink
    val events = mutableListOf<String>()
    val push = java.util.concurrent.CopyOnWriteArrayList<String>()

    override fun before() {
        SdkAnalytics.eventSink = { context, name, params ->
            val target = when {
                name == "push_registration" && context is android.app.Application -> null // background SDK retries
                name.startsWith("push_") -> push
                name.startsWith("activation_") || name.startsWith("chat_") || name.startsWith("identity_") -> events
                else -> null
            }
            if (target != null) {
                target.add("$name " + params.keySet().sorted().joinToString(" ") { "$it=${params.getString(it)}" })
                error("Analytics unavailable")
            }
        }
    }

    override fun after() { SdkAnalytics.eventSink = original }
}
