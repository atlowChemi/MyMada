package atlow.chemi.mymada.integrations

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.*
import org.junit.Test

class DispatchContractTest {
    @Test fun restoredDraftKeepsSeenStagesButNewDraftStartsFresh() {
        val state = SavedStateHandle()
        val draft = DispatchProgress(state)
        assertTrue(draft.first(DispatchStage.FIRST_EDIT))
        assertTrue(draft.first(DispatchStage.INVALID_SUBMISSION))
        val restored = DispatchProgress(SavedStateHandle(state.keys().associateWith { state.get<Boolean>(it) }))
        assertFalse(restored.first(DispatchStage.FIRST_EDIT))
        assertFalse(restored.first(DispatchStage.INVALID_SUBMISSION))
        assertTrue(restored.first(DispatchStage.CONFIGURATION_UNAVAILABLE))
        assertTrue(restored.first(DispatchStage.PREVIEW_REACHED))
        assertFalse(restored.first(DispatchStage.PREVIEW_REACHED))
        assertTrue(DispatchProgress(SavedStateHandle()).first(DispatchStage.FIRST_EDIT))
    }

    @Test fun preservesAllTwelveNativeAndRnRecipientsAndBounds() {
        assertEquals(listOf("jerusalem", "ayalon", "asher", "gilboa", "dan", "yarden",
            "yarkon", "carmel", "lachish", "negev", "sharon", "moked4"), DispatchContract.regionKeys)
        assertEquals(listOf("ירושלים", "איילון", "אשר", "גלבוע", "דן", "ירדן",
            "ירקון", "כרמל", "לכיש", "נגב", "שרון", "מוקד 4"), DispatchContract.regions)
        assertEquals(DispatchContract.regions.size, DispatchContract.regionKeys.size)
        assertEquals(0, DispatchContract.region(-1)); assertEquals(0, DispatchContract.region(12))
        assertEquals(0, DispatchContract.region(Int.MIN_VALUE)); assertEquals(0, DispatchContract.region(Int.MAX_VALUE))
        DispatchContract.regionKeys.indices.forEach { assertEquals(it, DispatchContract.region(it)) }
    }
}
