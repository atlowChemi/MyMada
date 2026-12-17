package atlow.mymadaadmin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.distinctUntilChanged
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActivationRequestsScreen(store: ActivationRequests, modifier: Modifier = Modifier,
    authorized: Boolean = true) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val list = key(store.filter) { rememberLazyListState() }
    LaunchedEffect(store) { store.refresh() }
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
    Column(modifier.fillMaxSize().testTag("requests-screen")) {
        if (store.selected != null) {
            if (store.detailLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            store.detailError?.let { error ->
                ErrorRetry(error) { store.selected?.let(store::openDetail) }
            }
            store.detail?.let { RequestDetails(it, store, authorized = authorized) }
        } else {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                RequestFilter.entries.forEach { filter ->
                    FilterChip(selected = store.filter == filter, onClick = { store.selectFilter(filter) },
                        label = { Text(stringResource(filter.label)) },
                        modifier = Modifier.padding(horizontal = 4.dp).testTag("filter-${filter.wire}"))
                }
            }
            if (store.liveUnavailable) Text(stringResource(R.string.requests_live_unavailable),
                Modifier.padding(horizontal = 16.dp))
            val refreshLabel = stringResource(R.string.requests_refresh)
            key(store.filter) {
                LaunchedEffect(list, store) {
                    snapshotFlow {
                        val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                        Triple(last >= store.rows.size - 5, store.rows.size, store.loading)
                    }.distinctUntilChanged().collect { (nearEnd, _, busy) ->
                        if (nearEnd && !busy && store.error == null) store.loadMore()
                    }
                }
                PullToRefreshBox(isRefreshing = store.refreshing, onRefresh = store::refresh,
                    modifier = Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("requests-list").semantics {
                        customActions = listOf(CustomAccessibilityAction(refreshLabel) {
                            store.refresh()
                            true
                        })
                    },
                        contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(store.rows, key = { it.id }) { row ->
                            OutlinedCard(Modifier.fillMaxWidth().testTag("request-${row.id}")
                                .clickable { store.openDetail(row.id) }) {
                                Column(Modifier.padding(12.dp)) {
                                    RequestHeading(row)
                                    Text(requestTime(row.createdAt), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        item {
                            if (store.loading && !store.refreshing) CircularProgressIndicator(Modifier.testTag("requests-loading"))
                            else if (store.error != null) ErrorRetry(store.error!!, store::loadMore)
                            else if (!store.loading && store.rows.isEmpty()) Text(stringResource(R.string.requests_empty))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RequestDetails(row: ActivationRequest, store: ActivationRequests, authorized: Boolean) {
    var reason by remember(row.id) { mutableStateOf("") }
    var confirm by remember(row.id) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp).testTag("request-detail"),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RequestHeading(row)
        RequestField(R.string.requests_email, row.email)
        RequestField(R.string.requests_request_reason, row.reason)
        RequestField(R.string.requests_created, requestTime(row.createdAt))
        row.reviewedAt?.let { RequestField(R.string.requests_reviewed, requestTime(it)) }
        row.expiresAt?.let { RequestField(R.string.requests_expires, requestTime(it)) }
        row.activatedAt?.let { RequestField(R.string.requests_activated_at, requestTime(it)) }
        if (row.reviewedAt != null) RequestField(R.string.requests_reviewer,
            row.reviewerName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.requests_unknown_reviewer))
        row.decisionReason?.let { RequestField(R.string.requests_decision_reason, it) }
        row.legacyKey?.let { RequestField(R.string.requests_legacy, it) }
        RequestField(R.string.requests_id, row.id)
        if (row.canApprove && row.state == "pending") {
            OutlinedTextField(value = reason, onValueChange = { if (it.length <= 2000) reason = it },
                label = { Text(stringResource(R.string.requests_reason)) },
                modifier = Modifier.fillMaxWidth().testTag("review-reason"), enabled = authorized && !store.reviewing)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { confirm = "approved" }, enabled = authorized && !store.reviewing,
                    modifier = Modifier.testTag("approve")) { Text(stringResource(R.string.requests_approve)) }
                OutlinedButton(onClick = { confirm = "rejected" }, enabled = authorized && !store.reviewing,
                    modifier = Modifier.testTag("reject")) { Text(stringResource(R.string.requests_reject)) }
            }
        }
        if (store.reviewing) CircularProgressIndicator()
    }
    confirm?.let { decision ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(stringResource(if (decision == "approved") R.string.requests_approve else R.string.requests_reject)) },
            text = { Text(stringResource(R.string.requests_confirm, row.name)) },
            confirmButton = { TextButton(enabled = authorized, onClick = { confirm = null; store.review(decision, reason) },
                modifier = Modifier.testTag("confirm-review")) { Text(stringResource(R.string.requests_confirm_action)) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.requests_cancel)) } })
    }
}

@Composable
private fun RequestHeading(row: ActivationRequest) {
    val (background, foreground) = when (row.state) {
        "pending" -> Color(0xFFFEF3C7) to Color(0xFF78350F)
        "approved" -> Color(0xFFDCFCE7) to Color(0xFF14532D)
        "activated" -> Color(0xFFCCFBF1) to Color(0xFF134E4A)
        "rejected" -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(row.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Surface(color = background, contentColor = foreground, shape = RoundedCornerShape(50),
            modifier = Modifier.testTag("request-status")) {
            Text(requestState(row.state), Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun RequestField(label: Int, value: String) {
    val heading = stringResource(label)
    Text(buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(heading) }
        append(" ")
        append(value)
    }, Modifier.testTag("request-field-$label"))
}

@Composable
private fun ErrorRetry(error: Int, retry: () -> Unit) {
    Column(Modifier.padding(16.dp)) {
        Text(stringResource(error))
        TextButton(onClick = retry, modifier = Modifier.testTag("requests-retry")) { Text(stringResource(R.string.retry)) }
    }
}
@Composable
private fun requestTime(time: Long?) = time?.let {
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
} ?: stringResource(R.string.requests_unknown_time)

@Composable
private fun requestState(state: String) = stringResource(
    RequestFilter.entries.firstOrNull { it.wire == state }?.label ?: R.string.requests_unknown_state)
