package atlow.mymadaadmin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
internal fun AdminInvitationsScreen(store: AdminInvitations, modifier: Modifier = Modifier, authorized: Boolean = true) {
    LaunchedEffect(store, authorized) { if (authorized) store.start() }
    Column(modifier.fillMaxSize().imePadding().padding(16.dp).testTag("invitations-screen")) {
        Text(stringResource(R.string.invites_title), style = MaterialTheme.typography.titleLarge)
        store.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        store.notice?.let { Text(stringResource(it), modifier = Modifier.testTag("invitation-notice")) }
        if (store.loading || store.saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (store.composing) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.invites_instructions))
                OutlinedTextField(value = store.email, onValueChange = { if (it.length <= 254) store.email = it },
                    enabled = authorized && !store.saving, singleLine = true,
                    label = { Text(stringResource(R.string.invites_email)) },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth().testTag("invitation-email"))
                permissionLabels.filter { it.first != "chat:view" }.forEach { (grant, label) ->
                    val enabled = authorized && store.canToggle(grant)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("invite-grant-$grant")
                        .toggleable(grant in store.draft, enabled = enabled, role = Role.Checkbox,
                            onValueChange = { store.toggle(grant) }),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Checkbox(grant in store.draft, onCheckedChange = null, enabled = enabled)
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(stringResource(label), color = if (enabled) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!enabled) Text(stringResource(when {
                                !authorized -> R.string.login_checking
                                store.saving -> R.string.users_saving
                                !store.canInvite -> R.string.invites_need_permission
                                grant !in store.grants -> R.string.users_need_possession
                                grant in store.draft -> R.string.users_remove_dependents
                                else -> R.string.users_add_prerequisite
                            }), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Button(onClick = store::send, enabled = authorized && store.canInvite && store.valid && !store.saving,
                    modifier = Modifier.testTag("invitation-send")) { Text(stringResource(R.string.invites_send)) }
            }
        } else {
            TextButton(onClick = store::refresh, enabled = authorized && !store.loading && !store.saving,
                modifier = Modifier.testTag("invitation-refresh")) { Text(stringResource(R.string.requests_refresh)) }
            if (!store.loading && !store.canInvite) Text(stringResource(R.string.invites_need_permission))
            Box(Modifier.weight(1f).fillMaxWidth()) {
            var actionHeight by remember { mutableIntStateOf(0) }
            val bottomSpace = with(LocalDensity.current) { actionHeight.toDp() } + 16.dp
            LazyColumn(Modifier.fillMaxSize().testTag("invitations-list"),
                contentPadding = PaddingValues(bottom = bottomSpace),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(store.rows, key = { it.id }) { row ->
                    Card(Modifier.fillMaxWidth().testTag("invitation-${row.id}")) {
                        Column(Modifier.padding(16.dp)) {
                            Text(row.email, style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(when (row.status) {
                                "accepted" -> R.string.invites_accepted
                                "revoked" -> R.string.invites_revoked
                                "expired" -> R.string.invites_expired
                                else -> R.string.invites_pending
                            }))
                            Text(stringResource(R.string.invites_expires,
                                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(row.expires))))
                            Text(permissionLabels.filter { it.first in row.grants }.map { stringResource(it.second) }.joinToString(" · "))
                            if (row.status in setOf("pending", "expired")) {
                                Text(stringResource(when {
                                    row.deliveryError -> R.string.invites_delivery_error
                                    row.sent -> R.string.invites_sent
                                    else -> R.string.invites_queued
                                }))
                                TextButton(onClick = { store.resend(row) }, enabled = authorized && !store.saving &&
                                    store.canInvite && row.inviter == store.actor && row.resends < 3 && row.grants.all { it in store.grants },
                                    modifier = Modifier.testTag("invite-resend-${row.id}")) { Text(stringResource(R.string.invites_resend)) }
                                if (row.inviter != store.actor) Text(stringResource(R.string.invites_resend_owner),
                                    style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { store.revoke(row) }, enabled = authorized && !store.saving && store.canDelete,
                                    modifier = Modifier.testTag("invite-revoke-${row.id}")) { Text(stringResource(R.string.invites_revoke)) }
                            }
                        }
                    }
                }
                item {
                    if (!store.loading && store.rows.isEmpty()) Text(stringResource(R.string.invites_empty))
                    if (store.error == null) LaunchedEffect(store.rows.size, authorized) {
                        if (authorized) store.loadMore()
                    }
                }
            }
            val canCreate = authorized && store.canInvite && !store.saving
            ExtendedFloatingActionButton(
                onClick = { if (canCreate) store.composing = true },
                icon = { Icon(painterResource(R.drawable.ic_invitation_add), contentDescription = null) },
                text = { Text(stringResource(R.string.invites_new)) },
                containerColor = if (canCreate) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (canCreate) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.BottomEnd).onSizeChanged { actionHeight = it.height }
                    .testTag("invitation-new").semantics { if (!canCreate) disabled() })
            }
        }
    }
}

@Composable
internal fun InvitationAcceptanceScreen(session: AdminSession, login: () -> Unit) {
    BackHandler { session.dismissInvitation() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp)
        .testTag("invitation-acceptance"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(R.string.invites_accept_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.invites_accept_instructions))
        session.invitationError?.let {
            Text(stringResource(it), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("invitation-accept-error"))
        }
        val busy = session.acceptingInvitation || session.state in listOf(LoginState.Checking, LoginState.Rechecking, LoginState.SigningOut)
        if (busy) CircularProgressIndicator()
        else if (session.state == LoginState.CleanupFailed) {
            Text(stringResource(R.string.logout_cleanup))
            TextButton(onClick = session::refresh) { Text(stringResource(R.string.retry)) }
        } else if (session.uid == null) {
            if (session.state == LoginState.Unavailable) Text(stringResource(R.string.login_unavailable))
            Button(onClick = login, modifier = Modifier.testTag("invitation-login")) { Text(stringResource(R.string.login_google)) }
        } else {
            Button(onClick = session::acceptInvitation, modifier = Modifier.testTag("invitation-accept")) {
                Text(stringResource(R.string.invites_accept))
            }
            TextButton(onClick = { session.logout(preserveInvitation = true) }, modifier = Modifier.testTag("invitation-switch")) {
                Text(stringResource(R.string.invites_switch))
            }
        }
        TextButton(onClick = session::dismissInvitation) { Text(stringResource(R.string.invites_cancel)) }
    }
}
