package atlow.mymadaadmin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.mymada.ui.*

internal val permissionGroups = adminPermissionLabels.entries.groupBy { (grant, _) ->
    when (grant.substringBefore(':')) {
        "alert" -> R.string.users_alerts
        "chat" -> R.string.nav_chats
        "codes" -> R.string.home_codes
        "dictionary", "vitals" -> R.string.home_medical
        else -> R.string.home_access
    }
}

@Composable
internal fun AdminUsersScreen(store: AdminUsers, modifier: Modifier = Modifier, authorized: Boolean = true,
    currentUid: String? = null, invitations: AdminInvitations? = null) {
    LaunchedEffect(store, authorized) { if (authorized) store.start() }
    LaunchedEffect(store.expiryDelay, authorized) {
        if (authorized) store.expiryDelay?.let {
            kotlinx.coroutines.delay((it - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
            store.refresh()
        }
    }
    Column(modifier.fillMaxSize().safeDrawingPadding().imePadding().testTag("users-screen").padding(12.dp)) {
        store.error?.let { AppStatus(stringResource(it), isError = true) }
        if (store.selected != null) {
            PermissionEditor(store, authorized = authorized)
            return@Column
        }
        AppFilters(store.filterScroll) {
            UserFilter.entries.forEach { filter ->
                AppFilterChip(stringResource(filter.label), selected = store.filter == filter, enabled = authorized,
                    modifier = Modifier.testTag("users-filter-${filter.wire}"), onClick = { store.selectFilter(filter) })
            }
        }
        invitations?.notice?.let { Text(stringResource(it), Modifier.testTag("invitation-notice")) }
        if (!store.loading && invitations != null && !invitations.canInvite)
            Text(stringResource(R.string.invites_need_permission))
        if (store.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
        var actionHeight by remember { mutableIntStateOf(0) }
        val bottomSpace = if (invitations == null) 0.dp else with(LocalDensity.current) { actionHeight.toDp() } + 16.dp
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AppRefreshList(refreshing = store.refreshing, refreshLabel = stringResource(R.string.requests_refresh),
                onRefresh = if (authorized) store::refresh else null, state = store.listState,
                errorMessage = updateError(store.error), listModifier = Modifier.testTag("users-list"),
                contentPadding = PaddingValues(top = 6.dp, bottom = bottomSpace)) {
                items(store.entries, key = { it.key }) { entry ->
                    val user = entry.user
                    val invite = entry.invitation
                    val category = if (user != null) UserFilter.Users else
                        UserFilter.entries.firstOrNull { it.wire == invite?.status }
                    AppDirectoryCard(
                        title = user?.displayName() ?: stringResource(R.string.users_invitation),
                        subtitle = user?.contact() ?: displayEmail(requireNotNull(invite).email),
                        onClick = {
                            if (user != null) store.open(user.uid)
                            else invitations?.open(requireNotNull(invite).id)
                        }, modifier = Modifier.testTag(entry.tag), enabled = authorized && (user != null || invitations != null),
                        icon = if (invite != null) R.drawable.ic_invitation_add else null,
                    ) {
                        if (user != null) {
                            UserId(user)
                            if (user.uid == currentUid) Box(Modifier.testTag("user-badge-${user.uid}")) {
                                AppBadge(stringResource(R.string.users_you), Modifier.testTag("user-self-${user.uid}"), BadgeTone.Success)
                            }
                        }
                        category?.let { UserCategoryBadge(it) }
                        invite?.let { InvitationExpiry(it) }
                    }
                }
                item {
                    if (store.loading && !store.refreshing) CircularProgressIndicator(Modifier.testTag("users-loading"))
                    else if (store.error != null) TextButton(onClick = store::loadMore, enabled = authorized) {
                        Text(stringResource(R.string.users_retry))
                    } else {
                        if (!store.loading && store.entries.isEmpty()) AppEmptyState(R.drawable.admin_users,
                            stringResource(if (store.filter == UserFilter.All) R.string.users_empty else R.string.users_no_matches),
                            stringResource(R.string.chat_try_filter))
                        LaunchedEffect(store.entries.size, authorized) { if (authorized) store.loadMore() }
                    }
                }
            }
            invitations?.let {
                AppPrimaryButton(stringResource(R.string.invites_new), it::compose,
                    Modifier.align(Alignment.BottomEnd).onSizeChanged { size -> actionHeight = size.height }
                        .testTag("invitation-new"), enabled = authorized && it.canInvite && !it.saving)
            }
        }
    }
}

@Composable
private fun ColumnScope.PermissionEditor(store: AdminUsers, authorized: Boolean) {
    if (store.editing) LinearProgressIndicator(Modifier.fillMaxWidth())
    val detail = store.detail
    if (detail == null) {
        if (!store.editing) TextButton(onClick = { store.selected?.let(store::open) }, enabled = authorized) {
            Text(stringResource(R.string.users_retry))
        }
        return
    }
    val user = detail.user
    LazyColumn(Modifier.weight(1f).testTag("user-detail"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            AccessCard {
                Text(user.displayName(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(user.contact(), Modifier.testTag("user-email-${user.uid}"))
                UserId(user)
            }
        }
        permissionGroups.forEach { (heading, permissions) ->
            item { PermissionHeading(heading) }
            if (heading == R.string.nav_chats) item {
                UserPermission(store, "chat:view", R.string.permission_chat_view, authorized = authorized)
            }
            items(permissions, key = { it.key }) { (grant, label) ->
                UserPermission(store, grant, label, authorized = authorized)
            }
        }
    }
    if (!store.valid) AppStatus(stringResource(R.string.users_prerequisites), isError = true)
    val canSave = authorized && !store.editing && store.valid && store.draft != user.permissions && detail.actor != user.uid
    var confirm by remember(detail, store.draft, canSave) { mutableStateOf(false) }
    val save = stringResource(R.string.users_save)
    AppPrimaryButton(save, { confirm = true }, Modifier.padding(top = 8.dp).testTag("users-save"), enabled = canSave)
    if (confirm && canSave) {
        val changes = mutableListOf(user.displayName(), user.contact())
        val added = store.draft - user.permissions
        val removed = user.permissions - store.draft
        if (added.isNotEmpty()) changes += stringResource(R.string.users_adding, permissionNames(added))
        if (removed.isNotEmpty()) changes += stringResource(R.string.users_removing, permissionNames(removed))
        AppConfirmation(save, changes.joinToString("\n"), save, stringResource(R.string.requests_cancel),
            onConfirm = { confirm = false; store.save() }, onDismiss = { confirm = false },
            confirmModifier = Modifier.testTag("users-confirm"))
    }
}

@Composable
internal fun permissionNames(grants: Set<String>) = grants.map { grant ->
    val label = if (grant == "chat:view") R.string.permission_chat_view else adminPermissionLabels[grant]
    label?.let { stringResource(it) } ?: grant
}.joinToString(" · ")

@Composable
private fun UserPermission(store: AdminUsers, grant: String, label: Int, authorized: Boolean) {
    val reason = if (!authorized) R.string.login_checking else store.disabledReason(grant)
    PermissionRow(grant, label, checked = grant in store.draft, reason = reason,
        modifier = Modifier.testTag("grant-$grant")) { store.toggle(grant) }
}

@Composable
internal fun PermissionHeading(heading: Int) {
    Text(stringResource(heading), Modifier.padding(top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
}

@Composable
internal fun PermissionRow(grant: String, label: Int, checked: Boolean, reason: Int?, modifier: Modifier,
    toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceContainer) {
        Row(modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = reason == null,
            role = Role.Checkbox, onValueChange = { toggle() }).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Checkbox(checked, onCheckedChange = null, enabled = reason == null, modifier = Modifier.testTag("grant-check-$grant"))
            Column(Modifier.weight(1f).padding(vertical = 8.dp).testTag("grant-text-$grant")) {
                Text(stringResource(label), color = if (reason == null) colors.onSurface else colors.onSurfaceVariant)
                reason?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
            }
        }
    }
}

@Composable
internal fun UserCategoryBadge(filter: UserFilter) {
    val tone = when (filter) {
        UserFilter.Pending -> BadgeTone.Warning
        UserFilter.Accepted -> BadgeTone.Success
        UserFilter.Revoked -> BadgeTone.Attention
        else -> BadgeTone.Neutral
    }
    AppBadge(stringResource(filter.label), Modifier.testTag("user-category-${filter.wire}"), tone)
}

@Composable
private fun AdminUser.displayName() = name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.users_unnamed)

@Composable
private fun AdminUser.contact() = email?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.users_email, displayEmail(it)) }
    ?: stringResource(R.string.users_no_email)

// Isolate the address from Hebrew labels so numeric local parts stay before the @.
@Composable
internal fun displayEmail(email: String) =
    if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl)
        "\u2066$email\u2069" else email

@Composable
private fun UserId(user: AdminUser) {
    Text(user.uid, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("user-id-${user.uid}"))
}
