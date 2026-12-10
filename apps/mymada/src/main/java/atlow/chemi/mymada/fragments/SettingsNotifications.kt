package atlow.chemi.mymada.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import atlow.chemi.mymada.R
import atlow.chemi.mymada.SettingsPage
import atlow.chemi.mymada.settings.*

class SettingsNotifications : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?) = fragmentContent(R.id.compose_notifications) {
        val preferences = requireContext().getSharedPreferences("Settings", 0)
        val values = preferences.observeSettings()
        SettingsList {
            SettingsLink("permissions", R.string.permission_guide_title) {
                atlow.chemi.mymada.permissions.PermissionGuide.show(requireActivity())
            }
            SettingsToggle(preferences, values, "cut", R.string.pref_title_cutA, false, R.string.pref_description_cutA_on, R.string.pref_description_cutA_off, 8)
            SettingsToggle(preferences, values, "stat", R.string.pref_title_state, false, R.string.pref_description_state_on, R.string.pref_description_state_off)
            SettingsToggle(preferences, values, "statVib", R.string.pref_title_stateVib, false, R.string.pref_description_stateVib_on, R.string.pref_description_stateVib_off)
            SettingsHeading(R.string.title_low_calls)
            SettingsToggle(preferences, values, "callT6", R.string.findT6, true, R.string.findT6_on, R.string.findT6_off, 8)
            SettingsToggle(preferences, values, "callT4", R.string.findT4, true, R.string.findT4_on, R.string.findT4_off)
            SettingsLink("sound-settings", R.string.pref_header_sound_and_vib) {
                (requireActivity() as SettingsPage).displayFragment(SettingsNotificationsSounds(), R.id.soundAndVib)
            }
        }
    }

    override fun onViewCreated(view: android.view.View, state: Bundle?) {
        requireActivity().setTitle(R.string.pref_header_notifications)
    }
}
