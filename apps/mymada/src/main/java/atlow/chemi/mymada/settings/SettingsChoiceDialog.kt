package atlow.chemi.mymada.settings

import android.app.Dialog
import android.os.Build
import android.os.Bundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import atlow.chemi.mymada.R
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.ui.*
import java.util.Locale

/** Choices save immediately; FragmentManager restores the destination across recreation. */
class SettingsChoiceDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val activity = requireActivity()
        val region = requireArguments().getBoolean("region")
        val preferences = activity.getSharedPreferences("Settings", 0)
        val language = if (Build.VERSION.SDK_INT >= 33)
            activity.getSystemService(android.app.LocaleManager::class.java).applicationLocales[0]?.language
        else Locale.forLanguageTag(LocalHelper.getLanguage(activity)).language
        val selected = if (region) preferences.getInt("merhav", 0) else when (language) {
            "he", "iw" -> 0
            "en" -> 1
            else -> -1
        }
        val choices = if (region) resources.getStringArray(R.array.region) else arrayOf("עברית", "English")
        return composeDialog {
            AppDialogContent(getString(if (region) R.string.pref_title_region else R.string.pref_title_lang),
                Modifier.testTag("settings-choice"), buttons = {
                    AppDialogButton(R.string.ret, "dialog-negative") { dismiss() }
                }) {
                Column(Modifier.selectableGroup()) {
                    choices.forEachIndexed { index, label ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("choice-$index")
                            .selectable(selected == index, role = Role.RadioButton) {
                                dismiss()
                                if (region) preferences.edit {
                                    putBoolean("pickedMoked", true)
                                    putInt("merhav", index)
                                } else if (selected != index) {
                                    LocalHelper.setLocale(activity, if (index == 0) "he" else "en")
                                    if (Build.VERSION.SDK_INT < 33) activity.recreate()
                                }
                            }.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected == index, onClick = null)
                            Text(label, Modifier.padding(start = 16.dp))
                        }
                    }
                }
            }
        }
    }

    companion object {
        @JvmStatic fun show(activity: FragmentActivity, region: Boolean) {
            SettingsChoiceDialog().apply {
                arguments = Bundle().apply { putBoolean("region", region) }
            }.show(activity.supportFragmentManager, "settings-choice")
        }
    }
}
