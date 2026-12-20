package atlow.mymadaadmin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.mymada.ui.ChatMessage
import java.text.DateFormat
import java.util.Date

@Composable
internal fun AdminConversationScreen(thread: AdminConversation, modifier: Modifier,
    authorized: Boolean, offline: Boolean) {
    val page = thread.page
    val outgoing = thread.outgoing
    // Keep the same keyed row when the receipt moves a reply into history.
    val messages = remember(page?.messages, outgoing) {
        val history = page?.messages.orEmpty()
        if (outgoing == null) history else listOf(outgoing) + history
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latest = page?.messages?.firstOrNull()?.id
    val name = page?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chats_unnamed)
    val atBottom by remember(thread) { derivedStateOf { thread.list.firstVisibleItemIndex == 0 } }
    // Scroll against the committed list, not the previous history layout during an IME resize.
    LaunchedEffect(thread, outgoing?.id) {
        if (outgoing != null) thread.list.scrollToItem(0)
    }
    LaunchedEffect(thread, lifecycle, authorized) {
        if (authorized) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow {
                val current = thread.page
                val layout = thread.list.layoutInfo
                val oldest = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
                current?.next?.takeIf {
                    !thread.loading && thread.error == null && oldest >= 0 &&
                        layout.totalItemsCount == current.messages.size + (if (thread.outgoing == null) 0 else 1) &&
                        oldest >= layout.totalItemsCount - 4
                }
            }.collect { cursor -> if (cursor != null) thread.older() }
        }
    }
    LaunchedEffect(thread, lifecycle, authorized, page?.revision, latest) {
        if (authorized && page != null && latest != null && !page.seen) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                snapshotFlow { thread.list.layoutInfo.visibleItemsInfo.any { it.key == latest } }
                    .collect { if (it) thread.markVisible(page.revision) }
            }
        }
    }
    Column(modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp).testTag("conversation")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = thread::refresh, enabled = authorized && !thread.loading) {
                Text(stringResource(if (thread.error != null) R.string.retry else R.string.requests_refresh))
            }
        }
        if (offline) Text(stringResource(R.string.requests_live_unavailable))
        if (thread.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        thread.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("conversation-messages"),
            state = thread.list, reverseLayout = true, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (page != null) {
                if (messages.isEmpty()) item { Text(stringResource(R.string.chats_no_messages)) }
                items(messages, key = { it.id }) { message ->
                    val admin = message.sender == "admin"
                    ChatMessage(if (admin) stringResource(R.string.chat_team) else name, message.text,
                        if (message.id == outgoing?.id) stringResource(R.string.chat_sending)
                        else message.time?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(it)) } ?: if (admin) stringResource(R.string.chat_sent) else "",
                        if (admin) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        Modifier.testTag("message-${message.id}"))
                }
            }
        }
        if (!atBottom) TextButton(onClick = { thread.list.requestScrollToItem(0) }) {
            Text(stringResource(R.string.chat_latest))
        }
        thread.sendError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (page?.canReply == true) {
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(thread.draft, thread::edit, enabled = authorized && !thread.sending,
                    label = { Text(stringResource(R.string.chat_reply)) }, maxLines = 4,
                    modifier = Modifier.weight(1f).testTag("conversation-draft"))
                TextButton(onClick = thread::send, enabled = authorized && !thread.sending && thread.draft.isNotBlank(),
                    modifier = Modifier.testTag("conversation-send")) {
                    Text(stringResource(if (thread.sending) R.string.chat_sending else R.string.chat_send))
                }
            }
        } else if (page != null) Text(stringResource(R.string.chat_read_only), Modifier.padding(vertical = 12.dp))
    }
}
