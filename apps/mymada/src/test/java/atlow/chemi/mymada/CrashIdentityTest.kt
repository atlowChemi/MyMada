package atlow.chemi.mymada

import org.junit.Assert.assertEquals
import org.junit.Test

class CrashIdentityTest {
    @Test fun startupClearsTheCustomIdEvenAfterAnUnavailableSdk() {
        val writes = mutableListOf<String>()
        clearLegacyCrashUserId { error("Crashlytics unavailable") }
        clearLegacyCrashUserId { writes.add(it) }
        assertEquals(listOf(""), writes)
    }
}
