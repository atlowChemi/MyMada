package atlow.chemi.mymada

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.ui.activityContent

/** Installed component identity retained; onboarding is rendered by Compose. */
class lockPage : AppCompatActivity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(LocalHelper.onAttach(base))
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activityContent {
            atlow.chemi.mymada.integrations.VolunteerScreen(
                officialApp = { TZ_app() }, enterCode = { cod() }, requestCode = { cond() })
        }
    }
    private fun cod() { startActivity(Intent(this, codeC::class.java)); finish() }
    private fun cond() { startActivity(Intent(this, codeRequest::class.java)) }
    private fun TZ_app() {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.groboot.mdaemergency"))) }
        catch (_: ActivityNotFoundException) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.groboot.mdaemergency")))
        }
    }
    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> { finish(); true }
        else -> super.onOptionsItemSelected(item)
    }
}
