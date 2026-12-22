package atlow.chemi.mymada

import android.os.Bundle
import atlow.chemi.mymada.ui.activityContent
import android.view.View
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import atlow.chemi.mymada.fragments.fragmentContent
import atlow.chemi.mymada.integrations.ChatContract
import atlow.chemi.mymada.integrations.ChatModel
import atlow.chemi.mymada.integrations.PushDestination
import atlow.chemi.mymada.integrations.observePushEntry
import atlow.chemi.mymada.settings.DetectionMenuActivity
import atlow.chemi.mymada.settings.DetectionStateEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable

class contactChatActivity : DetectionMenuActivity() {
    private lateinit var model: ChatModel
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        atlow.chemi.mymada.sync.AppSync.refresh(application, "chat")
        model.connect()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observePushEntry(PushDestination.CHAT, savedInstanceState)
        // Resize the weighted conversation above the IME instead of panning the toolbar away.
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setTitle(R.string.title_activity_contact)
        model = ViewModelProvider(this)[ChatModel::class.java]
        val ui = androidx.compose.runtime.mutableStateOf(model.state.value!!)
        activityContent {
            DetectionStateEffect(getSharedPreferences("Settings", 0)) { enabled ->
                renderDetection(enabled)
            }
            atlow.chemi.mymada.integrations.IntegrationTheme {
                var emptyMessage by rememberSaveable { mutableStateOf(false) }
                atlow.chemi.mymada.integrations.ChatScreen(ui.value, model.name, { askForName(true) }) { text ->
                    when {
                        model.name.isBlank() -> askForName(false)
                        text.isBlank() -> emptyMessage = true
                        else -> model.send(text)
                    }
                }
                if (emptyMessage) atlow.chemi.mymada.ui.AppAlertDialog(onDismissRequest = { emptyMessage = false },
                    title = getString(R.string.err),
                    text = { androidx.compose.material3.Text(getString(R.string.emailMsgNone)) },
                    confirmButton = { androidx.compose.material3.TextButton(onClick = { emptyMessage = false }) { androidx.compose.material3.Text(getString(R.string.ok)) } })
                if (ui.value.error) atlow.chemi.mymada.ui.AppAlertDialog(onDismissRequest = {},
                    text = { androidx.compose.material3.Text(getString(R.string.emailBad)) }, confirmButton = {
                        androidx.compose.material3.TextButton(onClick = { model.dismissError(); model.connect() }) { androidx.compose.material3.Text(getString(R.string.ok)) }
                    })
            }
        }
        model.state.observe(this) { state ->
            ui.value = state
        }
        if (savedInstanceState == null) {
            ChatDialog().show(supportFragmentManager, "chat-disclaimer")
            if (model.name.isBlank()) askForName(false)
        }
        model.connect()
    }
    fun askForName(cancelable: Boolean) {
        if (supportFragmentManager.findFragmentByTag("chat-name") != null) return
        ChatDialog().apply { arguments = Bundle().apply { putBoolean("name", true); putBoolean("cancelable", cancelable) } }
            .show(supportFragmentManager, "chat-name")
    }
    class ChatDialog : DialogFragment() {
        private var submitted: String? = null
        private var draft by mutableStateOf("")
        private var invalid by mutableStateOf(false)
        private var state by mutableStateOf(ChatModel.State())
        private lateinit var model: ChatModel
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            submitted = savedInstanceState?.getString("submitted")
            isCancelable = arguments?.getBoolean("cancelable") == true
            setStyle(STYLE_NORMAL, R.style.AlertDialogStyle)
            model = ViewModelProvider(requireActivity())[ChatModel::class.java]
            draft = savedInstanceState?.getString("draft") ?: model.name
            model.state.observe(this) {
                state = it
                if (!it.busy && !it.error && submitted != null && model.name == submitted) dismiss()
            }
        }
        override fun onCreateView(inflater: android.view.LayoutInflater, container: android.view.ViewGroup?, savedInstanceState: Bundle?): View =
            fragmentContent {
                atlow.chemi.mymada.integrations.IntegrationTheme {
                    atlow.chemi.mymada.integrations.ChatDialogScreen(arguments?.getBoolean("name") == true,
                        draft, { draft = it }, invalid, state.ready && !state.busy) {
                        if (arguments?.getBoolean("name") != true) {
                            if (model.name.isBlank()) (requireActivity() as contactChatActivity).askForName(false)
                            dismiss()
                        } else {
                            val name = ChatContract.displayName(draft)
                            invalid = name == null
                            if (name != null && state.ready && !state.busy) { submitted = name; model.changeName(name) }
                        }
                    }
                }
            }
        override fun onSaveInstanceState(out: Bundle) {
            out.putString("submitted", submitted)
            out.putString("draft", draft)
            super.onSaveInstanceState(out)
        }
    }
}
