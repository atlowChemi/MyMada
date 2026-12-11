package atlow.chemi.mymada.ads

import android.app.Activity
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.FullScreenContentCallback
import java.lang.ref.WeakReference

/** One continuation per ad, on the SDK's main thread. Lambdas must not capture the owner. */
internal fun <T : Any> adNavigationCallback(
    owner: T,
    activity: (T) -> Activity,
    onComplete: (T) -> Unit,
): FullScreenContentCallback {
    val reference = WeakReference(owner)
    return object : FullScreenContentCallback() {
        private var completed = false

        override fun onAdDismissedFullScreenContent() {
            if (completed) return
            completed = true
            val current = reference.get() ?: return
            val host = activity(current)
            if (!host.isFinishing && !host.isDestroyed) onComplete(current)
        }

        override fun onAdFailedToShowFullScreenContent(error: AdError) =
            onAdDismissedFullScreenContent()
    }
}
