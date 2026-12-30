package atlow.mymadaadmin

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.mymada.ui.SearchTopBar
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
    Column(modifier.fillMaxSize().imePadding().testTag("dictionary-screen").padding(horizontal = 16.dp)) {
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
        Row(Modifier.fillMaxWidth().horizontalScroll(store.filterScroll),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DictionaryFilter.entries.forEach { filter ->
                if (filter == DictionaryFilter.Pending && store.filter != filter) return@forEach
                AdminFilterChip(filter.label, selected = filter == store.filter, enabled = authorized,
                    modifier = Modifier.testTag("dict-filter-${filter.wire}")) { store.select(filter) }
            }
        }
        val refresh = stringResource(R.string.requests_refresh)
        PullToRefreshBox(isRefreshing = store.loading && store.entries.isEmpty(),
            onRefresh = { if (authorized && !store.loading) store.refresh() }, modifier = Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().testTag("dictionary-list").semantics {
                if (authorized) customActions = listOf(CustomAccessibilityAction(refresh) {
                    store.refresh()
                    true
                })
            }, state = store.listState, contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(store.entries, key = { it.key }) { row ->
                    Card(onClick = { store.open(row) }, enabled = authorized,
                        modifier = Modifier.fillMaxWidth().testTag("dict-${row.key}")) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(row.name, style = MaterialTheme.typography.titleMedium)
                            Text(row.preview, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium)
                            val colors = MaterialTheme.colorScheme
                            Surface(shape = RoundedCornerShape(50), color = when (row.badge) {
                                R.string.dict_published -> colors.secondaryContainer
                                R.string.dict_retired_term -> colors.surfaceVariant
                                else -> colors.tertiaryContainer
                            }) {
                                Text(stringResource(row.badge), Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
                item {
                    val error = store.error
                    if (error != null) {
                        Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                        TextButton(store::loadMore, enabled = authorized) { Text(stringResource(R.string.users_retry)) }
                    } else if (store.loading) {
                        if (store.entries.isNotEmpty()) CircularProgressIndicator()
                    } else {
                        LaunchedEffect(store, store.entries.size, authorized) { if (authorized) store.loadMore() }
                        if (store.started && store.entries.isEmpty()) Text(stringResource(R.string.dict_empty))
                    }
                }
            }
        }
    }
}

@Composable
private fun DictionaryDetails(store: DictionaryDetail, authorized: Boolean, approve: Boolean) {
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
    key(store, store.history, store.editing) {
        LazyColumn(Modifier.fillMaxSize().testTag("dictionary-detail"), contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (store.editing) {
                item { Text(stringResource(if (store.row == null) R.string.dict_add else R.string.dict_edit),
                    style = MaterialTheme.typography.titleLarge) }
                item { OutlinedTextField(store.name, { if (it.length <= 200) store.name = it },
                    Modifier.fillMaxWidth().testTag("dict-name"), enabled = enabled, singleLine = true,
                    label = { Text(stringResource(R.string.dict_name)) }) }
                item { OutlinedTextField(store.definition, { if (it.length <= 4000) store.definition = it },
                    Modifier.fillMaxWidth().testTag("dict-definition"), enabled = enabled, minLines = 4, maxLines = 10,
                    label = { Text(stringResource(R.string.dict_definition)) }) }
                item {
                    val valid = enabled && store.name.isNotBlank() && store.definition.isNotBlank()
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (store.canSave) OutlinedButton({ store.propose() }, modifier = Modifier.testTag("dict-submit"), enabled = valid) {
                            Text(stringResource(R.string.dict_propose))
                        }
                        if (approve) Button({ confirm = null to "publish" },
                            modifier = Modifier.testTag("dict-publish"), enabled = valid) {
                            Text(stringResource(R.string.dict_publish))
                        }
                    }
                }
            } else {
                if (store.history) item { Text(stringResource(R.string.dict_history), style = MaterialTheme.typography.titleLarge) }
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
                if (entry != null && (store.review != null || entry.version != null)) {
                    item { DictionaryAdvice(store, entry, enabled = enabled, approve = approve) }
                }
                val proposals = if (entry?.version != null) listOf(entry) else store.items
                itemsIndexed(proposals, key = { _, item -> item.id }) { index, item ->
                    val label = when {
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
    confirm?.let { (item, kind) ->
        if (approve && enabled) AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(item?.name ?: store.name.trim()) }, text = {
                Text(stringResource(when (kind) {
                    "retire" -> R.string.dict_confirm_retire
                    "reject" -> R.string.dict_confirm_reject
                    else -> R.string.dict_confirm_approve
                }))
            }, confirmButton = { TextButton({
                confirm = null
                if (item == null) store.propose(publish = true) else store.decide(item, kind)
            },
                modifier = Modifier.testTag("dict-confirm")) { Text(stringResource(R.string.requests_confirm_action)) } },
            dismissButton = { TextButton({ confirm = null }) { Text(stringResource(R.string.requests_cancel)) } })
    }
}

@Composable
private fun DictionaryAdvice(store: DictionaryDetail, entry: DictionaryItem, enabled: Boolean, approve: Boolean) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val review = store.review
        if (review != null || store.matches.isNotEmpty() || store.comparisonComplete) {
            Text(stringResource(R.string.dict_ai_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.dict_ai_disclosure), style = MaterialTheme.typography.bodyMedium)
        }
        if (entry.version != null) {
            if (!store.comparisonComplete) Text(stringResource(R.string.dict_ai_incomplete))
            else if (store.matches.isEmpty()) Text(stringResource(R.string.dict_ai_none))
            store.matches.forEach { match ->
                var compare by remember(match) { mutableStateOf(false) }
                if (match.exact) Text(stringResource(R.string.dict_ai_exact), color = MaterialTheme.colorScheme.error)
                Text(stringResource(match.relation))
                TextButton({ compare = !compare }, modifier = Modifier.testTag("dict-compare-${match.term.id}")) {
                    Text(stringResource(if (compare) R.string.dict_ai_hide else R.string.dict_ai_compare, match.term.name))
                }
                if (compare) DictionaryContent(match.term, R.string.dict_published, previous = entry) {}
            }
        }
        if (review != null) {
            if (review.disagreement) Text(stringResource(R.string.dict_ai_disagreement), color = MaterialTheme.colorScheme.error)
            if (review.draft == null) Text(stringResource(review.label), style = MaterialTheme.typography.titleMedium)
            review.reason?.let { Text(it) }
            review.draft?.let { draft ->
                DictionaryContent(draft, review.label, previous = entry) {
                    if (store.canSave || approve) TextButton({ store.edit(draft) },
                        enabled = enabled && store.canEditDraft, modifier = Modifier.testTag("dict-use-draft")) {
                        Text(stringResource(R.string.dict_ai_use))
                    }
                }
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
private fun DictionaryContent(item: DictionaryItem, label: Int, previous: DictionaryItem? = null,
    yours: Boolean = false, actions: @Composable () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(label), color = MaterialTheme.colorScheme.primary)
                if (yours) Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.tertiaryContainer) {
                    Text(stringResource(R.string.dict_yours), Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelMedium)
                }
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
}
