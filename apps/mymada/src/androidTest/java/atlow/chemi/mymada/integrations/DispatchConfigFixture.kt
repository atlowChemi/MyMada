package atlow.chemi.mymada.integrations

import org.junit.rules.ExternalResource
import org.junit.Assert.assertEquals

/** Synthetic local configuration only; never approves a server identity. */
class DispatchConfigFixture : ExternalResource() {
    private val original = DispatchConfiguration.readSnapshot
    override fun before() { DispatchConfiguration.readSnapshot = { DispatchSnapshot(phones, "\"fixture\"") } }
    private val originalSink = SdkAnalytics.eventSink
    val handoffs = mutableListOf<String>()
    val progress = mutableListOf<String>()
    fun recordDispatch() {
        SdkAnalytics.eventSink = { _, name, params ->
            if (name == "dispatch_sms_handoff" || name == "dispatch_draft_progress") {
                assertEquals(setOf("dispatch_type", "result"), params.keySet())
                val events = if (name == "dispatch_sms_handoff") handoffs else progress
                events += "${params.getString("dispatch_type")}:${params.getString("result")}"
                error("Analytics unavailable")
            }
        }
    }
    override fun after() {
        DispatchConfiguration.readSnapshot = original
        SdkAnalytics.eventSink = originalSink
    }
    companion object {
        val phones = DispatchContract.regionKeys.mapIndexed { index, key ->
            key to "+1202555${(100 + index).toString().padStart(4, '0')}"
        }.toMap()
    }
}
