package atlow.chemi.mymada.home

import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import atlow.chemi.mymada.*
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import java.lang.ref.WeakReference
import atlow.chemi.mymada.ui.*
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class HomeActions(private val activity: FragmentActivity,
    initializeAds: (android.content.Context) -> Unit = { MobileAds.initialize(it) {} },
    private val loadInterstitial: (android.content.Context, String, InterstitialAdLoadCallback) -> Unit = { context, unit, callback ->
        InterstitialAd.load(context, unit, AdRequest.Builder().build(), callback)
    },
) {
    private var ad: InterstitialAd? = null
    init {
        initializeAds(activity.applicationContext)
        loadAd(this)
    }

    fun open(destination: String) {
        when (destination) {
            "tol" -> launch(activity, UtillitiesAndTools::class.java)
            "tes" -> ActionPrompt.show(activity, "test")
            "mok" -> if (BuildConfig.DEBUG) ActionPrompt.show(activity, "dispatch") else {
                val volunteer = isVolunteer(activity)
                if (volunteer) activity.getSharedPreferences("Settings", 0).edit().putBoolean("realM", true).apply()
                launch(activity, if (volunteer) MokedPage::class.java else lockPage::class.java)
            }
            "con", "inf" -> {
                val current = ad
                ad = null
                if (current == null) afterAd(destination) else {
                    val reference = WeakReference(this)
                    current.fullScreenContentCallback = object : FullScreenContentCallback() {
                        override fun onAdFailedToShowFullScreenContent(error: AdError) = onAdDismissedFullScreenContent()
                        override fun onAdDismissedFullScreenContent() {
                            reference.get()?.takeUnless { it.activity.isDestroyed || it.activity.isFinishing }?.let {
                                loadAd(it)
                                it.afterAd(destination)
                            }
                        }
                    }
                    current.show(activity)
                }
            }
        }
    }

    private fun afterAd(destination: String) {
        if (destination == "inf") launch(activity, InfoActivityKt::class.java)
        else if (isVolunteer(activity)) launch(activity, contactChatActivity::class.java)
        else ActionPrompt.show(activity, "contact")
    }

    class ActionPrompt : DialogFragment() {
        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
            val activity = requireActivity()
            val kind = requireArguments().getString("kind")
            val message = when (kind) {
                "test" -> R.string.TestCallMsg
                "contact" -> R.string.plsNoteCon
                else -> R.string.debug_dispatch_prompt
            }
            val negative = when (kind) {
                "test" -> R.string.TestCallApp
                "contact" -> R.string.plsNoteConCode
                else -> R.string.debug_dispatch
            }
            val positive = when (kind) {
                "test" -> R.string.TestCallSMS
                "contact" -> R.string.title_activity_contact
                else -> R.string.debug_lock
            }
            fun choose(positiveAction: Boolean) {
                when (kind) {
                    "test" -> testCall(activity, if (positiveAction) 3 else 1)
                    "contact" -> launch(activity, if (positiveAction) contactChatActivity::class.java else codeRequest::class.java)
                    "dispatch" -> {
                        activity.getSharedPreferences("Settings", 0).edit().putBoolean("realM", !positiveAction).apply()
                        launch(activity, if (positiveAction) lockPage::class.java else MokedPage::class.java)
                    }
                }
                dismiss()
            }
            return composeDialog {
                AppDialogContent(if (kind == "contact") getString(R.string.plsNote) else null, buttons = {
                    AppDialogButton(negative, "dialog-negative") { choose(false) }
                    AppDialogButton(positive, "dialog-positive") { choose(true) }
                }) { Text(getString(message), Modifier.padding(horizontal = 24.dp)) }
            }
        }
        companion object {
            fun show(activity: FragmentActivity, kind: String) {
                ActionPrompt().apply { arguments = Bundle().apply { putString("kind", kind) } }
                    .show(activity.supportFragmentManager, "home-action:$kind")
            }
        }
    }

    companion object {
        private fun loadAd(owner: HomeActions) {
            val reference = WeakReference(owner)
            owner.loadInterstitial(owner.activity.applicationContext, owner.activity.getString(R.string.interstitial_ad_unit_id),
                object : InterstitialAdLoadCallback() {
                    override fun onAdLoaded(ad: InterstitialAd) {
                        reference.get()?.takeUnless { it.activity.isDestroyed }?.ad = ad
                    }
                })
        }
        private fun launch(activity: FragmentActivity, target: Class<*>) {
            activity.startActivity(Intent(activity, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        private fun isVolunteer(activity: FragmentActivity): Boolean =
            activity.getSharedPreferences("Settings", 0).getBoolean("realM", false) ||
                activity.packageManager.getLaunchIntentForPackage("com.groboot.mdaemergency")?.resolveActivity(activity.packageManager) != null

        private fun testCall(activity: FragmentActivity, type: Int) {
            val preferences = activity.getSharedPreferences("Settings", 0)
            val error = when {
                !preferences.getBoolean("Mapp", false) ||
                    !(preferences.getBoolean("not", true) || preferences.getBoolean("win", true)) -> R.string.APP_reco_off
                preferences.getBoolean("cut", false) && !preferences.getBoolean("callT$type", true) ->
                    if (type == 3) R.string.MISHM_reco_off else R.string.CONAN_reco_off
                else -> null
            }
            if (error != null) { Toast.makeText(activity, error, Toast.LENGTH_SHORT).show(); return }
            val pending = activity.packageManager.getLaunchIntentForPackage("com.groboot.mdaemergency")?.let {
                PendingIntentCompat.getActivity(activity, System.currentTimeMillis().toInt(),
                    it.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS), 0, false)
            }
            LocalBroadcastManager.getInstance(activity).sendBroadcast(Intent("atlow.chemi.MyMada.MADA_APP")
                .putExtra("sourceIntent", pending).putExtra("callT", type)
                .putExtra("text", activity.getString(if (type == 3) R.string.TEAMTest else R.string.CONANTest)))
        }
    }
}
