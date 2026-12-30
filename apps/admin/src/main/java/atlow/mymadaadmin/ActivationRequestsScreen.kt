package atlow.mymadaadmin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.mymada.ui.*
import kotlinx.coroutines.flow.distinctUntilChanged
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ActivationRequestsScreen(store: ActivationRequests, modifier: Modifier = Modifier,
    authorized: Boolean = true) {
    AdminObservationEffect(store, authorized = authorized, start = store::start, observe = store::observe)
    val list = store.listState
    val filters = rememberScrollState()
    Column(modifier.fillMaxSize().imePadding().testTag("requests-screen")) {
        if (store.selected != null) {
            if (store.detailLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            store.detailError?.let { error ->
                ErrorRetry(error, authorized) { store.selected?.let(store::openDetail) }
            }
            RequestDetails(store, authorized = authorized)
        } else {
            if (store.liveUnavailable) AppStatus(stringResource(R.string.requests_live_unavailable))
            LaunchedEffect(list, store, authorized) {
                if (authorized) snapshotFlow {
                    val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                    Triple(last >= store.rows.size - 5, store.rows.size, store.loading)
                }.distinctUntilChanged().collect { (nearEnd, _, busy) ->
                    if (nearEnd && !busy && store.error == null) store.loadMore()
                }
            }
            AppRefreshList(refreshing = store.refreshing, refreshLabel = stringResource(R.string.requests_refresh),
                onRefresh = if (authorized) store::refresh else null, state = list,
                modifier = Modifier.weight(1f), listModifier = Modifier.testTag("requests-list"),
                errorMessage = updateError(store.error, store.rows),
                header = {
                    AppFilters(filters) {
                        RequestFilter.entries.forEach { filter ->
                            AppFilterChip(stringResource(filter.label), selected = store.filter == filter,
                                enabled = authorized, modifier = Modifier.testTag("filter-${filter.wire}"),
                                onClick = { store.selectFilter(filter) })
                        }
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                items(store.rows, key = { it.id }) { row ->
                    AppDirectoryCard(row.name, displayEmail(row.email), { store.openDetail(row.id) }, Modifier.testTag("request-${row.id}"),
                        enabled = authorized, timestamp = requestTime(row.createdAt), icon = R.drawable.admin_codes,
                        avatarColor = if (row.state == "rejected") MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.tertiaryContainer) { RequestBadge(row) }
                }
                item {
                    if (store.loading && (!store.refreshing || store.rows.isEmpty()))
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                            CircularProgressIndicator(Modifier.testTag("requests-loading"))
                        }
                    else if (store.error != null) ErrorRetry(store.error!!, authorized, store::loadMore)
                    else if (store.rows.isEmpty()) AppEmptyState(R.drawable.admin_codes,
                        stringResource(R.string.requests_empty), stringResource(R.string.chat_try_filter))
                }
            }
        }
    }
}

@Composable
internal fun AccessCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun ColumnScope.RequestDetails(store: ActivationRequests, authorized: Boolean) {
    var reason by remember(store, store.selected) { mutableStateOf("") }
    val row = store.detail ?: return
    val editable = row.canApprove && row.state == "pending"
    val enabled = authorized && !store.reviewing
    var confirm by remember(row, authorized) { mutableStateOf<String?>(null) }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)
        .testTag("request-detail"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AccessIdentity(row.name, displayEmail(row.email))
        AccessCard {
            RequestBadge(row)
            RequestField(R.string.requests_created, requestTime(row.createdAt))
            RequestField(R.string.requests_request_reason, row.reason)
        }
        RequestField(R.string.requests_id, row.id)
        row.legacyKey?.let { RequestField(R.string.requests_legacy, it) }
        if (row.reviewedAt != null || row.decisionReason != null || row.expiresAt != null || row.activatedAt != null) {
            AccessCard {
                row.reviewedAt?.let {
                    RequestField(R.string.requests_reviewer,
                        row.reviewerName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.requests_unknown_reviewer))
                    RequestField(R.string.requests_reviewed, requestTime(it))
                }
                row.decisionReason?.let { RequestField(R.string.requests_decision_reason, it) }
                row.expiresAt?.let { RequestField(R.string.requests_expires, requestTime(it)) }
                row.activatedAt?.let { RequestField(R.string.requests_activated_at, requestTime(it)) }
            }
        }
        if (editable) AppTextField(reason, { if (it.length <= 2000) reason = it },
            stringResource(R.string.requests_reason), Modifier.testTag("review-reason"), enabled = enabled)
        else if (row.state == "pending") AppBadge(stringResource(R.string.access_read_only))
    }
    if (store.reviewing) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (editable) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppPrimaryButton(stringResource(R.string.requests_approve), { confirm = "approved" },
                Modifier.weight(1f).testTag("approve"), enabled = enabled)
            FilledTonalButton(onClick = { confirm = "rejected" }, enabled = enabled, shape = MaterialTheme.shapes.medium,
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                modifier = Modifier.weight(1f).heightIn(min = 54.dp).testTag("reject")) {
                Text(stringResource(R.string.requests_reject), fontWeight = FontWeight.Bold)
            }
        }
    }
    if (editable && enabled) confirm?.let { decision ->
        AppConfirmation(stringResource(if (decision == "approved") R.string.requests_approve else R.string.requests_reject),
            stringResource(R.string.requests_confirm, row.name), stringResource(R.string.requests_confirm_action),
            stringResource(R.string.requests_cancel), onConfirm = { confirm = null; store.review(decision, reason) },
            onDismiss = { confirm = null }, confirmModifier = Modifier.testTag("confirm-review"))
    }
}

@Composable
private fun RequestBadge(row: ActivationRequest) {
    val tone = when (row.state) {
        "pending" -> BadgeTone.Warning
        "approved", "activated" -> BadgeTone.Success
        "rejected" -> BadgeTone.Attention
        else -> BadgeTone.Neutral
    }
    AppBadge(stringResource(RequestFilter.entries.firstOrNull { it.wire == row.state }?.label
        ?: R.string.requests_unknown_state), Modifier.testTag("request-status"), tone)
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
private fun ErrorRetry(error: Int, authorized: Boolean, retry: () -> Unit) {
    Column(Modifier.padding(16.dp)) {
        AppStatus(stringResource(error), isError = true)
        TextButton(onClick = retry, enabled = authorized, modifier = Modifier.testTag("requests-retry")) {
            Text(stringResource(R.string.retry))
        }
    }
}

@Composable
private fun requestTime(time: Long?) = time?.let {
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
} ?: stringResource(R.string.requests_unknown_time)
