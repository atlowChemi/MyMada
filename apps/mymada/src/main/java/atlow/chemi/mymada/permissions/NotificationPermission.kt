package atlow.chemi.mymada.permissions

import android.Manifest
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import atlow.chemi.mymada.R
import atlow.chemi.mymada.ui.*
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Shared foreground UI contract: FragmentResult(resultKey), boolean "granted". */
object NotificationPermission {
    @JvmStatic fun granted(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    @JvmStatic fun request(activity: FragmentActivity, resultKey: String) {
        val manager = activity.supportFragmentManager
        if (granted(activity)) {
            manager.setFragmentResult(resultKey, bundleOf("granted" to true))
        } else if (manager.findFragmentByTag("notification-permission") == null) {
            Prompt().apply { arguments = bundleOf("resultKey" to resultKey) }
                .show(manager, "notification-permission")
        }
    }

    class Prompt : DialogFragment() {
        private var denied by mutableStateOf(false)
        private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (granted(requireContext())) finish(true) else denied = true
        }
        private val settings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            finish(granted(requireContext()))
        }
        override fun onCreate(state: Bundle?) {
            super.onCreate(state)
            denied = state?.getBoolean("denied") ?: false
        }
        override fun onSaveInstanceState(out: Bundle) {
            out.putBoolean("denied", denied)
            super.onSaveInstanceState(out)
        }
        override fun onCreateDialog(state: Bundle?): Dialog = composeDialog {
            AppDialogContent(getString(R.string.notification_permission_title), buttons = {
                AppDialogButton(R.string.dialog_no, "dialog-negative") { finish(false) }
                AppDialogButton(if (denied || Build.VERSION.SDK_INT < 33) R.string.notification_permission_settings
                    else R.string.notification_permission_allow, "dialog-positive") {
                    val launched = PermissionGuide.tryPermissionLaunch {
                        if (denied || Build.VERSION.SDK_INT < 33) {
                            settings.launch(PermissionGuide.settingsIntent(requireContext(), PermissionStep.NOTIFICATIONS))
                        } else permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    if (!launched) finish(false)
                }
            }) {
                Text(getString(if (denied) R.string.notification_permission_denied else R.string.notification_permission_explain),
                    Modifier.padding(horizontal = 24.dp))
            }
        }
        override fun onCancel(dialog: DialogInterface) { super.onCancel(dialog); finish(false) }
        private fun finish(allowed: Boolean) {
            parentFragmentManager.setFragmentResult(requireArguments().getString("resultKey")!!, bundleOf("granted" to allowed))
            dismiss()
        }
    }
}
