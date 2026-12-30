package atlow.chemi.mymada

import android.app.Application
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import atlow.chemi.mymada.integrations.ActivationContract
import atlow.chemi.mymada.integrations.ActivationRequestScreen
import atlow.chemi.mymada.integrations.FirebaseActivationBackend
import atlow.chemi.mymada.ui.AppAlertDialog
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import java.util.UUID

internal class DebugRequestModel(app: Application) : AndroidViewModel(app) {
    var busy by mutableStateOf(false)
    var message by mutableIntStateOf(0)
    private var pending: List<String>? = null
    private var id = ""
    private var login: Task<com.google.firebase.auth.AuthResult>? = null

    fun send(fields: List<String>, submit: (Map<String, Any>) -> Task<String> = ::submitRequest) {
        if (busy) return
        if (fields != pending) {
            pending = fields
            id = UUID.randomUUID().toString()
            login = null
        }
        val payload = ActivationContract.request(id, fields[0], fields[1], fields[2])
        busy = true
        submit(payload).addOnCompleteListener {
            busy = false
            if (it.isSuccessful) pending = null
            message = if (it.isSuccessful) R.string.accessPending else R.string.debugRequestFailed
        }
    }

    private fun submitRequest(payload: Map<String, Any>): Task<String> {
        val app = getApplication<Application>()
        val session = login?.takeIf { it.isSuccessful } ?: Tasks.call(com.google.android.gms.tasks.TaskExecutors.MAIN_THREAD) {
            val name = "debug-requests"
            val secondary = FirebaseApp.getApps(app).firstOrNull { it.name == name }
                ?: FirebaseApp.initializeApp(app, FirebaseApp.getInstance().options, name)
            FirebaseAuth.getInstance(secondary)
        }.onSuccessTask { auth ->
            auth.signOut()
            auth.signInAnonymously()
        }
        login = session
        return session.onSuccessTask { result ->
            val user = requireNotNull(result.user)
            FirebaseActivationBackend(app, credentials = { refresh ->
                user.getIdToken(refresh).onSuccessTask { Tasks.forResult(requireNotNull(it.token)) }
            }).request(payload)
        }
    }
}

@Composable
internal fun DebugRequestAction(activity: codeRequest) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(stringResource(R.string.debugRequest)) }
    if (!open) return
    val model = remember { ViewModelProvider(activity)[DebugRequestModel::class.java] }
    var fields by rememberSaveable { mutableStateOf<List<String>?>(null) }
    Dialog(onDismissRequest = { if (!model.busy) open = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface {
            androidx.compose.foundation.layout.Column {
                TextButton(enabled = !model.busy, onClick = { open = false }) {
                    Text(stringResource(R.string.ret))
                }
                Text(stringResource(R.string.debugRequest))
                ActivationRequestScreen(model.busy) { email, name, reason -> fields = listOf(email, name, reason) }
            }
        }
        fields?.let { input ->
            AppAlertDialog(onDismissRequest = { fields = null }, text = {
                Text(stringResource(R.string.debugRequestConfirm, BuildConfig.BACKEND_URL, input[0]))
            }, dismissButton = {
                TextButton(onClick = { fields = null }) { Text(stringResource(R.string.ret)) }
            }, confirmButton = {
                TextButton(onClick = { fields = null; model.send(input) }) { Text(stringResource(R.string.send)) }
            })
        }
        if (model.message != 0) AppAlertDialog(onDismissRequest = { model.message = 0 },
            text = { Text(stringResource(model.message)) }, confirmButton = {
                TextButton(onClick = { model.message = 0 }) { Text(stringResource(R.string.ok)) }
            })
    }
}
