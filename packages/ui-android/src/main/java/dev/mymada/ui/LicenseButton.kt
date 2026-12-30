package dev.mymada.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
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
private fun licenseRows(file: String?): List<String>? {
    val assets = LocalContext.current.assets
    val rows by produceState<List<String>?>(null, file) {
        value = withContext(Dispatchers.IO) {
            try {
                if (file == null) assets.list("licenses").orEmpty().filter { it.endsWith(".txt") }
                    .sortedWith(compareBy({ it.startsWith("Google SDK") }, { it }))
                else assets.open("licenses/$file").bufferedReader().use { it.readText().split("\n\n") }
            } catch (_: IOException) { emptyList() }
        }
    }
    return rows
}

@Composable
fun AppLicensesPage(backLabel: String, onBack: () -> Unit) {
    Scaffold(topBar = {
        AppTopBar(stringResource(R.string.open_source_licenses), navigationIcon = {
            AppBackButton(backLabel, Modifier.testTag("back"), onBack)
        })
    }) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
            ExpandableLicenses(Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun ExpandableLicenses(modifier: Modifier) {
    val files = licenseRows(null)
    var expanded by rememberSaveable { mutableStateOf(listOf<String>()) }
    val paragraphs = expanded.associateWith { file -> key(file) { licenseRows(file) } }
    val colors = MaterialTheme.colorScheme
    when {
        files == null -> CircularProgressIndicator()
        files.isEmpty() -> Text(stringResource(R.string.licenses_unavailable))
        else -> LazyColumn(modifier.testTag("license-index"), verticalArrangement = Arrangement.spacedBy(9.dp),
            contentPadding = PaddingValues(vertical = 10.dp)) {
            files.forEach { file ->
                val open = file in expanded
                item(key = file) {
                    val state = stringResource(if (open) R.string.license_expanded else R.string.license_collapsed)
                    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer,
                        border = BorderStroke(1.dp, colors.outlineVariant)) {
                        Column {
                            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) {
                                expanded = if (open) expanded - file else expanded + file
                            }.semantics { stateDescription = state }.padding(14.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text(file.removeSuffix(".txt"), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                                Icon(painterResource(R.drawable.home_next), null,
                                    Modifier.size(20.dp).rotate(if (open == rtl) 90f else -90f), tint = colors.primary)
                            }
                            if (open) Column(Modifier.padding(horizontal = 14.dp).padding(bottom = 8.dp)) {
                                val rows = paragraphs[file]
                                when {
                                    rows == null -> CircularProgressIndicator()
                                    rows.isEmpty() -> Text(stringResource(R.string.licenses_unavailable))
                                    else -> rows.forEach { LicenseParagraph(it) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LicenseParagraph(paragraph: String) {
    Text(paragraph, Modifier.padding(vertical = 6.dp),
        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr))
}

@Composable
private fun LicenseContent(file: String?, index: LazyListState, select: (String) -> Unit) {
    val content = licenseRows(file)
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
            items(content) { LicenseParagraph(it) }
        }
    }
}
