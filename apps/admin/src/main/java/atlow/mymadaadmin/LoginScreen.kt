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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign

@Composable
internal fun LoginScreen(session: AdminSession, login: () -> Unit) {
    val busy = session.state == LoginState.Checking || session.state == LoginState.SigningOut
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Spacer(Modifier.height(32.dp))
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
                Icon(painterResource(R.drawable.admin_codes), null, Modifier.padding(18.dp).size(32.dp))
            }
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
            val message = when (session.state) {
                LoginState.Checking -> R.string.login_checking
                LoginState.Denied -> R.string.login_denied
                LoginState.Unavailable -> R.string.login_unavailable
                LoginState.SigningOut, LoginState.CleanupFailed -> R.string.logout_cleanup
                else -> R.string.login_required
            }
            Text(stringResource(message), modifier = Modifier.testTag("login-status"),
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            if (busy) CircularProgressIndicator()
            else if (session.state != LoginState.SignedOut) {
                TextButton(onClick = session::refresh, modifier = Modifier.testTag("login-retry")) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
        if (!busy) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (session.uid == null) {
                dev.mymada.ui.AppPrimaryButton(stringResource(R.string.login_google), login, Modifier.padding(16.dp).testTag("google-login"))
            } else {
                TextButton(onClick = { session.logout() }, modifier = Modifier.testTag("logout")) {
                    Text(stringResource(R.string.logout))
                }
            }
        }
    }
}
