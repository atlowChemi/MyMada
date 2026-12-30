package atlow.mymadaadmin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
internal fun InvitationSummary(row: AdminInvitation) {
    Text(row.email, style = MaterialTheme.typography.titleMedium)
    UserCategoryBadge(UserFilter.entries.firstOrNull { it.wire == row.status } ?: UserFilter.Pending)
    InvitationExpiry(row)
}

@Composable
internal fun InvitationExpiry(row: AdminInvitation) {
    Text(stringResource(R.string.invites_expires,
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(row.expires))))
}

/** Form/detail within Users; the directory owns filters, paging and list navigation. */
@Composable
internal fun AdminInvitationsScreen(store: AdminInvitations, modifier: Modifier = Modifier, authorized: Boolean = true) {
    BoxWithConstraints(modifier.fillMaxSize().safeDrawingPadding().imePadding()
        .testTag(if (store.composing) "invitation-form" else "invitation-detail")) {
        val compact = store.composing && maxHeight < 240.dp && maxWidth > maxHeight
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = if (compact) 0.dp else 16.dp)) {
        store.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("invitation-error")) }
        store.notice?.let { Text(stringResource(it), modifier = Modifier.testTag("invitation-notice")) }
        if (store.saving || store.detailLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
        // Keep the focused TextField in the same layout node when IME insets
        // change; reparenting it between Row/Column disposes its input session.
        Layout(modifier = Modifier.weight(1f).fillMaxWidth(), content = {
            InvitationContent(store, authorized, Modifier)
            if (store.composing) InvitationSend(store, authorized, Modifier)
        }) { children, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val gap = 16.dp.roundToPx()
            val action = children.getOrNull(1)?.measure(constraints.copy(minWidth = 0, minHeight = 0,
                maxWidth = if (compact) width / 2 else width))
            val contentWidth = if (compact && action != null) (width - action.width - gap).coerceAtLeast(0) else width
            val contentHeight = if (!compact && action != null) (height - action.height - gap).coerceAtLeast(0) else height
            val form = children[0].measure(androidx.compose.ui.unit.Constraints.fixed(contentWidth, contentHeight))
            layout(width, height) {
                form.placeRelative(0, 0)
                action?.placeRelative(width - action.width, height - action.height)
            }
        }
        }
    }
}

@Composable
private fun InvitationContent(store: AdminInvitations, authorized: Boolean, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).testTag("invitation-content")) {
        if (store.composing) {
            Text(stringResource(R.string.invites_new), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.invites_instructions))
            OutlinedTextField(value = store.email, onValueChange = { if (it.length <= 254) store.email = it },
                enabled = authorized && !store.saving, singleLine = true,
                label = { Text(stringResource(R.string.invites_email)) },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Email),
                modifier = Modifier.fillMaxWidth().testTag("invitation-email"))
            adminPermissionLabels.forEach { (grant, label) ->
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
        } else {
            val row = store.detail
            if (row == null && !store.detailLoading) TextButton(
                onClick = { store.selected?.let(store::open) }, enabled = authorized && !store.saving) {
                Text(stringResource(R.string.users_retry))
            }
            row?.let {
                InvitationSummary(row)
                if (row.status == "accepted") Text(stringResource(R.string.users_acceptance_history))
                Text(adminPermissionLabels.filterKeys { it in row.grants }.values.map { stringResource(it) }.joinToString(" · "))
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
}

@Composable
private fun InvitationSend(store: AdminInvitations, authorized: Boolean, modifier: Modifier) {
            val canSend = authorized && store.canInvite && store.valid && !store.saving
            ExtendedFloatingActionButton(
                onClick = { if (canSend) store.send() },
                icon = { Icon(painterResource(R.drawable.ic_invitation_add), contentDescription = null) },
                text = { Text(stringResource(R.string.invites_send)) },
                containerColor = if (canSend) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (canSend) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = modifier.testTag("invitation-send")
                    .semantics { if (!canSend) disabled() })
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
