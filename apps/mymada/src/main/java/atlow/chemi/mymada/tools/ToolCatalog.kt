package atlow.chemi.mymada.tools

import atlow.chemi.mymada.R

/** Persisted Tools keys and fallback order; protocol submenu routing stays with the host. */
internal enum class Tool(val key: String, val label: Int, val menuId: Int) {
    CONTRACTIONS("contrac", R.string.button_f, R.id.contractionCalc),
    PULSE_CALCULATOR("pulse", R.string.button_c, R.id.pulseCalc),
    METRONOME("metro", R.string.button_d, R.id.metronome),
    VITALS("vital", R.string.button_e, R.id.vitalCalc),
    OXYGEN_CALCULATOR("oxy", R.string.button_g, R.id.oxygenCalc),
    APGAR("apgar", R.string.button_ag, R.id.apgarCalc),
    GLASGOW("glaz", R.string.button_gl, R.id.glazgowCalc),
    DICTIONARY("dict", R.string.button_dict, R.id.dictionary),
    PROTOCOLS("prot", R.string.button_p, R.id.protocoles)
}

internal val toolOptions = Tool.entries
