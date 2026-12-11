package atlow.chemi.mymada.permissions

import org.junit.Assert.assertEquals
import org.junit.Test

class PermissionPlanTest {
    @Test fun configuredCustomSoundStillNeedsAccessWhileDetectionIsOff() {
        assertEquals(listOf(PermissionStep.AUDIO), permissionPlan(mapOf("Napp" to true), false, 37))
        assertEquals(listOf(PermissionStep.AUDIO),
            permissionPlan(mapOf("cut" to true, "NappT2" to true), false, 24))
        assertEquals(emptyList<PermissionStep>(),
            permissionPlan(mapOf("Napp" to true, "Nsou" to false), false, 37))
    }

    @Test fun onlyEnabledFeaturesRequestAccessInStableOrder() {
        val core = listOf(PermissionStep.NOTIFICATIONS, PermissionStep.LISTENER)
        assertEquals(emptyList<PermissionStep>(), permissionPlan(emptyMap<String, Any>(), false, 37))
        assertEquals(core, permissionPlan(emptyMap<String, Any>(), true, 24))
        assertEquals(core + PermissionStep.OVERLAY, permissionPlan(emptyMap<String, Any>(), true, 37))
        assertEquals(core + PermissionStep.OVERLAY, permissionPlan(mapOf("win" to false), true, 24))
        assertEquals(core, permissionPlan(mapOf("win" to false, "not" to false), true, 37))
        assertEquals(core + PermissionStep.AUDIO, permissionPlan(mapOf("Napp" to true), true, 24))
        assertEquals(core, permissionPlan(mapOf("Napp" to true, "Nsou" to false), true, 24))
        assertEquals(core, permissionPlan(mapOf("cut" to true, "NappT1" to true, "callT1" to false), true, 24))
        assertEquals(core + PermissionStep.AUDIO, permissionPlan(mapOf("cut" to true, "NappT2" to true), true, 24))
        assertEquals(core, permissionPlan(mapOf("NappT4" to true, "callT4" to false, "callT6" to false), true, 24))
        assertEquals(listOf(PermissionStep.AUDIO), permissionPlan(emptyMap<String, Any>(), false, 37, audioOnly = true))
    }
}
