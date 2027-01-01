package atlow.chemi.mymada

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import androidx.activity.compose.setContent
import androidx.appcompat.widget.PopupMenu
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import atlow.chemi.mymada.settings.DetectionMenuActivity
import atlow.chemi.mymada.settings.DetectionStateEffect
import atlow.chemi.mymada.about.AboutScreen
import atlow.chemi.mymada.ads.adNavigationCallback
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.MobileAds
import java.lang.ref.WeakReference

class InfoActivityKt : DetectionMenuActivity() {
    private var goToPriv: InterstitialAd? = null
    private var detecting by mutableStateOf(false)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        resetTitle()
        if (!intent.getBooleanExtra("fromRedesignedHome", false)) {
            MobileAds.initialize(applicationContext) {}
            loadPrivacyAd()
        }
        val menu = PopupMenu(this, View(this)).menu
        onCreateOptionsMenu(menu)
        val detect = menu.findItem(R.id.one)
        val preferences = getSharedPreferences("Settings", 0)
        setContent {
            DetectionStateEffect(preferences, detect) { detecting = it }
            atlow.chemi.mymada.ui.AppTheme {
                AboutScreen(detecting, ::finish, {
                    onOptionsItemSelected(detect)
                    detecting = detect.isChecked
                }, { onOptionsItemSelected(menu.findItem(R.id.action_settings)) }, ::privacy)
            }
        }
    }

    private fun resetTitle() {
        try {
            val label = packageManager.getActivityInfo(componentName, PackageManager.GET_META_DATA).labelRes
            if (label != 0)
                setTitle(label)
        }
        catch (e: PackageManager.NameNotFoundException) {
//            Crashlytics.logException(e)
        }

    }
    private fun privacy() {
        val ad = goToPriv
        goToPriv = null
        if (ad == null) {
            openPrivacy()
            return
        }
        ad.fullScreenContentCallback = adNavigationCallback(this, { it }) {
            it.loadPrivacyAd()
            it.openPrivacy()
        }
        ad.show(this)
    }
    private fun loadPrivacyAd() {
        // An offline ad request can outlive recreation; do not retain the old Activity/view tree.
        val activity = WeakReference(this)
        InterstitialAd.load(applicationContext, getString(R.string.interstitial_ad_unit_id),
            AdRequest.Builder().build(), object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    activity.get()?.let { if (!it.isDestroyed) it.goToPriv = ad }
                }
            })
    }
    private fun openPrivacy() {
        val intent = Intent(applicationContext, PrivacyActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        startActivity(intent)
    }
}
