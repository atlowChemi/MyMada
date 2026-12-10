package atlow.chemi.mymada.tools

import atlow.chemi.mymada.R

internal data class ToolOption(val key: String, val label: Int, val menuId: Int)

/** Persisted Tools keys and fallback order; protocol submenu routing stays with the host. */
internal val toolOptions = listOf(
    ToolOption("contrac", R.string.button_f, R.id.contractionCalc),
    ToolOption("pulse", R.string.button_c, R.id.pulseCalc),
    ToolOption("metro", R.string.button_d, R.id.metronome),
    ToolOption("vital", R.string.button_e, R.id.vitalCalc),
    ToolOption("oxy", R.string.button_g, R.id.oxygenCalc),
    ToolOption("apgar", R.string.button_ag, R.id.apgarCalc),
    ToolOption("glaz", R.string.button_gl, R.id.glazgowCalc),
    ToolOption("dict", R.string.button_dict, R.id.dictionary),
    ToolOption("prot", R.string.button_p, R.id.protocoles),
)
