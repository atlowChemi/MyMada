package atlow.chemi.mymada.calls

import android.os.SystemClock
import atlow.chemi.mymada.integrations.SdkAnalytics
import org.junit.Assert.assertEquals
import org.junit.rules.ExternalResource
import java.util.concurrent.CopyOnWriteArrayList

/** Records exact alert parameters, then throws: reporting must never affect an alert. */
class CallAlertAnalyticsFixture : ExternalResource() {
    private val original = SdkAnalytics.eventSink
    private val events = CopyOnWriteArrayList<String>()

    override fun before() {
        SdkAnalytics.eventSink = { _, name, params ->
            if (name.startsWith("call_alert_")) {
                events += name.removePrefix("call_alert_") + params.keySet().sorted()
                    .joinToString("") { " $it=${params.getString(it)}" }
                error("Analytics unavailable")
            }
        }
    }

    fun expect(vararg expected: String) {
        val deadline = SystemClock.uptimeMillis() + 3000
        while (events.size < expected.size && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(20)
        assertEquals(expected.toList(), events.toList())
        events.clear()
    }

    override fun after() { SdkAnalytics.eventSink = original }
}
