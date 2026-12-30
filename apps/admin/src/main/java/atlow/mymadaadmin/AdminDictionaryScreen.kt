package atlow.mymadaadmin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
                        icon = R.drawable.dictionary_admin, modifier = Modifier.testTag("dict-${row.key}")) {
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
    var confirm by remember(store, entry, authorized, approve) { mutableStateOf<Pair<DictionaryItem?, String>?>(null) }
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
                    DictionaryContent(entry, if (retired) R.string.dict_retired_term else R.string.dict_published) {
                        TextButton(store::showHistory, enabled = enabled, modifier = Modifier.testTag("dict-history")) {
                            Text(stringResource(R.string.dict_history))
                        }
                        if (!retired && entry.ownId == null) EditProposal(store, entry, enabled)
                        if (!retired && approve) TextButton({ confirm = entry to "retire" }, enabled = enabled,
                            modifier = Modifier.testTag("dict-retire")) {
                            Text(stringResource(R.string.dict_retire), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                if (entry != null && (store.review != null || entry.version != null || store.items.isNotEmpty())) {
                    item {
                        ReviewWarnings(store, entry)
                        if (store.review != null || entry.version != null)
                            AppDirectoryCard(stringResource(R.string.dict_ai_title), entry.name, { store.advice = true },
                                Modifier.testTag("dict-advice"), enabled = enabled, icon = R.drawable.dictionary_admin)
                    }
                }
                val proposals = if (entry?.version != null) listOf(entry) else store.items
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
                    DictionaryContent(item, label, previous = previous, yours = yours) {
                        if (yours) EditProposal(store, item, enabled)
                        if (!store.history && approve) {
                            Button({ confirm = item to "approve" }, enabled = enabled,
                                modifier = Modifier.testTag("dict-approve-${item.id}")) { Text(stringResource(R.string.requests_approve)) }
                            TextButton({ confirm = item to "reject" }, enabled = enabled,
                                modifier = Modifier.testTag("dict-reject-${item.id}")) { Text(stringResource(R.string.requests_reject)) }
                        }
                    }
                }
                if (store.more && store.error == null) item {
                    OutlinedButton(store::load, enabled = enabled) { Text(stringResource(R.string.dict_more)) }
                }
            }
        }
    }
    if (store.editing) {
        val valid = enabled && store.name.isNotBlank() && store.definition.isNotBlank()
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (store.canSave) AppPrimaryButton(stringResource(R.string.dict_propose), { store.propose() },
                Modifier.weight(1f).testTag("dict-submit"), enabled = valid)
            if (approve) FilledTonalButton({ confirm = null to "publish" }, enabled = valid,
                shape = MaterialTheme.shapes.medium, modifier = Modifier.weight(1f).heightIn(min = 54.dp).testTag("dict-publish")) {
                Text(stringResource(R.string.dict_publish))
            }
        }
    }
    confirm?.let { (item, kind) ->
        if (approve && enabled) AppConfirmation(item?.name ?: store.name.trim(),
                stringResource(when (kind) {
                    "retire" -> R.string.dict_confirm_retire
                    "reject" -> R.string.dict_confirm_reject
                    else -> R.string.dict_confirm_approve
                }), stringResource(R.string.requests_confirm_action), stringResource(R.string.requests_cancel), onConfirm = {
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
        if (review?.label == R.string.dict_ai_suspicious) AppStatus(stringResource(review.label), isError = true)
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
                    DictionaryContent(entry, R.string.dict_creation) {}
                    DictionaryContent(match.term, R.string.dict_published, previous = entry) {}
                }
            }
        }
        if (review != null && review.label != R.string.dict_ai_suspicious) {
            if (review.draft == null) Text(stringResource(review.label), style = MaterialTheme.typography.titleMedium)
            review.reason?.let { Text(it) }
            if (review.draft == null && entry.revision != null) {
                DictionaryContent(entry, R.string.dict_published) {}
                store.items.forEach { DictionaryContent(it, R.string.dict_change, previous = entry) {} }
            }
            review.draft?.let { draft ->
                DictionaryContent(draft, review.label, previous = entry) {
                    if (store.canSave || approve) TextButton({ store.edit(draft) },
                        enabled = enabled && store.canEditDraft, modifier = Modifier.testTag("dict-use-draft")) {
                        Text(stringResource(R.string.dict_ai_use))
                    }
                }
                Text(stringResource(R.string.dict_draft_hint), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun EditProposal(store: DictionaryDetail, item: DictionaryItem, enabled: Boolean) {
    TextButton({ store.edit(item) }, enabled = enabled, modifier = Modifier.testTag("dict-edit")) {
        Text(stringResource(R.string.dict_edit))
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
    yours: Boolean = false, actions: @Composable () -> Unit) {
    AccessCard {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DictionaryBadge(label)
                if (yours) AppBadge(stringResource(R.string.dict_yours))
            }
            item.date?.let { Text(DateFormat.getDateTimeInstance().format(Date(it)), style = MaterialTheme.typography.labelMedium) }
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
            if (changed) TextButton({ showChanges = !showChanges }, enabled = diff != null,
                modifier = Modifier.testTag("dict-diff-${item.id}")) {
                Text(stringResource(if (showChanges) R.string.dict_plain else R.string.dict_changes))
            }
            FlowRow { actions() }
    }
}
