package atlow.chemi.mymada.integrations

import org.junit.rules.ExternalResource

class SubmissionAnalyticsFixture : ExternalResource() {
    private val original = SdkAnalytics.eventSink
    val events = mutableListOf<String>()

    override fun before() {
        SdkAnalytics.eventSink = { _, name, params ->
            if (name.startsWith("activation_") || name.startsWith("chat_") || name.startsWith("identity_")) {
                events += "$name " + params.keySet().sorted().joinToString(" ") { "$it=${params.getString(it)}" }
                error("Analytics unavailable")
            }
        }
    }

    override fun after() { SdkAnalytics.eventSink = original }
}
