package atlow.mymadaadmin

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.unit.dp
import dev.mymada.ui.SearchTopBar
import kotlinx.coroutines.delay

@Composable
internal fun DictionarySearchField(store: AdminDictionary, authorized: Boolean) {
    LaunchedEffect(store, store.query, authorized) {
        if (authorized) {
            delay(300)
            store.submit(store.query)
        }
    }
    SearchTopBar(store.query, stringResource(R.string.dict_search),
        onQueryChange = { if (it.length <= 200) store.query = it },
        onClose = store::closeSearch, enabled = authorized, onSubmit = store::submit)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdminDictionaryScreen(store: AdminDictionary?, modifier: Modifier, authorized: Boolean) {
    Column(modifier.fillMaxSize().imePadding().testTag("dictionary-screen").padding(horizontal = 16.dp)) {
        if (store == null) {
            Text(stringResource(R.string.dict_denied), Modifier.padding(vertical = 16.dp))
            return@Column
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(store.filterScroll),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DictionaryFilter.entries.forEach { filter ->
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
                    Card(Modifier.fillMaxWidth().testTag("dict-${row.key}")) {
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
