package atlow.chemi.mymada.settings

import android.app.Dialog
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import atlow.chemi.mymada.R
import atlow.chemi.mymada.ui.restoreNativeActionMinimumHeight
import atlow.chemi.mymada.ui.restoreNativeDialogLineSpacing
import atlow.chemi.mymada.helpers.LocalHelper
import java.util.Locale

/** Native published choice controls, with FragmentManager-owned restoration. */
class SettingsChoiceDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val activity = requireActivity()
        val region = requireArguments().getBoolean("region")
        val preferences = activity.getSharedPreferences("Settings", 0)
        val language = Locale.forLanguageTag(LocalHelper.getLanguage(activity)).language
        val selected = if (region) preferences.getInt("merhav", 0) else if (language == "he" || language == "iw") 0 else 1
        val choices = if (region) resources.getStringArray(R.array.region)
            else arrayOf("עברית", "English")
        return AlertDialog.Builder(activity, R.style.SettingsNativeAlertTheme)
            .setTitle(if (region) R.string.pref_title_region else R.string.pref_title_lang)
            .setNegativeButton(R.string.ret) { _, _ -> dismiss() }
            .setSingleChoiceItems(choices, selected) { _, which ->
                dismiss()
                if (region) {
                    preferences.edit().putBoolean("pickedMoked", true).putInt("merhav", which).apply()
                } else if (selected != which) {
                    LocalHelper.setLocale(activity, if (which == 0) "he" else "en")
                    if (Build.VERSION.SDK_INT < 33) activity.recreate()
                }
            }.create()
    }

    override fun onStart() {
        super.onStart()
        val alert = requireDialog() as AlertDialog
        restoreNativeAlertTextMetrics(alert)
        if (Build.VERSION.SDK_INT >= 33) {
            // Native target29 adds fallback spacing for Hebrew, not the boring English list label.
            fun restoreChoiceText(view: android.view.View) {
                (view as? TextView)?.let { it.setFallbackLineSpacing(android.text.BoringLayout.isBoring(it.text, it.paint) == null) }
            }
            alert.listView.apply {
                for (index in 0 until childCount) restoreChoiceText(getChildAt(index))
                setOnHierarchyChangeListener(object : android.view.ViewGroup.OnHierarchyChangeListener {
                    override fun onChildViewAdded(parent: android.view.View, child: android.view.View) = restoreChoiceText(child)
                    override fun onChildViewRemoved(parent: android.view.View, child: android.view.View) = Unit
                })
            }
        }
        // AppCompat's button bar uses layoutDirection="locale" (process locale), not the app selection.
        (alert.getButton(AlertDialog.BUTTON_NEGATIVE).parent as android.view.View).layoutDirection =
            resources.configuration.layoutDirection
    }

    companion object {
        @JvmStatic fun show(activity: FragmentActivity, region: Boolean) {
            SettingsChoiceDialog().apply {
                arguments = Bundle().apply { putBoolean("region", region) }
            }.show(activity.supportFragmentManager, "settings-choice")
        }
    }
}

/** Target29 used locale-independent minimums and fallback spacing only for wrapped text. */
internal fun restoreNativeAlertTextMetrics(alert: AlertDialog) {
    alert.restoreNativeActionMinimumHeight(theme = R.style.SettingsNativeAlertTheme, fallback = 0)
    listOfNotNull(alert.findViewById<TextView>(androidx.appcompat.R.id.alertTitle),
        alert.getButton(AlertDialog.BUTTON_NEGATIVE), alert.getButton(AlertDialog.BUTTON_POSITIVE)).forEach { text ->
        text.restoreNativeDialogLineSpacing()
    }
}
