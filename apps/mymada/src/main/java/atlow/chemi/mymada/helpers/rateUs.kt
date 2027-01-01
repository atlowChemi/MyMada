package atlow.chemi.mymada.helpers

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import atlow.chemi.mymada.ui.*
import atlow.chemi.mymada.R
import atlow.chemi.mymada.integrations.SdkAnalytics

open class rateUs {
    companion object {
        private const val APP_PACKAGE_NAME = "atlow.chemi.mymada"
        private const val DAYS_UNTIL_PROMPT = 3
        private const val LAUNCH_UNTIL_PROMPT = 5

        internal fun eligible(launchCount: Long, firstLaunch: Long, now: Long) =
            launchCount >= LAUNCH_UNTIL_PROMPT && now >= firstLaunch + DAYS_UNTIL_PROMPT * 86_400_000L

        @JvmStatic fun app_launched(context: Context) {
            val prefs = context.getSharedPreferences("rate_app", 0)
            if (prefs.getBoolean("dontshowagain", false)) return
            prefs.edit {
                val launchCount = prefs.getLong("launch_count", 0) + 1
                putLong("launch_count", launchCount)
                var firstLaunch = prefs.getLong("date_first_launch", 0)
                if (firstLaunch == 0L) {
                    firstLaunch = System.currentTimeMillis()
                    putLong("date_first_launch", firstLaunch)
                }
                if (eligible(launchCount, firstLaunch, System.currentTimeMillis())) {
                    val manager = (context as FragmentActivity).supportFragmentManager
                    if (manager.findFragmentByTag("rate-app") == null) RatingDialog().show(manager, "rate-app")
                }
            }
        }

    }

    class RatingDialog : DialogFragment() {
        private var shown = false
        internal var openStore: (Intent) -> Unit = { requireContext().startActivity(it) }

        override fun onCreate(state: Bundle?) {
            super.onCreate(state)
            isCancelable = false
            shown = state?.getBoolean("rating_shown") == true
        }

        override fun onStart() {
            super.onStart()
            if (!shown && dialog?.isShowing == true) {
                shown = true
                SdkAnalytics.ratingPrompt(requireContext())
            }
        }

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)
            outState.putBoolean("rating_shown", shown)
        }

        override fun onCreateDialog(state: Bundle?): android.app.Dialog {
            val context = requireContext()
            val title = getString(R.string.app_name)
            fun optOut() { context.getSharedPreferences("rate_app", 0).edit(commit = true) { putBoolean("dontshowagain", true) } }
            fun finish(action: String) {
                SdkAnalytics.ratingPrompt(context, action)
                dismiss()
            }
            return composeDialog {
                AppDialogContent(getString(R.string.rate_title, title), buttons = {
                    AppDialogButton(R.string.dialog_no, "dialog-neutral") { finish("later") }
                    AppDialogButton(R.string.dialog_never, "dialog-negative") { optOut(); finish("never") }
                    AppDialogButton(R.string.dialog_rate_yes, "dialog-positive") {
                        optOut()
                        val outcome = try {
                            openStore(Intent(Intent.ACTION_VIEW, "market://details?id=$APP_PACKAGE_NAME".toUri()))
                            "store_opened"
                        } catch (_: ActivityNotFoundException) {
                            "store_unavailable"
                        }
                        finish(outcome)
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
