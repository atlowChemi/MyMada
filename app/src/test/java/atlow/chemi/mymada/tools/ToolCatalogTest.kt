package atlow.chemi.mymada.tools

import atlow.chemi.mymada.R
import org.junit.Assert.assertEquals
import org.junit.Test

class ToolCatalogTest {
    @Test fun preservesPersistedKeysLabelsAndOrderedDestinations() {
        assertEquals(listOf("contrac", "pulse", "metro", "vital", "oxy", "apgar", "glaz", "dict", "prot"),
            toolOptions.map { it.key })
        assertEquals(listOf(R.string.button_f, R.string.button_c, R.string.button_d, R.string.button_e,
            R.string.button_g, R.string.button_ag, R.string.button_gl, R.string.button_dict, R.string.button_p),
            toolOptions.map { it.label })
        assertEquals(listOf(R.id.contractionCalc, R.id.pulseCalc, R.id.metronome, R.id.vitalCalc,
            R.id.oxygenCalc, R.id.apgarCalc, R.id.glazgowCalc, R.id.dictionary, R.id.protocoles),
            toolOptions.map { it.menuId })
    }
}
