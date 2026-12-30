package dev.mymada.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

/** Expanded toolbar content. The host keeps its own navigation button and Back handling. */
@Composable
fun SearchTopBar(
    query: String,
    hint: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    enabled: Boolean = true,
    fieldColor: Color = Color.Transparent,
    onSubmit: (String) -> Unit = {},
) {
    val filled = fieldColor != Color.Transparent
    val ink = if (filled) MaterialTheme.colorScheme.onSurface else Color.White
    val accent = if (filled) MaterialTheme.colorScheme.primary else Color.White
    val shape = MaterialTheme.shapes.medium
    val requester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { if (enabled && query.isEmpty()) requester.requestFocus() }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(query, onQueryChange, singleLine = true, enabled = enabled,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .then(if (filled) Modifier.background(fieldColor, shape)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape).padding(horizontal = 12.dp) else Modifier)
                .focusRequester(requester)
                .testTag("search-query").semantics { contentDescription = hint },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = ink),
            cursorBrush = SolidColor(accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); onSubmit(query) }),
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge,
                        color = if (filled) MaterialTheme.colorScheme.onSurfaceVariant else ink, maxLines = 1)
                    field()
                }
            })
        IconButton(onClick = {
            if (query.isEmpty()) onClose() else {
                onQueryChange("")
                requester.requestFocus()
            }
        }, enabled = enabled, modifier = Modifier.testTag("search-clear")) {
            Icon(painterResource(R.drawable.ic_search_close),
                stringResource(if (query.isEmpty()) R.string.close_search else R.string.clear_search), tint = accent)
        }
    }
}
