package dev.mymada.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*

/** Keep detection in actions and playback above navigation, independent of scrolling content. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
    )
}

@Composable
fun AppBackButton(label: String, onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(painterResource(R.drawable.ic_back), contentDescription = label)
    }
}

@Composable
fun AppNavigationBar(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    persistentControls: @Composable () -> Unit = {},
    icon: @Composable (Int) -> Unit,
) {
    require(labels.size == 4 && selectedIndex in labels.indices)
    Column(modifier) {
        persistentControls()
        NavigationBar {
            labels.forEachIndexed { index, label ->
                NavigationBarItem(
                    selected = index == selectedIndex,
                    onClick = { onSelect(index) },
                    icon = { icon(index) },
                    label = { Text(label) },
                )
            }
        }
    }
}

@Composable
fun AppActionCard(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    enabled: Boolean = true,
) {
    Card(
        onClick = onClick,
        modifier = modifier.heightIn(min = AppSpacing.minimumTarget),
        enabled = enabled,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.padding(AppSpacing.large), verticalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            supportingText?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
fun AppTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange, label = { Text(label) },
        modifier = modifier.fillMaxWidth().semantics { if (error != null) error(error) },
        enabled = enabled, isError = error != null,
        supportingText = error?.let { { Text(it) } },
    )
}

@Composable
fun AppConfirmation(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { Button(onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismissLabel) } },
    )
}

@Composable
fun AppStatus(message: String, modifier: Modifier = Modifier, isError: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.medium,
        color = if (isError) colors.errorContainer else colors.primaryContainer,
    ) {
        Text(message, Modifier.padding(AppSpacing.medium))
    }
}

/** The host owns rows, filters and errors. A null callback disables both refresh paths. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRefreshList(
    refreshing: Boolean,
    refreshLabel: String,
    onRefresh: (() -> Unit)?,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val refresh = rememberUpdatedState(onRefresh?.takeUnless { refreshing })
    val pull = rememberPullToRefreshState()
    Box(modifier.pullToRefresh(
        isRefreshing = refreshing, state = pull, enabled = refresh.value != null,
        onRefresh = { refresh.value?.invoke() },
    )) {
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize().semantics {
                if (refresh.value != null) customActions = listOf(CustomAccessibilityAction(refreshLabel) {
                    refresh.value?.let { it(); true } ?: false
                })
            },
            contentPadding = PaddingValues(AppSpacing.large),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.small),
            content = content,
        )
        if (onRefresh != null) PullToRefreshDefaults.Indicator(
            state = pull, isRefreshing = refreshing, modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}
