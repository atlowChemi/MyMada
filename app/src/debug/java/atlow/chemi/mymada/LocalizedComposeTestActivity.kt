package atlow.chemi.mymada

import android.content.Context
import androidx.activity.ComponentActivity
import atlow.chemi.mymada.helpers.LocalHelper

/** Match production locale attachment so LocaleRefresh can settle after resume. */
class LocalizedComposeTestActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(LocalHelper.onAttach(base))
}
