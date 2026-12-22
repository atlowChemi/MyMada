package atlow.chemi.mymada

import android.content.Context
import android.content.Intent
import android.os.Bundle
import atlow.chemi.mymada.ui.activityContent
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.compose.runtime.mutableStateOf
import atlow.chemi.mymada.integrations.IntegrationTheme
import atlow.chemi.mymada.ui.AppAlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.ComposeView
import atlow.chemi.mymada.integrations.ActivationScreen
import androidx.lifecycle.ViewModelProvider
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.integrations.ActivationModel
import atlow.chemi.mymada.integrations.PushDestination
import atlow.chemi.mymada.integrations.observePushEntry
import atlow.chemi.mymada.integrations.IntegrationErrorDialog

class codeC : AppCompatActivity() {
    private lateinit var model: ActivationModel
    override fun attachBaseContext(base: Context) = super.attachBaseContext(LocalHelper.onAttach(base))
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observePushEntry(PushDestination.ACTIVATION, savedInstanceState)
        model = ViewModelProvider(this)[ActivationModel::class.java]
        val ui = mutableStateOf(model.state.value!!)
        activityContent(back = false, padded = true) {
            IntegrationTheme {
                val state = ui.value
                ActivationScreen(state.busy) { model.submit(it) }
                if (state.busy) AppAlertDialog(onDismissRequest = {}, text = {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Text(getString(R.string.load))
                    }
                })
                if (state.message != 0 && !state.activated) IntegrationErrorDialog(getString(state.message, state.code)) {
                    model.dismiss()
                }
                if (state.message != 0 && state.activated) AppAlertDialog(onDismissRequest = {},
                    text = { Text(getString(state.message, state.code)) }, confirmButton = {
                    TextButton(onClick = {
                        model.dismiss()
                        if (state.activated) { startActivity(Intent(this, MokedPage::class.java)); finish() }
                    }) { Text(getString(R.string.ok)) }
                })
            }
        }
        model.state.observe(this) { ui.value = it }
        handleEntry(intent)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleEntry(intent, retry = true)
    }
    override fun onResume() {
        super.onResume()
        atlow.chemi.mymada.integrations.DeviceRegistration.retry(this)
    }
    private fun handleEntry(intent: Intent, retry: Boolean = false) {
        if (intent.action == Intent.ACTION_VIEW) model.enterLink(intent.dataString.orEmpty(), retry)
        else if (intent.getBooleanExtra("toCode", false)) model.enter(intent.getStringExtra("code"), intent.getStringExtra("fireKey"))
    }
}
