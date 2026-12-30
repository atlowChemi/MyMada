package atlow.mymadaadmin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import dev.mymada.ui.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import java.text.DateFormat
import java.util.Date

@Composable
internal fun updateError(error: Int?, rows: List<*>): String? = when (error) {
    null -> null
    R.string.requests_denied -> stringResource(error)
    else -> stringResource(if (rows.isEmpty()) R.string.update_failed_empty else R.string.update_failed)
}

@Composable
private fun ChatSearchField(store: AdminChats, authorized: Boolean) {
    var query by remember(store) { mutableStateOf(store.search) }
    LaunchedEffect(query, authorized) {
        if (authorized && query.trim() != store.search) {
            kotlinx.coroutines.delay(300)
            store.search(query)
        }
    }
    SearchTopBar(query, stringResource(R.string.chat_query),
        fieldColor = MaterialTheme.colorScheme.surfaceContainer,
        onQueryChange = { if (it.length <= 200) query = it },
        onClose = store::closeSearch, enabled = authorized, onSubmit = store::search)
}

@Composable
internal fun AdminChatScaffold(store: AdminChats, authorized: Boolean, back: () -> Unit,
    select: (AdminDestination?) -> Unit) {
    Scaffold(topBar = { ChatTopBar(store, authorized, back) }, bottomBar = {
        if (store.conversation == null && !store.searchOpen) AdminTabs(AdminDestination.ChatAdmin, select)
    }) { padding ->
        AdminChatsScreen(store, Modifier.padding(padding).consumeWindowInsets(padding), authorized)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatTopBar(store: AdminChats, authorized: Boolean, back: () -> Unit) {
    val thread = store.conversation
    val searching = thread == null && store.searchOpen
    val colors = MaterialTheme.colorScheme
    AppTopBar(
        title = if (thread == null) stringResource(R.string.nav_chats) else thread.displayName(),
        search = if (searching) ({ ChatSearchField(store, authorized) }) else null,
        navigationIcon = {
            AppBackButton(stringResource(R.string.back), Modifier.testTag("back"), back)
        },
        actions = {
            if (thread != null) DeleteHistoryAction(thread, authorized)
            else IconButton(onClick = { store.searchOpen = true }, enabled = authorized,
                modifier = Modifier.testTag("chat-search")) {
                Icon(painterResource(dev.mymada.ui.R.drawable.ic_search), stringResource(R.string.chat_search), tint = colors.primary)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdminChatsScreen(store: AdminChats, modifier: Modifier = Modifier, authorized: Boolean = true) {
    AdminObservationEffect(store, authorized = authorized, start = store::start, observe = store::observe)
    val list = store.listState
    store.conversation?.let { thread ->
        AdminConversationScreen(thread, modifier, authorized = authorized, offline = store.liveUnavailable)
        return
    }
    Column(modifier.fillMaxSize().imePadding().testTag("chats-screen")) {
        if (store.liveUnavailable) Text(stringResource(R.string.requests_live_unavailable),
            Modifier.padding(horizontal = 16.dp).testTag("chats-offline"))
        LaunchedEffect(list, store, authorized) {
            if (authorized) snapshotFlow {
                val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                Triple(last >= store.rows.size - 5, store.rows.size, store.loading)
            }.distinctUntilChanged().collect { (nearEnd, _, busy) ->
                if (nearEnd && !busy && store.error == null) store.loadMore()
            }
        }
        AppRefreshList(refreshing = store.loading, refreshLabel = stringResource(R.string.requests_refresh),
            onRefresh = if (authorized) store::refresh else null, state = list, errorMessage = updateError(store.error, store.rows),
            modifier = Modifier.weight(1f), listModifier = Modifier.testTag("chats-list"),
            header = {
                AppFilters {
                    ChatFilter.entries.forEach { filter ->
                        AppFilterChip(stringResource(filter.label), selected = store.filter == filter, enabled = authorized,
                            onClick = { store.selectFilter(filter) }, modifier = Modifier.testTag("chat-filter-${filter.wire}"))
                    }
                }
            },
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
            items(store.rows, key = { it.id }) { row -> ChatCard(row, enabled = authorized) { store.open(row) } }
            item {
                if (store.loading && (!store.refreshing || store.rows.isEmpty()))
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        CircularProgressIndicator(Modifier.testTag("chats-loading"))
                    }
                else if (store.error != null) Column {
                    Text(stringResource(store.error!!))
                    TextButton(enabled = authorized, onClick = store::retry,
                        modifier = Modifier.testTag("chats-retry")) { Text(stringResource(R.string.retry)) }
                }
                else if (!store.loading && store.rows.isEmpty()) AppEmptyState(dev.mymada.ui.R.drawable.ic_search,
                    stringResource(if (store.search.isEmpty()) R.string.chats_empty else R.string.chat_no_results),
                    stringResource(R.string.chat_try_filter))
            }
        }
    }
}

@Composable
private fun ChatCard(row: AdminChat, enabled: Boolean, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val name = row.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chats_unnamed)
    AppDirectoryCard(name, row.preview ?: stringResource(R.string.chats_no_messages), open,
        modifier = Modifier.testTag("chat-${row.id}"), enabled = enabled,
        timestamp = row.lastSentAt?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) },
        avatarColor = if (row.seen == false) colors.primaryContainer else colors.tertiaryContainer) {
        if (row.lastSender == "installation") AppBadge(stringResource(R.string.chat_waiting_badge), tone = BadgeTone.Warning)
        when (row.seen) {
            false -> AppBadge(stringResource(R.string.chat_unread_badge), tone = BadgeTone.Attention)
            true -> AppBadge(stringResource(R.string.chat_read_badge), tone = BadgeTone.Success)
            null -> AppBadge(stringResource(R.string.chats_unknown_read))
        }
    }
}
