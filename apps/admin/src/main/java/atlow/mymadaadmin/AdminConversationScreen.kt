package atlow.mymadaadmin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.mymada.ui.*
import java.text.DateFormat
import java.util.Date

@Composable
internal fun AdminConversation.displayName() =
    page?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chats_unnamed)

@Composable
internal fun DeleteHistoryAction(thread: AdminConversation, authorized: Boolean) {
    val page = thread.page
    val latest = page?.messages?.firstOrNull()?.id
    if (page?.canDelete != true || latest == null) return
    var confirm by remember(thread, latest) { mutableStateOf(false) }
    val canDelete = authorized && !thread.sending && !thread.deleting
    IconButton(onClick = { confirm = true }, enabled = canDelete, modifier = Modifier.testTag("chat-delete")) {
        Icon(painterResource(R.drawable.chat_delete), stringResource(R.string.chat_delete),
            tint = if (canDelete) MaterialTheme.colorScheme.primary else LocalContentColor.current)
    }
    if (confirm && canDelete) AppConfirmation(stringResource(R.string.chat_delete), stringResource(R.string.chat_delete_warning),
        stringResource(R.string.chat_delete_both), stringResource(R.string.requests_cancel),
        onConfirm = { confirm = false; thread.deleteHistory() }, onDismiss = { confirm = false },
        confirmModifier = Modifier.testTag("chat-delete-confirm"), dismissModifier = Modifier.testTag("chat-delete-cancel"))
}

@OptIn(ExperimentalMaterial3Api::class)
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
    val name = thread.displayName()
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
    Column(modifier.fillMaxSize().imePadding().testTag("conversation")) {
        if (offline) Text(stringResource(R.string.requests_live_unavailable))
        if ((thread.loading && page == null) || thread.deleting) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (thread.deleteFailed) Text(stringResource(R.string.chat_delete_failed), color = MaterialTheme.colorScheme.error)
        thread.error?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(it), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = thread::refresh, enabled = authorized && !thread.loading) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
        AppRefreshList(refreshing = thread.loading, refreshLabel = stringResource(R.string.requests_refresh),
            onRefresh = if (authorized && !thread.deleting) thread::refresh else null,
            modifier = Modifier.weight(1f), listModifier = Modifier.testTag("conversation-messages"),
            state = thread.list, reverseLayout = true, spacing = 12.dp, errorMessage = updateError(thread.error, messages),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            if (page != null) {
                if (messages.isEmpty()) item {
                    AppEmptyState(dev.mymada.ui.R.drawable.ic_chats, stringResource(R.string.chats_no_messages), stringResource(R.string.chat_open))
                }
                items(messages, key = { it.id }) { message ->
                    val admin = message.sender == "admin"
                    val sender = if (admin) message.senderName?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.chat_team) else name
                    val status = if (message.id == outgoing?.id) stringResource(R.string.chat_sending)
                        else message.time?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(it)) } ?: if (admin) stringResource(R.string.chat_sent) else ""
                    ChatBubble(sender, message.text, status, outgoing = admin,
                        modifier = Modifier.testTag("message-${message.id}"))
                }
            }
        }
        if (!atBottom) TextButton(onClick = { thread.list.requestScrollToItem(0) }) {
            Text(stringResource(R.string.chat_latest))
        }
        thread.sendError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (page?.canReply == true) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.padding(horizontal = 12.dp)) {
                ChatComposer(thread.draft, thread::edit, thread::send, hint = stringResource(R.string.chat_reply),
                sendLabel = stringResource(if (thread.sending) R.string.chat_sending else R.string.send),
                enabled = authorized && !thread.sending, canSend = !thread.deleting,
                fieldModifier = Modifier.testTag("conversation-draft"), sendModifier = Modifier.testTag("conversation-send"))
            }
        } else if (page != null) Text(stringResource(R.string.chat_read_only), Modifier.padding(vertical = 12.dp))
    }
}
