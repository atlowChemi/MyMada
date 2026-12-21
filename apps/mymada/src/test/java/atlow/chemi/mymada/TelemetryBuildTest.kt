package atlow.chemi.mymada

import org.junit.Assert.assertEquals
import org.junit.Test

class TelemetryBuildTest {
    @Test fun labelsTheRunningVariantEvenWhenAnotherSinkFails() {
        val writes = mutableListOf<Pair<String, String>>()
        tagTelemetryBuild(
            { key, value -> writes += key to value },
            { _, _ -> error("SDK unavailable") },
            { key, value -> writes += key to value },
        )
        val expected = "build_type" to if (BuildConfig.DEBUG) "debug" else "release"
        assertEquals(listOf(expected, expected), writes)
    }
}
