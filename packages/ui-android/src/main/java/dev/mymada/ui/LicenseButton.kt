package dev.mymada.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
fun LicenseButton(
    button: @Composable (title: String, open: () -> Unit) -> Unit = { title, open ->
        Button(onClick = open, modifier = Modifier.testTag("licenses")) { Text(title) }
    },
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.open_source_licenses)
    button(title) { open = true }
    if (!open) return

    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val index = rememberLazyListState()
    fun back() { if (selected == null) open = false else selected = null }
    Dialog(onDismissRequest = ::back) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(16.dp)) {
                val file = selected
                Text(file?.removeSuffix(".txt") ?: title, style = MaterialTheme.typography.titleMedium)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    key(file) { LicenseContent(file, index) { selected = it } }
                }
                TextButton(onClick = ::back, modifier = Modifier.testTag("licenses-back")) {
                    Text(stringResource(if (file == null) R.string.licenses_close else R.string.licenses_back),
                        color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun LicenseContent(file: String?, index: LazyListState, select: (String) -> Unit) {
    val assets = LocalContext.current.assets
    val rows by produceState<List<String>?>(null) {
        value = withContext(Dispatchers.IO) {
            try {
                if (file == null) assets.list("licenses").orEmpty().filter { it.endsWith(".txt") }
                    .sortedWith(compareBy({ it.startsWith("Google SDK") }, { it }))
                else assets.open("licenses/$file").bufferedReader().use { it.readText().split("\n\n") }
            } catch (_: IOException) { emptyList() }
        }
    }
    val content = rows
    when {
        content == null -> CircularProgressIndicator()
        content.isEmpty() -> Text(stringResource(R.string.licenses_unavailable))
        file == null -> LazyColumn(Modifier.testTag("license-index"), state = index) {
            items(content) { name ->
                ListItem(headlineContent = { Text(name.removeSuffix(".txt")) },
                    modifier = Modifier.clickable(role = Role.Button) { select(name) })
            }
        }
        else -> LazyColumn(Modifier.testTag("license-text")) {
            items(content) { paragraph ->
                Text(paragraph, Modifier.padding(vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr))
            }
        }
    }
}
