package atlow.mymadaadmin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.mymada.ui.*
import java.text.DateFormat
import java.util.Date

@Composable
internal fun InvitationExpiry(row: AdminInvitation) {
    Text(stringResource(R.string.invites_expires,
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(row.expires))),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Form/detail within Users; the directory owns filters, paging and list navigation. */
@Composable
internal fun AdminInvitationsScreen(store: AdminInvitations, modifier: Modifier = Modifier, authorized: Boolean = true) {
    BoxWithConstraints(modifier.fillMaxSize().safeDrawingPadding().imePadding()
        .testTag(if (store.composing) "invitation-form" else "invitation-detail")) {
        val compact = store.composing && maxHeight < 240.dp && maxWidth > maxHeight
        Column(Modifier.fillMaxSize().padding(vertical = if (compact) 0.dp else 12.dp)) {
        store.error?.let { AppStatus(stringResource(it), Modifier.testTag("invitation-error"), isError = true) }
        store.notice?.let { AppStatus(stringResource(it), Modifier.testTag("invitation-notice")) }
        if (store.saving || store.detailLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
        // Keep the focused TextField in the same layout node when IME insets
        // change; reparenting it between Row/Column disposes its input session.
        Layout(modifier = Modifier.weight(1f).fillMaxWidth(), content = {
            InvitationContent(store, authorized, Modifier)
            if (store.composing) Column {
                if (!compact) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Box(Modifier.padding(horizontal = 16.dp).padding(top = if (compact) 0.dp else 10.dp)) {
                    InvitationSend(store, authorized)
                }
            }
        }) { children, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val action = children.getOrNull(1)?.measure(constraints.copy(minWidth = 0, minHeight = 0,
                maxWidth = if (compact) width / 2 else width))
            val contentWidth = if (compact && action != null) width - action.width else width
            val contentHeight = if (!compact && action != null) height - action.height else height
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
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).testTag("invitation-content"),
        verticalArrangement = Arrangement.spacedBy(if (store.composing) 0.dp else 8.dp)) {
        if (store.composing) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                Text(stringResource(R.string.invites_instructions), Modifier.fillMaxWidth().padding(14.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(14.dp))
            AppTextField(value = store.email, onValueChange = { if (it.length <= 254) store.email = it },
                enabled = authorized && !store.saving, singleLine = true,
                label = stringResource(R.string.invites_email),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Email),
                modifier = Modifier.fillMaxWidth().testTag("invitation-email"))
            permissionGroups.forEach { (heading, permissions) ->
                PermissionHeading(heading)
                permissions.forEachIndexed { index, (grant, label) ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val reason = when {
                        !authorized -> R.string.login_checking
                        store.canToggle(grant) -> null
                        store.saving -> R.string.users_saving
                        !store.canInvite -> R.string.invites_need_permission
                        grant !in store.grants -> R.string.users_need_possession
                        grant in store.draft -> R.string.users_remove_dependents
                        else -> R.string.users_add_prerequisite
                    }
                    PermissionRow(grant, label, checked = grant in store.draft, reason = reason,
                        modifier = Modifier.testTag("invite-grant-$grant")) { store.toggle(grant) }
                }
            }
        } else {
            val row = store.detail
            if (row == null && !store.detailLoading) TextButton(
                onClick = { store.selected?.let(store::open) }, enabled = authorized && !store.saving) {
                Text(stringResource(R.string.users_retry))
            }
            if (row != null) InvitationDetails(store, row, authorized = authorized)
        }
    }
}

@Composable
private fun InvitationDetails(store: AdminInvitations, row: AdminInvitation, authorized: Boolean) {
    val actionable = row.status in setOf("pending", "expired")
    AccessIdentity(stringResource(R.string.users_invitation), displayEmail(row.email))
    AccessCard {
        UserFilter.entries.firstOrNull { it.wire == row.status }?.let { UserCategoryBadge(it) }
        InvitationExpiry(row)
        if (row.status == "accepted") Text(stringResource(R.string.users_acceptance_history))
        if (actionable) Text(stringResource(when {
            row.deliveryError -> R.string.invites_delivery_error
            row.sent -> R.string.invites_sent
            else -> R.string.invites_queued
        }))
    }
    PermissionHeading(R.string.invites_permissions)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        adminPermissionLabels.forEach { (key, label) -> if (key in row.grants) AppBadge(stringResource(label)) }
    }
    if (!actionable) return
    var confirm by remember(row, store.grants, store.actor, authorized) { mutableStateOf<Int?>(null) }
    val resend = authorized && store.canResend(row)
    val revoke = authorized && !store.saving && store.canDelete
    val blocked = when {
        !store.canInvite -> R.string.invites_need_permission
        row.inviter != store.actor -> R.string.invites_resend_owner
        row.resends >= 3 -> R.string.invites_limit
        !store.grants.containsAll(row.grants) -> R.string.users_need_possession
        else -> null
    }
    blocked?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.onSurfaceVariant) }
    AppPrimaryButton(stringResource(R.string.invites_resend), { confirm = R.string.invites_resend },
        Modifier.testTag("invite-resend-${row.id}"), enabled = resend)
    TextButton(onClick = { confirm = R.string.invites_revoke }, enabled = revoke,
        modifier = Modifier.fillMaxWidth().testTag("invite-revoke-${row.id}")) {
        Text(stringResource(R.string.invites_revoke), fontWeight = FontWeight.Bold)
    }
    confirm?.let { action ->
        val replacing = action == R.string.invites_resend
        if (if (replacing) resend else revoke) InvitationConfirmation(action,
            stringResource(R.string.invites_replace_link, displayEmail(row.email)), dismiss = { confirm = null }) {
            confirm = null
            if (replacing) store.resend(row) else store.revoke(row)
        }
    }
}

@Composable
private fun InvitationConfirmation(action: Int, message: String, dismiss: () -> Unit, confirm: () -> Unit) {
    val label = stringResource(action)
    AppConfirmation(label, message, label, stringResource(R.string.requests_cancel), confirm, dismiss,
        confirmModifier = Modifier.testTag("invitation-confirm"), dismissModifier = Modifier.testTag("invitation-dismiss"))
}

@Composable
private fun InvitationSend(store: AdminInvitations, authorized: Boolean) {
    val enabled = authorized && store.canInvite && store.valid && !store.saving
    var confirm by remember(store.email, store.draft, enabled) { mutableStateOf(false) }
    AppPrimaryButton(stringResource(R.string.invites_send), { confirm = true },
        Modifier.testTag("invitation-send"), enabled = enabled)
    if (confirm && enabled) InvitationConfirmation(R.string.invites_send,
        "${displayEmail(store.email.trim())}\n${permissionNames(store.draft)}", dismiss = { confirm = false }) {
        confirm = false
        store.send()
    }
}

@Composable
internal fun InvitationAcceptanceScreen(session: AdminSession, login: () -> Unit) {
    BackHandler { session.dismissInvitation() }
    val email = session.invitationEmail?.let { displayEmail(it) }
    val busy = session.acceptingInvitation || session.state in listOf(LoginState.Checking, LoginState.Rechecking, LoginState.SigningOut)
    var confirm by remember(session.invitation, session.uid, email, busy) { mutableStateOf(false) }
    Scaffold(topBar = {
        AppTopBar(stringResource(R.string.invites_accept_title), navigationIcon = {
            AppBackButton(stringResource(R.string.invites_cancel), onBack = session::dismissInvitation)
        })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().testTag("invitation-acceptance")
            .verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AppEmptyState(R.drawable.ic_invitation_add, stringResource(R.string.users_invitation),
                stringResource(R.string.invites_accept_instructions))
            email?.let { AccessCard { Text(it, fontWeight = FontWeight.Bold) } }
            session.invitationError?.let {
                AppStatus(stringResource(it), Modifier.testTag("invitation-accept-error"), isError = true)
            }
            Spacer(Modifier.weight(1f))
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (session.state == LoginState.CleanupFailed) {
                Text(stringResource(R.string.logout_cleanup))
                AppPrimaryButton(stringResource(R.string.retry), session::refresh)
            } else if (session.uid == null) {
                if (session.state == LoginState.Unavailable) Text(stringResource(R.string.login_unavailable))
                AppPrimaryButton(stringResource(R.string.login_google), login, Modifier.testTag("invitation-login"))
            } else {
                AppPrimaryButton(stringResource(R.string.invites_accept), { confirm = true }, Modifier.testTag("invitation-accept"))
                TextButton(onClick = { session.logout(preserveInvitation = true) },
                    modifier = Modifier.fillMaxWidth().testTag("invitation-switch")) {
                    Text(stringResource(R.string.invites_switch), fontWeight = FontWeight.Bold)
                }
                if (confirm) InvitationConfirmation(R.string.invites_accept,
                    listOfNotNull(email, stringResource(R.string.invites_accept_confirm)).joinToString("\n"),
                    dismiss = { confirm = false }) {
                    confirm = false
                    session.acceptInvitation()
                }
            }
        }
    }
}
