package atlow.mymadaadmin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.mymada.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun DictionarySearchField(store: AdminDictionary, authorized: Boolean) {
    LaunchedEffect(store, store.query, authorized) {
        if (authorized) {
            delay(300)
            store.submit(store.query)
        }
    }
    SearchTopBar(store.query, stringResource(R.string.dict_search),
        fieldColor = MaterialTheme.colorScheme.surfaceContainer,
        onQueryChange = { if (it.length <= 200) store.query = it },
        onClose = store::closeSearch, enabled = authorized, onSubmit = store::submit)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdminDictionaryScreen(store: AdminDictionary?, modifier: Modifier, authorized: Boolean, approve: Boolean) {
    Column(modifier.fillMaxSize().imePadding().testTag("dictionary-screen")) {
        if (store == null) {
            Text(stringResource(R.string.dict_denied), Modifier.padding(vertical = 16.dp))
            return@Column
        }
        store.detail?.let {
            DictionaryDetails(it, authorized, approve = approve)
            return@Column
        }
        store.notice?.let { message ->
            LaunchedEffect(store, message) { delay(4000); store.notice = null }
            Text(stringResource(message), color = if (message == R.string.dict_done)
                MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        }
        AppRefreshList(store.loading, stringResource(R.string.requests_refresh),
            onRefresh = if (authorized) store::update else null, state = store.listState,
            listModifier = Modifier.testTag("dictionary-list"), errorMessage = updateError(store.error, store.entries),
            contentPadding = PaddingValues(12.dp), header = {
                AppFilters(store.filterScroll) {
                    DictionaryFilter.entries.forEach { filter ->
                        if (filter == DictionaryFilter.Pending && store.filter != filter) return@forEach
                        AppFilterChip(stringResource(filter.label), selected = filter == store.filter, enabled = authorized,
                            modifier = Modifier.testTag("dict-filter-${filter.wire}"), onClick = { store.select(filter) })
                    }
                }
            }) {
                items(store.entries, key = { it.key }) { row ->
                    AppDirectoryCard(row.name, row.preview, { store.open(row) }, enabled = authorized,
                        icon = dev.mymada.ui.R.drawable.ic_dictionary_book, modifier = Modifier.testTag("dict-${row.key}")) {
                        DictionaryBadge(row.badge)
                    }
                }
                item {
                    val error = store.error
                    if (error != null) {
                        Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                        TextButton(store::loadMore, enabled = authorized) { Text(stringResource(R.string.users_retry)) }
                    } else if (store.loading) {
                        if (store.started || store.entries.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        LaunchedEffect(store, store.entries.size, authorized) { if (authorized) store.loadMore() }
                        if (store.started && store.entries.isEmpty()) AppEmptyState(dev.mymada.ui.R.drawable.ic_search,
                            stringResource(R.string.dict_empty), stringResource(R.string.chat_try_filter))
                    }
                }
        }
    }
}

@Composable
private fun ColumnScope.DictionaryDetails(store: DictionaryDetail, authorized: Boolean, approve: Boolean) {
    val entry = store.entry
    val enabled = authorized && !store.busy && !store.retrying
    val proposals = if (entry?.version != null) listOf(entry) else store.items
    val single = proposals.singleOrNull()?.takeUnless { store.history || store.more }
    val colors = MaterialTheme.colorScheme
    val secondary = ButtonDefaults.buttonColors(containerColor = colors.surfaceVariant, contentColor = colors.onSurface)
    val danger = ButtonDefaults.buttonColors(containerColor = colors.errorContainer, contentColor = colors.onErrorContainer)
    var confirm by remember(store, entry, authorized, approve) { mutableStateOf<Pair<DictionaryItem?, String>?>(null) }
    val decisions: @Composable (DictionaryItem) -> Unit = { item ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppPrimaryButton(stringResource(R.string.requests_approve), { confirm = item to "approve" },
                Modifier.weight(1f).fillMaxHeight().testTag("dict-approve-${item.id}"), enabled = enabled)
            AppPrimaryButton(stringResource(R.string.requests_reject), { confirm = item to "reject" },
                Modifier.weight(1f).fillMaxHeight().testTag("dict-reject-${item.id}"), enabled = enabled, colors = danger)
        }
    }
    if (store.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    store.error?.let { message ->
        Text(stringResource(message), color = MaterialTheme.colorScheme.error)
        if (store.retrying && (!store.needsApproval || approve)) {
            Button(store::retry, enabled = authorized && !store.busy) { Text(stringResource(R.string.retry)) }
        } else if (message == R.string.dict_failed) {
            TextButton(store::load, enabled = enabled) { Text(stringResource(R.string.retry)) }
        }
    }
    key(store, store.history, store.editing, store.advice) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("dictionary-detail"), contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (store.editing) {
                item { AppTextField(store.name, { if (it.length <= 200) store.name = it },
                    stringResource(R.string.dict_name), Modifier.testTag("dict-name"), enabled = enabled, singleLine = true) }
                item { AppTextField(store.definition, { if (it.length <= 4000) store.definition = it },
                    stringResource(R.string.dict_definition), Modifier.testTag("dict-definition"), enabled = enabled) }
                if (entry != null && (store.review != null || entry.version != null))
                    item { ReviewWarnings(store, entry) }
            } else if (store.advice && entry != null) {
                item { DictionaryAdvice(store, entry, enabled = enabled, approve = approve) }
            } else {
                if (store.history) item {
                    Text(store.row?.name.orEmpty(), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.dict_order), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (entry?.revision != null) item {
                    val retired = store.row?.source == "retired"
                    DictionaryContent(entry, if (retired) R.string.dict_retired_term else R.string.dict_published)
                }
                itemsIndexed(proposals, key = { _, item -> item.id }) { index, item ->
                    val label = when {
                        store.history && index == 0 && store.row?.source == "retired" -> R.string.dict_retired_term
                        store.history && index == 0 -> R.string.dict_current
                        store.history -> R.string.dict_published
                        entry?.revision == null -> R.string.dict_creation
                        else -> R.string.dict_change
                    }
                    // History is newest first; the next page supplies the boundary comparison.
                    val previous = if (store.history) proposals.getOrNull(index + 1) else entry?.takeIf { it.revision != null }
                    val yours = item.id == entry?.ownId
                    if (store.history) {
                        val first = index == 0
                        val last = index == proposals.lastIndex && !store.more
                        Box(Modifier.drawBehind {
                            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - 7.dp.toPx() else 7.dp.toPx()
                            val y = 25.dp.toPx()
                            drawLine(colors.outlineVariant, Offset(x, if (first) y else -6.dp.toPx()),
                                Offset(x, if (last) y else size.height + 6.dp.toPx()), 2.dp.toPx())
                            drawCircle(if (first) colors.primary else colors.onSurfaceVariant, 6.dp.toPx(), Offset(x, y))
                        }.padding(start = 24.dp)) {
                            DictionaryContent(item, label, previous = previous,
                                revision = if (store.more) null else proposals.size - index)
                        }
                    } else {
                        DictionaryContent(item, label, previous = previous, yours = yours)
                        if (approve && single == null) decisions(item)
                    }
                }
                if (store.more && store.error == null) item {
                    OutlinedButton(store::load, enabled = enabled) { Text(stringResource(R.string.dict_more)) }
                }
                if (entry != null && (store.review != null || proposals.isNotEmpty())) {
                    item { ReviewWarnings(store, entry) }
                    if (store.review != null || entry.version != null) item {
                        AppMenuRow(stringResource(R.string.dict_ai_title), R.drawable.ic_sparkles,
                            { store.advice = true }, Modifier.testTag("dict-advice"), enabled = enabled)
                    }
                }
                if (entry?.revision != null) item {
                    AppMenuRow(stringResource(R.string.dict_history), R.drawable.ic_history,
                        store::showHistory, Modifier.testTag("dict-history"), enabled = enabled)
                }
                if (entry != null && store.row?.source != "retired") {
                    val editable = if (entry.ownId == null) entry.takeIf { it.revision != null }
                        else proposals.find { it.id == entry.ownId }
                    if (editable != null) item {
                        AppPrimaryButton(stringResource(R.string.dict_edit), { store.edit(editable) },
                            Modifier.testTag("dict-edit"), enabled = enabled, colors = secondary)
                    }
                    if (approve && entry.revision != null) item {
                        TextButton({ confirm = entry to "retire" }, enabled = enabled,
                            modifier = Modifier.fillMaxWidth().testTag("dict-retire")) {
                            Text(stringResource(R.string.dict_retire), color = colors.error, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
    if (store.editing) {
        val valid = enabled && store.name.isNotBlank() && store.definition.isNotBlank()
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(12.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (store.canSave) AppPrimaryButton(stringResource(R.string.dict_propose), { store.propose() },
                Modifier.weight(1f).fillMaxHeight().testTag("dict-submit"), enabled = valid)
            if (approve) AppPrimaryButton(stringResource(R.string.dict_publish), { confirm = null to "publish" },
                Modifier.weight(1f).fillMaxHeight().testTag("dict-publish"), enabled = valid, colors = secondary)
        }
    } else if (store.advice) {
        HorizontalDivider(color = colors.outlineVariant)
        AppPrimaryButton(stringResource(R.string.dict_return), { store.advice = false }, Modifier.padding(12.dp), colors = secondary)
    } else if (approve && single != null) {
        HorizontalDivider(color = colors.outlineVariant)
        Box(Modifier.padding(12.dp)) { decisions(single) }
    }
    confirm?.let { (item, kind) ->
        val prompt = stringResource(when (kind) {
                    "retire" -> R.string.dict_confirm_retire
                    "reject" -> R.string.dict_confirm_reject
                    else -> R.string.dict_confirm_approve
                })
        val warning = if (kind in listOf("approve", "publish") && store.review?.label == R.string.dict_ai_suspicious)
            stringResource(R.string.dict_manual) + "\n" else ""
        if (approve && enabled) AppConfirmation(item?.name ?: store.name.trim(),
                warning + prompt, stringResource(R.string.requests_confirm_action), stringResource(R.string.requests_cancel), onConfirm = {
                confirm = null
                if (item == null) store.propose(publish = true) else store.decide(item, kind)
            }, onDismiss = { confirm = null }, confirmModifier = Modifier.testTag("dict-confirm"))
    }
}

@Composable
private fun ReviewWarnings(store: DictionaryDetail, entry: DictionaryItem) {
    val review = store.review
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (review == null) AppStatus(stringResource(R.string.dict_no_review))
        if (review?.label == R.string.dict_ai_suspicious)
            AppStatus(stringResource(if (store.advice && !store.editing) review.label else R.string.dict_manual), isError = true)
        if (review?.disagreement == true) AppStatus(stringResource(R.string.dict_ai_disagreement), isError = true)
        if (entry.version != null && !store.comparisonComplete) AppStatus(stringResource(R.string.dict_ai_incomplete), isError = true)
        if (store.matches.any { it.exact }) AppStatus(stringResource(R.string.dict_ai_exact), isError = true)
        else if (store.matches.any { it.relation == R.string.dict_ai_same }) AppStatus(stringResource(R.string.dict_ai_same), isError = true)
        else if (store.matches.any { it.relation == R.string.dict_ai_related }) AppStatus(stringResource(R.string.dict_ai_related))
    }
}

@Composable
private fun DictionaryAdvice(store: DictionaryDetail, entry: DictionaryItem, enabled: Boolean, approve: Boolean) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val review = store.review
        Text(entry.name, style = MaterialTheme.typography.titleLarge)
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
            Text(stringResource(R.string.dict_ai_disclosure), Modifier.padding(12.dp))
        }
        ReviewWarnings(store, entry)
        if (entry.version != null) {
            if (store.comparisonComplete && store.matches.isEmpty()) Text(stringResource(R.string.dict_ai_none))
            store.matches.forEach { match ->
                var compare by remember(match) { mutableStateOf(false) }
                AppBadge(stringResource(match.relation), tone = if (match.exact) BadgeTone.Attention else BadgeTone.Warning)
                TextButton({ compare = !compare }, modifier = Modifier.testTag("dict-compare-${match.term.id}")) {
                    Text(stringResource(if (compare) R.string.dict_ai_hide else R.string.dict_ai_compare, match.term.name))
                }
                if (compare) {
                    DictionaryContent(entry, R.string.dict_creation)
                    DictionaryContent(match.term, R.string.dict_published, previous = entry)
                }
            }
        }
        if (review != null && review.label != R.string.dict_ai_suspicious) {
            if (review.draft == null) Text(stringResource(review.label), style = MaterialTheme.typography.titleMedium)
            review.reason?.let { Text(it) }
            if (review.draft == null && entry.revision != null) {
                DictionaryContent(entry, R.string.dict_published)
                store.items.forEach { DictionaryContent(it, R.string.dict_change, previous = entry) }
            }
            review.draft?.let { draft ->
                DictionaryContent(draft, review.label, previous = entry) {
                    if (store.canSave || approve) AppPrimaryButton(stringResource(R.string.dict_ai_use),
                        { store.edit(draft) }, Modifier.testTag("dict-use-draft"), enabled = enabled && store.canEditDraft,
                        colors = ButtonDefaults.filledTonalButtonColors())
                }
                Text(stringResource(R.string.dict_draft_hint), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun DictionaryBadge(label: Int) {
    AppBadge(stringResource(label), tone = when (label) {
        R.string.dict_published, R.string.dict_current -> BadgeTone.Success
        R.string.dict_retired_term -> BadgeTone.Neutral
        else -> BadgeTone.Warning
    })
}

@Composable
private fun DictionaryContent(item: DictionaryItem, label: Int, previous: DictionaryItem? = null,
    yours: Boolean = false, revision: Int? = null, actions: (@Composable () -> Unit)? = null) {
    AccessCard {
            if (revision != null) Text(stringResource(R.string.dict_revision, revision),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DictionaryBadge(label)
                if (yours) AppBadge(stringResource(R.string.dict_yours))
            }
            item.date?.let { Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            val changed = previous != null && (item.name != previous.name || item.definition != previous.definition)
            var showChanges by remember(item, previous) { mutableStateOf(true) }
            val diff by produceState<Pair<AnnotatedString, AnnotatedString>?>(null, item, previous) {
                value = if (!changed || previous == null) null else withContext(Dispatchers.Default) {
                    dictionaryDiff(previous.name, item.name) to dictionaryDiff(previous.definition, item.definition)
                }
            }
            val visible = diff.takeIf { changed && showChanges }
            Text(visible?.first ?: AnnotatedString(item.name), style = MaterialTheme.typography.titleLarge)
            Text(visible?.second ?: AnnotatedString(item.definition))
            if (changed) TextButton({ showChanges = !showChanges }, enabled = diff != null, contentPadding = PaddingValues(0.dp),
                modifier = Modifier.align(Alignment.Start).heightIn(min = 48.dp).testTag("dict-diff-${item.id}")) {
                Text(stringResource(if (showChanges) R.string.dict_plain else R.string.dict_changes),
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
            actions?.invoke()
    }
}
