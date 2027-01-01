package atlow.chemi.mymada.permissions

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import atlow.chemi.mymada.R
import atlow.chemi.mymada.calls.ListenerAccess
import atlow.chemi.mymada.integrations.SdkAnalytics
import atlow.chemi.mymada.integrations.SetupResult
import atlow.chemi.mymada.settings.DetectionControls
import atlow.chemi.mymada.ui.*

/** One restored owner for the checklist and every trip to Android permission/settings UI. */
class PermissionGuide : DialogFragment() {
    private var missing by mutableStateOf(emptyList<PermissionStep>())
    private var pending by mutableStateOf<String?>(null)
    private var interrupted by mutableStateOf(false)
    private var finished = false
    private val preferences get() = requireContext().getSharedPreferences("Settings", 0)
    private val runtime = registerForActivityResult(ActivityResultContracts.RequestPermission()) { returned() }
    private val settings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { returned() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        pending = state?.getString("pending")
        interrupted = state?.getBoolean("interrupted") ?: false
        refresh()
        if (state == null && requireArguments().getBoolean("enable")) SdkAnalytics.detectionSetup(requireActivity())
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putString("pending", pending)
        out.putBoolean("interrupted", interrupted)
        super.onSaveInstanceState(out)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        missing = permissionPlan(preferences.all,
            requireArguments().getBoolean("enable") || preferences.getBoolean("Mapp", false),
            Build.VERSION.SDK_INT, requireArguments().getBoolean("audio"))
            .filterNot { granted(requireContext(), it) }
    }

    private fun returned() {
        val step = pending?.let(PermissionStep::valueOf)
        pending = null
        refresh()
        if (step != null && granted(requireContext(), step)) {
            if (step == PermissionStep.AUDIO) preferences.edit { putBoolean("allowed", true) }
            requestNext()
        } else interrupted = true // Denial/Back never immediately reopens the same system screen.
    }

    private fun requestNext() {
        if (pending != null || finished) return
        refresh()
        val step = missing.firstOrNull() ?: return finish(true)
        interrupted = false
        pending = step.name
        val launched = tryPermissionLaunch {
            val permission = when (step) {
                PermissionStep.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
                PermissionStep.AUDIO -> audioPermission()
                else -> null
            }
            if (permission != null && ContextCompat.checkSelfPermission(requireContext(), permission) != PackageManager.PERMISSION_GRANTED) {
                val history = requireContext().getSharedPreferences("permissionStatus", 0)
                if (!history.getBoolean(permission, false) || shouldShowRequestPermissionRationale(permission)) {
                    history.edit { putBoolean(permission, true) }
                    runtime.launch(permission)
                    return
                }
            }
            settings.launch(settingsIntent(requireContext(), step))
        }
        if (!launched) {
            pending = null
            interrupted = true
        }
    }

    override fun onCreateDialog(state: Bundle?) = composeDialog {
        AppDialogContent(getString(R.string.permission_guide_title), Modifier.testTag("permission-guide"), buttons = {
            if (missing.isNotEmpty()) {
                AppDialogButton(R.string.dialog_no, "dialog-negative", pending == null) { finish(false) }
            }
            AppDialogButton(if (missing.isEmpty()) R.string.ok else R.string.permission_guide_continue,
                "dialog-positive", pending == null) { requestNext() }
        }) {
            if (missing.isEmpty()) Text(getString(R.string.permission_guide_complete), Modifier.padding(24.dp))
            missing.forEach { step ->
                val message = when (step) {
                    PermissionStep.NOTIFICATIONS -> R.string.permission_guide_notifications
                    PermissionStep.LISTENER -> R.string.permission_guide_listener
                    PermissionStep.OVERLAY -> if (Build.VERSION.SDK_INT >= 30) R.string.permission_guide_overlay_list else R.string.permission_guide_overlay
                    PermissionStep.AUDIO -> R.string.permission_guide_audio
                }
                val systemContext = requireContext().applicationContext
                val label = if (step == PermissionStep.LISTENER) systemContext.getString(R.string.notiMoni)
                    else systemContext.applicationInfo.loadLabel(systemContext.packageManager)
                val description = getString(message, label)
                Text(buildAnnotatedString {
                    append(description)
                    addStyle(SpanStyle(fontWeight = FontWeight.Bold), 0, description.indexOf(':') + 1)
                }, Modifier.testTag("permission-${step.name.lowercase()}").padding(horizontal = 24.dp, vertical = 8.dp))
            }
            if (interrupted) Text(getString(R.string.permission_guide_interrupted),
                Modifier.testTag("permission-interrupted").padding(24.dp))
        }
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        finish(false)
    }

    private fun finish(accepted: Boolean) {
        if (finished) return
        finished = true
        refresh()
        val complete = accepted && missing.isEmpty()
        if (requireArguments().getBoolean("enable")) {
            if (complete) DetectionControls.enable(requireActivity())
            else {
                // Denial or a Settings return is retryable until the guide actually closes.
                val blocker = missing.firstOrNull()
                val result = if ((interrupted || accepted) && blocker != null) SetupResult.BLOCKED else SetupResult.CANCELLED
                SdkAnalytics.detectionSetup(requireActivity(), result, blocker)
            }
        }
        requireArguments().getString("resultKey")?.let {
            parentFragmentManager.setFragmentResult(it, Bundle().apply { putBoolean("granted", complete) })
        }
        dismiss()
    }

    companion object {
        internal inline fun tryPermissionLaunch(launch: () -> Unit): Boolean = try {
            launch()
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }

        internal fun audioPermission() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

        internal fun granted(context: Context, step: PermissionStep): Boolean = when (step) {
            PermissionStep.NOTIFICATIONS -> NotificationPermission.granted(context)
            PermissionStep.LISTENER -> ListenerAccess.selected(context) != null
            PermissionStep.OVERLAY -> Settings.canDrawOverlays(context)
            PermissionStep.AUDIO -> ContextCompat.checkSelfPermission(context, audioPermission()) == PackageManager.PERMISSION_GRANTED
        }

        internal fun settingsIntent(context: Context, step: PermissionStep): Intent = when (step) {
            PermissionStep.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra("app_package", context.packageName).putExtra("app_uid", context.applicationInfo.uid)
            PermissionStep.LISTENER -> {
                val general = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                val detail = if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ListenerAccess.components(context).first().flattenToString()) else general
                if (detail.resolveActivity(context.packageManager) != null) detail else general
            }
            PermissionStep.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                if (Build.VERSION.SDK_INT < 30) data = "package:${context.packageName}".toUri()
            }
            PermissionStep.AUDIO -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
        }

        fun show(activity: FragmentActivity, enable: Boolean = false, onlyIfMissing: Boolean = false) {
            if (onlyIfMissing && !hasMissing(activity, enable)) return
            show(activity.supportFragmentManager, Bundle().apply { putBoolean("enable", enable) })
        }

        fun hasMissing(activity: FragmentActivity, enable: Boolean = false): Boolean =
            permissionPlan(activity.getSharedPreferences("Settings", 0).all,
                enable || activity.getSharedPreferences("Settings", 0).getBoolean("Mapp", false), Build.VERSION.SDK_INT)
                .any { !granted(activity, it) }

        fun requestAudio(manager: FragmentManager, resultKey: String) =
            show(manager, Bundle().apply { putBoolean("audio", true); putString("resultKey", resultKey) })

        private fun show(manager: FragmentManager, args: Bundle) {
            if (manager.findFragmentByTag("permission-guide") == null && !manager.isStateSaved)
                PermissionGuide().apply { arguments = args }.show(manager, "permission-guide")
        }
    }
}
