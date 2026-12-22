package atlow.chemi.mymada

import atlow.chemi.mymada.integrations.SdkAnalytics
import org.junit.Assert.assertEquals
import org.junit.rules.ExternalResource
import java.util.concurrent.CopyOnWriteArrayList

class MetroAnalyticsFixture : ExternalResource() {
    private val original = SdkAnalytics.eventSink
    private val events = CopyOnWriteArrayList<String>()
    private val ends = CopyOnWriteArrayList<String>()

    override fun before() {
        SdkAnalytics.eventSink = { _, name, params ->
            if (name == "metronome_end") {
                assertEquals(setOf("reason"), params.keySet())
                ends += params.getString("reason")!!
                error("Analytics unavailable")
            }
            if (name == "metronome_start") {
                assertEquals(setOf("start_source", "result"), params.keySet())
                events += "${params.getString("start_source")}:${params.getString("result")}"
                error("Analytics unavailable")
            }
        }
    }

    fun expect(vararg expected: String) = assertEquals(expected.toList(), events)
    fun expectEnds(vararg expected: String) = assertEquals(expected.toList(), ends)
    override fun after() { SdkAnalytics.eventSink = original }
}
