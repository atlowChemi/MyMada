package atlow.mymadaadmin

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.distinctUntilChanged
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdminChatsScreen(store: AdminChats, modifier: Modifier = Modifier, authorized: Boolean = true) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val list = store.listState
    LaunchedEffect(store, authorized) { if (authorized) store.start() }
    DisposableEffect(store, lifecycle, authorized) {
        var connection: java.io.Closeable? = null
        fun start() { if (authorized && connection == null) connection = store.observe() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) start()
            if (event == Lifecycle.Event.ON_STOP) { connection?.close(); connection = null }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) start()
        onDispose { lifecycle.removeObserver(observer); connection?.close() }
    }
    store.conversation?.let { thread ->
        AdminConversationScreen(thread, modifier, authorized = authorized, offline = store.liveUnavailable)
        return
    }
    var query by remember(store) { mutableStateOf(store.search) }
    val focus = LocalFocusManager.current
    fun submit() {
        focus.clearFocus()
        if (authorized) store.search(query)
    }
    Column(modifier.fillMaxSize().imePadding().testTag("chats-screen")) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { if (it.length <= 200) query = it }, singleLine = true, enabled = authorized,
                modifier = Modifier.weight(1f).testTag("chat-query"), label = { Text(stringResource(R.string.chat_query)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                trailingIcon = if (query.isNotEmpty() || store.search.isNotEmpty()) ({
                    TextButton(enabled = authorized, onClick = { query = ""; submit() },
                        modifier = Modifier.testTag("chat-clear")) { Text(stringResource(R.string.chat_clear)) }
                }) else null)
            TextButton(onClick = ::submit, enabled = authorized, modifier = Modifier.testTag("chat-search")) {
                Text(stringResource(R.string.chat_search))
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
            ChatFilter.entries.forEach { filter ->
                FilterChip(selected = store.filter == filter, onClick = { store.selectFilter(filter) },
                    enabled = authorized, label = { Text(stringResource(filter.label)) },
                    modifier = Modifier.padding(horizontal = 4.dp).testTag("chat-filter-${filter.wire}"))
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                val context = LocalContext.current
                val permission = android.Manifest.permission.POST_NOTIFICATIONS
                var granted by remember { mutableStateOf(context.checkSelfPermission(permission) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED) }
                val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                    granted = it
                }
                if (!granted) TextButton(onClick = { request.launch(permission) }, enabled = authorized) {
                    Text(stringResource(R.string.chat_alerts))
                }
            }
        }
        if (store.liveUnavailable) Text(stringResource(R.string.requests_live_unavailable),
            Modifier.padding(horizontal = 16.dp).testTag("chats-offline"))
        val refreshLabel = stringResource(R.string.requests_refresh)
        LaunchedEffect(list, store, authorized) {
            if (authorized) snapshotFlow {
                val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                Triple(last >= store.rows.size - 5, store.rows.size, store.loading)
            }.distinctUntilChanged().collect { (nearEnd, _, busy) ->
                if (nearEnd && !busy && store.error == null) store.loadMore()
            }
        }
        PullToRefreshBox(isRefreshing = store.refreshing, onRefresh = { if (authorized) store.refresh() },
            modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("chats-list").semantics {
                customActions = listOf(CustomAccessibilityAction(refreshLabel) {
                    if (authorized) store.refresh()
                    authorized
                })
            }, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(store.rows, key = { it.id }) { row -> ChatCard(row, enabled = authorized) { store.open(row) } }
                item {
                    if (store.loading && !store.refreshing) CircularProgressIndicator(Modifier.testTag("chats-loading"))
                    else if (store.error != null) Column {
                        Text(stringResource(store.error!!))
                        TextButton(enabled = authorized, onClick = store::retry,
                            modifier = Modifier.testTag("chats-retry")) { Text(stringResource(R.string.retry)) }
                    }
                    else if (!store.loading && store.rows.isEmpty()) Text(stringResource(R.string.chats_empty))
                }
            }
        }
    }
}

@Composable
private fun ChatCard(row: AdminChat, enabled: Boolean, open: () -> Unit) {
    OutlinedCard(onClick = open, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("chat-${row.id}")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(row.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chats_unnamed),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (row.seen == false) FontWeight.Bold else FontWeight.Normal)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (row.lastSender == "installation") ChatBadge(R.string.chats_waiting,
                    Color(0xFFFEF3C7), Color(0xFF78350F))
                when (row.seen) {
                    false -> ChatBadge(R.string.chats_unread, Color(0xFFDBEAFE), Color(0xFF1E3A8A))
                    true -> ChatBadge(R.string.chats_read, Color(0xFFDCFCE7), Color(0xFF14532D))
                    null -> ChatBadge(R.string.chats_unknown_read, MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(row.preview ?: stringResource(R.string.chats_no_messages),
                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            row.lastSentAt?.let {
                Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)),
                    style = MaterialTheme.typography.bodySmall)
            }
            Text(row.id, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ChatBadge(label: Int, background: Color, foreground: Color) {
    Surface(color = background, contentColor = foreground, shape = RoundedCornerShape(50)) {
        Text(stringResource(label), Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium)
    }
}
