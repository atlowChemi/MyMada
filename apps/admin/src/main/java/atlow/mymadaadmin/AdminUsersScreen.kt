package atlow.mymadaadmin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val permissionLabels = listOf(
    "chat:view" to R.string.permission_chat_view,
    "chat:view_all" to R.string.permission_chat_all,
    "chat:reply" to R.string.permission_chat_reply,
    "chat:delete" to R.string.permission_chat_delete,
    "dispatch:read" to R.string.permission_dispatch,
    "codes:view" to R.string.permission_codes_view,
    "codes:approve" to R.string.permission_codes_approve,
    "admin_permissions:view" to R.string.permission_admin_view,
    "admin_permissions:add" to R.string.permission_admin_add,
    "admin_permissions:delete" to R.string.permission_admin_delete,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdminUsersScreen(store: AdminUsers, modifier: Modifier = Modifier, authorized: Boolean = true) {
    val scroll = rememberLazyListState()
    LaunchedEffect(store, authorized) {
        if (authorized) { store.refresh(); store.selected?.let(store::open) }
    }
    Column(modifier.fillMaxSize().testTag("users-screen").padding(16.dp)) {
        store.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (store.selected == null) {
            val refreshLabel = stringResource(R.string.requests_refresh)
            PullToRefreshBox(isRefreshing = store.refreshing,
                onRefresh = { if (authorized) store.refresh() },
                modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(state = scroll, modifier = Modifier.fillMaxSize().testTag("users-list").semantics {
                    if (authorized) customActions = listOf(CustomAccessibilityAction(refreshLabel) {
                        store.refresh()
                        true
                    })
                }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(store.rows, key = { it.uid }) { user ->
                        Card(Modifier.fillMaxWidth().testTag("user-${user.uid}").clickable(enabled = authorized) { store.open(user.uid) }) {
                            Column(Modifier.padding(16.dp)) {
                                Text(user.name ?: stringResource(R.string.users_unnamed), style = MaterialTheme.typography.titleMedium)
                                Text(user.uid)
                                Text(permissionLabels.filter { it.first in user.permissions }
                                    .joinToStringLocalized())
                            }
                        }
                    }
                    item {
                        if (store.loading && !store.refreshing) CircularProgressIndicator(Modifier.testTag("users-loading"))
                        else if (store.error != null) TextButton(onClick = store::loadMore, enabled = authorized) {
                            Text(stringResource(R.string.users_retry))
                        } else {
                            if (!store.loading && store.rows.isEmpty()) Text(stringResource(R.string.users_empty))
                            LaunchedEffect(store.rows.size, authorized) { if (authorized) store.loadMore() }
                        }
                    }
                }
            }
        } else {
            if (store.editing) LinearProgressIndicator(Modifier.fillMaxWidth())
            val detail = store.detail
            if (detail == null) {
                TextButton(onClick = { store.selected?.let(store::open) }, enabled = authorized && !store.editing) {
                    Text(stringResource(R.string.users_retry))
                }
            } else LazyColumn {
                item {
                    Text(detail.user.name ?: stringResource(R.string.users_unnamed), style = MaterialTheme.typography.titleLarge)
                    Text(detail.user.uid)
                    if (detail.actor == detail.user.uid) Text(stringResource(R.string.users_self))
                }
                items(permissionLabels) { (grant, label) ->
                    Row(Modifier.fillMaxWidth().testTag("grant-$grant")
                        .toggleable(value = grant in store.draft, enabled = authorized && store.canChange(grant),
                            role = Role.Checkbox, onValueChange = { store.toggle(grant) }),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = grant in store.draft, onCheckedChange = null,
                            enabled = authorized && store.canChange(grant))
                        Text(stringResource(label))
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

@Composable
private fun List<Pair<String, Int>>.joinToStringLocalized(): String =
    map { stringResource(it.second) }.joinToString(" · ")
