package atlow.chemi.mymada.helpers

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.compose.material3.Text
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import atlow.chemi.mymada.ui.*
import atlow.chemi.mymada.R
import atlow.chemi.mymada.integrations.SdkAnalytics

open class rateUs {
    companion object {
        private const val APP_PACKAGE_NAME = "atlow.chemi.mymada"
        private const val DAYS_UNTIL_PROMPT = 3
        private const val LAUNCH_UNTIL_PROMPT = 5

        @JvmStatic fun app_launched(context: Context) {
            val prefs = context.getSharedPreferences("rate_app", 0)
            if (prefs.getBoolean("dontshowagain", false)) return
            val editor = prefs.edit()
            val launchCount = prefs.getLong("launch_count", 0) + 1
            editor.putLong("launch_count", launchCount)
            var firstLaunch = prefs.getLong("date_first_launch", 0)
            if (firstLaunch == 0L) {
                firstLaunch = System.currentTimeMillis()
                editor.putLong("date_first_launch", firstLaunch)
            }
            if (launchCount >= LAUNCH_UNTIL_PROMPT) {
                SdkAnalytics.ratePrompt(context, launchCount, firstLaunch)
                Log.e("Launch:", "number: $launchCount")
                if (System.currentTimeMillis() >= firstLaunch + DAYS_UNTIL_PROMPT * 24 * 60 * 60 * 1000) {
                    val manager = (context as FragmentActivity).supportFragmentManager
                    if (manager.findFragmentByTag("rate-app") == null) RatingDialog().show(manager, "rate-app")
                }
            }
            editor.apply()
        }

    }

    class RatingDialog : DialogFragment() {
        override fun onCreate(state: Bundle?) {
            super.onCreate(state)
            isCancelable = false
        }
        override fun onCreateDialog(state: Bundle?): android.app.Dialog {
            val context = requireContext()
            val title = getString(R.string.app_name)
            fun optOut() { context.getSharedPreferences("rate_app", 0).edit().putBoolean("dontshowagain", true).commit() }
            return composeDialog {
                AppDialogContent(getString(R.string.rate_title, title), buttons = {
                    AppDialogButton(R.string.dialog_no, "dialog-neutral") { dismiss() }
                    AppDialogButton(R.string.dialog_never, "dialog-negative") { optOut(); dismiss() }
                    AppDialogButton(R.string.dialog_rate_yes, "dialog-positive") {
                    optOut()
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$APP_PACKAGE_NAME")))
                    } catch (_: ActivityNotFoundException) {
                        // Preserve the installed behavior when no market handler is available.
                    }
                    dismiss()
                    }
                }) {
                    androidx.compose.ui.viewinterop.AndroidView(factory = {
                        android.widget.ImageView(it).apply {
                            setImageResource(context.applicationInfo.icon)
                            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        }
                    }, modifier = Modifier.padding(horizontal = 24.dp).size(48.dp))
                    Text(getString(R.string.rate_message, title), Modifier.padding(horizontal = 24.dp))
                }
            }
        }
    }
}
