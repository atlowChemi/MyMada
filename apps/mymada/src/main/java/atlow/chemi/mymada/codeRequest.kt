package atlow.chemi.mymada

import android.content.Intent
import android.os.Bundle
import atlow.chemi.mymada.ui.activityContent
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import atlow.chemi.mymada.fragments.fragmentContent
import atlow.chemi.mymada.integrations.ActivationModel
import atlow.chemi.mymada.integrations.PushDestination
import atlow.chemi.mymada.integrations.observePushEntry
import atlow.chemi.mymada.integrations.IntegrationErrorDialog
import atlow.chemi.mymada.settings.DetectionMenuActivity
import atlow.chemi.mymada.settings.DetectionStateEffect

class codeRequest : DetectionMenuActivity() {
    private lateinit var model: ActivationModel
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observePushEntry(PushDestination.ACCESS_STATUS, savedInstanceState)
        setTitle(R.string.title_activity_code)
        model = ViewModelProvider(this)[ActivationModel::class.java]
        val ui = androidx.compose.runtime.mutableStateOf(model.state.value!!)
        val history = androidx.compose.runtime.mutableStateOf(model.requests.value.orEmpty())
        activityContent {
            DetectionStateEffect(getSharedPreferences("Settings", 0)) { enabled ->
                renderDetection(enabled)
            }
            atlow.chemi.mymada.integrations.IntegrationTheme {
                val state = ui.value
                androidx.compose.foundation.layout.Column {
                    DebugRequestAction(this@codeRequest)
                    atlow.chemi.mymada.integrations.ActivationRequestScreen(state.busy, history.value,
                        { startActivity(Intent(this@codeRequest, codeC::class.java)) }) { email, name, reason ->
                        if (supportFragmentManager.findFragmentByTag("confirm-request") == null) {
                            RequestDialog().apply { arguments = Bundle().apply {
                                putString("email", email); putString("name", name); putString("reason", reason)
                            } }.show(supportFragmentManager, "confirm-request")
                        }
                    }
                }
                if (state.busy) atlow.chemi.mymada.ui.AppAlertDialog(onDismissRequest = {}, text = {
                    androidx.compose.material3.Text(getString(R.string.load), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                })
                if (state.message == R.string.emailBad) IntegrationErrorDialog(getString(state.message)) { model.dismiss() }
                else if (state.message != 0) atlow.chemi.mymada.ui.AppAlertDialog(onDismissRequest = {},
                    text = { androidx.compose.material3.Text(getString(state.message)) }, confirmButton = {
                        androidx.compose.material3.TextButton(onClick = { model.dismiss() }) { androidx.compose.material3.Text(getString(R.string.ok)) }
                    })
            }
        }
        model.state.observe(this) { ui.value = it }
        model.requests.observe(this) { history.value = it }
        model.watchHistory()
        if (savedInstanceState == null) RequestDialog().show(supportFragmentManager, "request-disclaimer")
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("refreshAccess", false)) model.loadHistory()
    }
    override fun onResume() {
        super.onResume()
        atlow.chemi.mymada.integrations.DeviceRegistration.retry(this)
    }

    class RequestDialog : DialogFragment() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            isCancelable = false
            setStyle(STYLE_NORMAL, R.style.AlertDialogStyle)
        }
        override fun onCreateView(inflater: android.view.LayoutInflater, container: android.view.ViewGroup?, savedInstanceState: Bundle?): android.view.View =
            fragmentContent {
                atlow.chemi.mymada.integrations.IntegrationTheme {
                    atlow.chemi.mymada.integrations.ActivationRequestDialog(arguments, onCancel = { dismiss() }, onConfirm = {
                        arguments?.let { args ->
                            ViewModelProvider(requireActivity())[ActivationModel::class.java].request(
                                args.getString("email").orEmpty(), args.getString("name").orEmpty(), args.getString("reason").orEmpty())
                        }
                        dismiss()
                    })
                }
            }
    }
}
