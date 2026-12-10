package atlow.chemi.mymada.integrations

import androidx.compose.runtime.Composable
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import atlow.chemi.mymada.R
import atlow.chemi.mymada.ui.AppAlertDialog

/** Caller-owned saved error state; only confirmation dismisses the error. */
@Composable
internal fun IntegrationErrorDialog(message: String, onConfirm: () -> Unit) {
    AppAlertDialog(onDismissRequest = {}, title = stringResource(R.string.err),
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        text = { Text(message, Modifier.testTag("integration-error-message")) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("integration-error-confirm")) {
                Text(stringResource(R.string.ok))
            }
        })
}
