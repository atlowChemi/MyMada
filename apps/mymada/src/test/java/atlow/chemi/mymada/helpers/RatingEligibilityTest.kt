package atlow.chemi.mymada.helpers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class RatingEligibilityTest {
    @Test fun requiresBothFiveLaunchesAndThreeFullDays() {
        val first = 1_700_000_000_000L
        val due = first + TimeUnit.DAYS.toMillis(3)
        assertFalse(rateUs.eligible(4, first, due))
        assertFalse(rateUs.eligible(5, first, due - 1))
        assertTrue(rateUs.eligible(5, first, due))
        assertTrue(rateUs.eligible(6, first, due + 1))
    }
}
