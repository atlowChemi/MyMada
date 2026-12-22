package atlow.chemi.mymada

import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.integrations.SdkAnalytics
import atlow.chemi.mymada.tools.ToolAnalytics
import org.junit.rules.ExternalResource
import java.util.concurrent.CopyOnWriteArrayList

class ToolAnalyticsFixture : ExternalResource() {
    private val original = SdkAnalytics.eventSink
    val events = CopyOnWriteArrayList<String>()
    val documents = CopyOnWriteArrayList<Pair<String, android.os.Bundle>>()

    override fun before() {
        reset()
        SdkAnalytics.eventSink = { _, name, params ->
            if (name.startsWith("document_")) {
                documents += name to params
                error("Analytics unavailable")
            }
            if (name.startsWith("tool_") || name.startsWith("contraction_") || name == "dictionary_entry_opened") {
                events += (listOf(name) + params.keySet().sorted().map { "$it=${params.getString(it)}" }).joinToString(" ")
                error("Analytics unavailable")
            }
        }
    }

    fun reset() = InstrumentationRegistry.getInstrumentation().runOnMainSync {
        ToolAnalytics.reset()
        events.clear()
        documents.clear()
    }

    override fun after() {
        reset()
        SdkAnalytics.eventSink = original
    }
}
