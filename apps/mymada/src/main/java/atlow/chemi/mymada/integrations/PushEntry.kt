package atlow.chemi.mymada.integrations

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import atlow.chemi.mymada.BuildConfig

internal const val PUSH_ENTRY = "atlow.chemi.mymada.PUSH_ENTRY"
internal const val LAUNCHER_ENTRY = "atlow.chemi.mymada.LAUNCHER_ENTRY"

internal enum class PushDestination { CHAT, ACTIVATION, ACCESS_STATUS, DISPATCH, METRONOME }

internal fun ComponentActivity.observePushEntry(destination: PushDestination, state: Bundle?) {
    fun consume(entry: Intent) {
        val path = when {
            destination == PushDestination.ACTIVATION && entry.action == Intent.ACTION_VIEW -> {
                if (ActivationLink.parse(entry.dataString.orEmpty(), BuildConfig.BACKEND_URL) == null) return
                "app_link"
            }
            entry.getBooleanExtra(LAUNCHER_ENTRY, false) -> "launcher"
            destination == PushDestination.CHAT && entry.getBooleanExtra(PUSH_ENTRY, false) -> "push"
            destination == PushDestination.ACCESS_STATUS && entry.getBooleanExtra("refreshAccess", false) -> "push"
            destination == PushDestination.ACTIVATION && entry.getBooleanExtra("toCode", false) &&
                ActivationContract.validCode(entry.getStringExtra("code")) -> "push"
            else -> return
        }
        SdkAnalytics.event(this, "push_entry", Bundle().apply {
            putString("delivery_path", path)
            putString("push_destination", destination.name.lowercase())
        })
    }
    if (state == null) consume(intent)
    addOnNewIntentListener(::consume)
}
