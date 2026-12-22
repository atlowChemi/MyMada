package atlow.chemi.mymada.integrations

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import atlow.chemi.mymada.R
import atlow.chemi.mymada.fragments.fragmentContent
import dev.mymada.ui.CodePicker
import dev.mymada.ui.MedicalCatalog

/** Catalog order is retained; selection and search belong to this restorable dialog. */
class MedicalPickerDialog : DialogFragment() {
    private var selected by mutableStateOf(emptySet<String>())
    private var query by mutableStateOf("")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.AlertDialogStyle)
        selected = (savedInstanceState?.getString("selected") ?: requireArguments().getString("selected")).orEmpty().split(", ").toSet()
        query = savedInstanceState?.getString("query").orEmpty()
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        fragmentContent(R.id.userListView) {
            IntegrationTheme {
                val keyboard = LocalSoftwareKeyboardController.current
                atlow.chemi.mymada.ui.AppDialogContent(stringResource(R.string.medical_picker_title),
                    Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp - 48).dp),
                    scrollContent = false, buttons = {
                        atlow.chemi.mymada.ui.AppDialogButton(R.string.ok, "medical-done") { publish(); dismiss() }
                    }) {
                    CodePicker(MedicalCatalog.codes, query, checked = { it.id in selected }, toggle = {
                        selected = if (it.id in selected) selected - it.id else selected + it.id
                        publish()
                    }) { modifier ->
                        IntegrationField(query, { query = it }, label = stringResource(R.string.search),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }), modifier = modifier)
                    }
                }
            }
        }
    override fun onStart() {
        super.onStart()
        requireDialog().window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    private fun publish() {
        parentFragmentManager.setFragmentResult("medical-selection", Bundle().apply { putString("selected", checked()) })
    }
    private fun checked() = MedicalCatalog.codes.filter { it.id != "sep" && it.id in selected }.joinToString(", ") { it.id }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("selected", checked())
        outState.putString("query", query)
        super.onSaveInstanceState(outState)
    }
    companion object {
        fun show(parent: Fragment, selected: String) {
            if (parent.childFragmentManager.findFragmentByTag("medical-picker") != null) return
            MedicalPickerDialog().apply {
                arguments = Bundle().apply { putString("selected", selected) }
            }.show(parent.childFragmentManager, "medical-picker")
        }
    }
}
