package atlow.mymadaadmin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun LoginScreen(session: AdminSession, login: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(24.dp))
        val message = when (session.state) {
            LoginState.Checking -> R.string.login_checking
            LoginState.Denied -> R.string.login_denied
            LoginState.Unavailable -> R.string.login_unavailable
            LoginState.SigningOut, LoginState.CleanupFailed -> R.string.logout_cleanup
            else -> R.string.login_required
        }
        Text(stringResource(message), modifier = Modifier.testTag("login-status"))
        if (session.state == LoginState.Checking || session.state == LoginState.SigningOut) {
            CircularProgressIndicator()
        } else {
            if (session.state != LoginState.SignedOut) {
                TextButton(onClick = session::refresh, modifier = Modifier.testTag("login-retry")) {
                    Text(stringResource(R.string.retry))
                }
            }
            if (session.uid == null) {
                Button(onClick = login, modifier = Modifier.testTag("google-login")) {
                    Text(stringResource(R.string.login_google))
                }
            } else {
                TextButton(onClick = { session.logout() }, modifier = Modifier.testTag("logout")) {
                    Text(stringResource(R.string.logout))
                }
            }
        }
    }
}
