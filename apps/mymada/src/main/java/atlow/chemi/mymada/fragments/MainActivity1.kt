package atlow.chemi.mymada.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import atlow.chemi.mymada.integrations.IntegrationTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.fragment.app.Fragment
import atlow.chemi.mymada.R
import atlow.chemi.mymada.SettingsPage
import atlow.chemi.mymada.integrations.DispatchConfirmation
import atlow.chemi.mymada.integrations.DispatchStage
import atlow.chemi.mymada.integrations.dispatchProgress
import atlow.chemi.mymada.integrations.FormScreen
import atlow.chemi.mymada.integrations.MedicalPickerDialog

class MainActivity1 : Fragment() {
    private var values by mutableStateOf(List(9) { "" })
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        values = savedInstanceState?.getStringArrayList("form-values")?.takeIf { it.size == 9 }
            ?: List(9) { if (it == 8) savedInstanceState?.getString("medical-selection").orEmpty() else "" }
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        fragmentContent(R.id.rap) {
            IntegrationTheme {
                FormScreen(values, { index, text -> update(index, text) }, {
                    MedicalPickerDialog.show(this@MainActivity1, values[8])
                }, { DispatchConfirmation.show(this@MainActivity1, it) },
                    onInvalid = { dispatchProgress(DispatchStage.INVALID_SUBMISSION) })
            }
        }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        childFragmentManager.setFragmentResultListener("medical-selection", viewLifecycleOwner) { _, result ->
            update(8, result.getString("selected").orEmpty())
        }
    }
    private fun update(index: Int, text: String) {
        if (values[index] == text) return
        values = values.toMutableList().also { it[index] = text }
        dispatchProgress(DispatchStage.FIRST_EDIT)
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList("form-values", ArrayList(values))
        outState.putString("medical-selection", values[8])
        super.onSaveInstanceState(outState)
    }
}
