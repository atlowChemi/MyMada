package atlow.chemi.mymada

import org.junit.Assert.assertEquals
import org.junit.Test

class ResponderRolloutTest {
    @Test fun rolloutRequiresOptInAndKillWinsOverBothFlagsAndDebug() {
        val emergency = mapOf("responder_redesign_emergency_enabled" to "true")
        val enabled = mapOf("responder_redesign_enabled" to "true")
        val both = enabled + emergency
        assertEquals(Experience.Legacy, ResponderRollout.decide(emptyMap()))
        assertEquals(Experience.Legacy, ResponderRollout.decide(emergency))
        assertEquals(Experience.Redesign, ResponderRollout.decide(enabled))
        assertEquals(Experience.RedesignWithEmergency, ResponderRollout.decide(both))
        assertEquals(Experience.Redesign, ResponderRollout.decide(emptyMap(), "Redesign"))
        assertEquals(Experience.Legacy, ResponderRollout.decide(both, "Legacy"))
        for (value in listOf("true", "invalid")) {
            val stopped = both + ("responder_redesign_kill_switch" to value)
            assertEquals(Experience.Legacy, ResponderRollout.decide(stopped))
            assertEquals(Experience.Legacy, ResponderRollout.decide(stopped, "RedesignWithEmergency"))
        }
    }
}
