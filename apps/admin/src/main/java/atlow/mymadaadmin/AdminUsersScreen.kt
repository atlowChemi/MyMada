package atlow.mymadaadmin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape

internal val permissionLabels = listOf(
    "chat:view" to R.string.permission_chat_view,
    "chat:view_all" to R.string.permission_chat_all,
    "chat:reply" to R.string.permission_chat_reply,
    "chat:delete" to R.string.permission_chat_delete,
    "codes:view" to R.string.permission_codes_view,
    "codes:approve" to R.string.permission_codes_approve,
    "admin_permissions:view" to R.string.permission_admin_view,
    "admin_permissions:add" to R.string.permission_admin_add,
    "admin_permissions:delete" to R.string.permission_admin_delete,
    "admin_permissions:invite" to R.string.permission_admin_invite,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdminUsersScreen(store: AdminUsers, modifier: Modifier = Modifier, authorized: Boolean = true,
    currentUid: String? = null, invitations: AdminInvitations? = null) {
    val scroll = store.listState
    LaunchedEffect(store, authorized) {
        if (authorized) store.start()
    }
    LaunchedEffect(store.expiryDelay, authorized) {
        if (authorized) store.expiryDelay?.let {
            kotlinx.coroutines.delay((it - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
            store.refresh()
        }
    }
    Column(modifier.fillMaxSize().safeDrawingPadding().imePadding().testTag("users-screen").padding(16.dp)) {
        store.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (store.selected == null) {
            Row(Modifier.fillMaxWidth().horizontalScroll(store.filterScroll),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UserFilter.entries.forEach { filter ->
                    FilterChip(selected = store.filter == filter, onClick = { store.selectFilter(filter) },
                        enabled = authorized, label = { Text(stringResource(filter.label)) },
                        modifier = Modifier.testTag("users-filter-${filter.wire}"))
                }
            }
            invitations?.notice?.let { Text(stringResource(it), Modifier.testTag("invitation-notice")) }
            if (!store.loading && invitations != null && !invitations.canInvite)
                Text(stringResource(R.string.invites_need_permission))
            var actionHeight by remember { mutableIntStateOf(0) }
            val bottomSpace = if (invitations == null) 0.dp
                else with(LocalDensity.current) { actionHeight.toDp() } + 16.dp
            val refreshLabel = stringResource(R.string.requests_refresh)
            PullToRefreshBox(isRefreshing = store.refreshing,
                onRefresh = { if (authorized) store.refresh() },
                modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(state = scroll, modifier = Modifier.fillMaxSize().testTag("users-list").semantics {
                    if (authorized) customActions = listOf(CustomAccessibilityAction(refreshLabel) {
                        store.refresh()
                        true
                    })
                }, contentPadding = PaddingValues(bottom = bottomSpace),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(store.entries, key = { it.key }) { entry ->
                        Card(Modifier.fillMaxWidth().testTag(entry.tag).clickable(enabled = authorized) {
                            entry.user?.let { store.open(it.uid) }
                            entry.invitation?.let { invitations?.open(it.id) }
                        }) {
                            Column(Modifier.padding(16.dp)) {
                                entry.user?.let {
                                    AdminUserIdentity(it, currentUid, MaterialTheme.typography.titleMedium)
                                    UserCategoryBadge(UserFilter.Users)
                                }
                                entry.invitation?.let { InvitationSummary(it) }
                            }
                        }
                    }
                    item {
                        if (store.loading && !store.refreshing) CircularProgressIndicator(Modifier.testTag("users-loading"))
                        else if (store.error != null) TextButton(onClick = store::loadMore, enabled = authorized) {
                            Text(stringResource(R.string.users_retry))
                        } else {
                            if (!store.loading && store.entries.isEmpty()) Text(stringResource(R.string.users_empty))
                            LaunchedEffect(store.entries.size, authorized) { if (authorized) store.loadMore() }
                        }
                    }
                }
                invitations?.let {
                    val canInvite = authorized && it.canInvite && !it.saving
                    ExtendedFloatingActionButton(
                        onClick = { if (canInvite) it.compose() },
                        icon = { Icon(painterResource(R.drawable.ic_invitation_add), contentDescription = null) },
                        text = { Text(stringResource(R.string.invites_new)) },
                        containerColor = if (canInvite) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = if (canInvite) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.BottomEnd).onSizeChanged { actionHeight = it.height }
                            .testTag("invitation-new").semantics { if (!canInvite) disabled() })
                }
            }
        } else {
            if (store.editing) LinearProgressIndicator(Modifier.fillMaxWidth())
            val detail = store.detail
            if (detail == null) {
                TextButton(onClick = { store.selected?.let(store::open) }, enabled = authorized && !store.editing) {
                    Text(stringResource(R.string.users_retry))
                }
            } else LazyColumn(Modifier.testTag("user-detail")) {
                item {
                    AdminUserIdentity(detail.user, currentUid, MaterialTheme.typography.titleLarge)
                    if (detail.actor == detail.user.uid) Text(stringResource(R.string.users_self))
                }
                if (detail.actor == detail.user.uid) item {
                    OutlinedTextField(value = store.nameDraft,
                        onValueChange = { if (it.length <= 200) store.nameDraft = it },
                        label = { Text(stringResource(R.string.users_name)) }, singleLine = true,
                        enabled = authorized && !store.editing, modifier = Modifier.fillMaxWidth().testTag("users-name"))
                    Button(onClick = store::rename, modifier = Modifier.testTag("users-rename"),
                        enabled = authorized && !store.editing && store.nameDraft.trim().isNotEmpty() &&
                            store.nameDraft.trim() != detail.user.name) { Text(stringResource(R.string.users_save_name)) }
                }
                items(permissionLabels) { (grant, label) ->
                    val reason = if (!authorized) R.string.login_checking else store.disabledReason(grant)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("grant-$grant")
                        .toggleable(value = grant in store.draft, enabled = authorized && store.canChange(grant),
                            role = Role.Checkbox, onValueChange = { store.toggle(grant) }),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Checkbox(checked = grant in store.draft, onCheckedChange = null,
                            enabled = authorized && store.canChange(grant), modifier = Modifier.testTag("grant-check-$grant"))
                        Column(Modifier.weight(1f).padding(vertical = 8.dp).testTag("grant-text-$grant")) {
                            Text(stringResource(label), color = if (reason == null) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontStyle = if (reason == null) androidx.compose.ui.text.font.FontStyle.Normal
                                    else androidx.compose.ui.text.font.FontStyle.Italic)
                            reason?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
                item {
                    if (!store.valid) Text(stringResource(R.string.users_prerequisites), color = MaterialTheme.colorScheme.error)
                    Button(onClick = store::save, modifier = Modifier.testTag("users-save"), enabled = authorized && !store.editing && store.valid &&
                        store.draft != detail.user.permissions && detail.actor != detail.user.uid) {
                        Text(stringResource(R.string.users_save))
                    }
                }
            }
        }
    }
}

internal fun userCategoryColors(filter: UserFilter): Pair<Color, Color> = when (filter) {
    UserFilter.Users -> Color(0xFFDBEAFE) to Color(0xFF1E3A8A)
    UserFilter.Pending -> Color(0xFFFEF3C7) to Color(0xFF78350F)
    UserFilter.Accepted -> Color(0xFFDCFCE7) to Color(0xFF14532D)
    UserFilter.Revoked -> Color(0xFFFEE2E2) to Color(0xFF7F1D1D)
    else -> Color(0xFFF3F4F6) to Color(0xFF374151)
}

@Composable
internal fun UserCategoryBadge(filter: UserFilter) {
    val (background, foreground) = userCategoryColors(filter)
    Surface(color = background, contentColor = foreground, shape = RoundedCornerShape(50),
        modifier = Modifier.padding(vertical = 4.dp).testTag("user-category-${filter.wire}")) {
        Text(stringResource(filter.label), Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun AdminUserIdentity(user: AdminUser, currentUid: String?, nameStyle: androidx.compose.ui.text.TextStyle) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(user.name ?: stringResource(R.string.users_unnamed), style = nameStyle, modifier = Modifier.weight(1f))
        if (user.uid == currentUid) Surface(shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.testTag("user-badge-${user.uid}")) {
            Text(stringResource(R.string.users_you), style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp).testTag("user-self-${user.uid}"))
        }
    }
    Text(user.email?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.users_email, it) }
        ?: stringResource(R.string.users_no_email), modifier = Modifier.testTag("user-email-${user.uid}"))
    Text(user.uid, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("user-id-${user.uid}"))
}
