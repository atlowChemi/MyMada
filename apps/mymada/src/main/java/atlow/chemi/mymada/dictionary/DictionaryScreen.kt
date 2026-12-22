package atlow.chemi.mymada.dictionary

import android.content.DialogInterface
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import atlow.chemi.mymada.tools.ToolAnalytics
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import atlow.chemi.mymada.R
import atlow.chemi.mymada.integrations.SdkAnalytics
import atlow.chemi.mymada.ui.*
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout

@Composable
internal fun DictionaryScreen(model: DictionaryModel, query: String, addRequest: Int) {
    // Strings keep editor/details restorable without a parcelable document schema.
    var key by rememberSaveable { mutableStateOf("") }
    var originalName by rememberSaveable { mutableStateOf("") }
    var originalDefinition by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var definition by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf("") }
    var suggestionId by rememberSaveable { mutableStateOf<String?>(null) }
    var commandId by rememberSaveable { mutableStateOf<String?>(null) }
    var editorId by rememberSaveable { mutableStateOf("") }
    var editName by rememberSaveable { mutableStateOf("") }
    var editDefinition by rememberSaveable { mutableStateOf("") }
    var handledAdd by remember { mutableIntStateOf(addRequest) }
    val view = LocalView.current
    val matches = remember(model.entries, query) { dictionarySearch(model.entries, query) }
    val matchCount by rememberUpdatedState(matches.size)
    // The initial (possibly restored) query and opening a result both consume the search.
    var consumed by remember { mutableStateOf(query) }
    LaunchedEffect(query, mode) {
        if (query.isBlank() || mode.isNotEmpty()) consumed = query
        if (query.equals(consumed, ignoreCase = true)) return@LaunchedEffect
        kotlinx.coroutines.delay(2_000)
        if (mode.isNotEmpty() || !view.isShown) return@LaunchedEffect
        consumed = query
        SdkAnalytics.event(view.context, "dictionary_search", Bundle().apply {
            putString("result", model.searchResult(matchCount))
            putString("reason", model.searchReason())
        })
    }
    LaunchedEffect(addRequest) {
        if (handledAdd != addRequest) {
            handledAdd = addRequest
            model.cancelEditor()
            model.clearWriteError()
            key = model.newKey()
            editorId = java.util.UUID.randomUUID().toString()
            suggestionId = null; commandId = null
            name = ""; definition = ""; mode = "add"
        }
    }
    LaunchedEffect(model.success) {
        if (model.success != null) {
            val edited = model.submittedEdit
            if (model.success == key) mode = ""
            Snackbar.make(view, if (edited) R.string.successEditWord else R.string.successAddWord, Snackbar.LENGTH_LONG)
                .setTextColor(android.graphics.Color.WHITE).show()
            model.consumeSuccess()
        }
    }
    LaunchedEffect(mode, key) {
        if (mode == "load-edit") {
            var active = true
            val requestedKey = key
            val requestedEditor = editorId
            try {
                model.pending(key) { proposal, error ->
                    if (active && mode == "load-edit" && key == requestedKey && editorId == requestedEditor) {
                        if (error != null) mode = "edit-error"
                        else {
                            name = proposal?.name ?: originalName
                            definition = proposal?.definition ?: originalDefinition
                            editName = name; editDefinition = definition
                            suggestionId = proposal?.suggestionId
                            commandId = proposal?.commandId
                            mode = "edit"
                        }
                    }
                }
                kotlinx.coroutines.awaitCancellation()
            } finally { active = false }
        }
    }
    atlow.chemi.mymada.ui.AppTheme {
        Column(Modifier.fillMaxSize()) {
            model.rejected?.let {
                val message = if (it.reason == "suggestion_conflict") R.string.dictionary_conflict else R.string.dictionary_rejected
                Text(stringResource(message, it.name), Modifier.padding(8.dp), color = Color.Black)
            }
            val status = when {
                model.readError -> R.string.dictionary_read_error
                model.loading -> R.string.dictionary_loading
                model.cached -> R.string.dictionary_cached
                else -> null
            }
            if (status != null) Text(stringResource(status), Modifier.padding(8.dp), color = Color.Black)
            if (model.readError) TextButton(onClick = model::retry) { Text(stringResource(R.string.retry)) }
            LazyColumn(Modifier.weight(1f)) {
                items(matches, key = { it.key }) { entry ->
                    Column(Modifier.fillMaxWidth().background(Color.White).clickable {
                        model.clearWriteError()
                        key = entry.key; originalName = entry.name; originalDefinition = entry.definition
                        name = entry.name; definition = entry.definition; mode = "details"
                        ToolAnalytics.dictionaryOpened(view.context, entry.key, searched = query.isNotBlank())
                    }.semantics(mergeDescendants = true) { text = AnnotatedString(entry.name) }) {
                        AndroidView(factory = { context ->
                            AppCompatTextView(context).apply {
                                textSize = 16f
                                setTypeface(androidx.core.content.res.ResourcesCompat.getFont(context, dev.mymada.ui.R.font.opensans_hebrew), Typeface.BOLD)
                                setTextColor(android.graphics.Color.BLACK)
                                gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
                                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            }
                        }, update = { it.text = entry.name }, modifier = Modifier.fillMaxWidth()
                            .padding(start = 32.dp, end = 24.dp, top = 8.dp).heightIn(min = 48.dp))
                        Box(Modifier.fillMaxWidth().height(1.dp).background(colorResource(R.color.GreyNav)))
                    }
                }
            }
        }
        if (mode == "details") DictionaryDetails(originalName, originalDefinition, {
            editorId = java.util.UUID.randomUUID().toString()
            mode = "load-edit"
        }, { mode = "" })
        if (mode in listOf("add", "edit", "load-edit", "edit-error")) DictionaryEditor(mode != "add", name, definition,
            editName, editDefinition, model.sending || mode == "load-edit", model.writeError || mode == "edit-error",
            lookupFailed = mode == "edit-error",
            loading = mode == "load-edit",
            { name = it }, { definition = it }, { model.cancelEditor(); mode = "" }) {
            if (mode == "edit-error") mode = "load-edit"
            else model.submit(key, if (mode == "edit") DictionaryEntry(key, originalName, originalDefinition) else null,
                name, definition, DictionaryProposal(name, definition, suggestionId, commandId, editorId))
        }
    }
}

/** Details and editors share the app dialog; native fields retain their input/IME behavior. */
@Composable
private fun DictionaryDetails(name: String, definition: String, edit: () -> Unit, dismiss: () -> Unit) {
    AppAlertDialog(onDismissRequest = dismiss, title = name,
        text = { Text(definition) },
        confirmButton = { AppDialogButton(R.string.editDictionary, "dialog-positive", onClick = edit) },
        dismissButton = { AppDialogButton(R.string.close, "dialog-neutral", onClick = dismiss) })
}

@Composable
private fun DictionaryEditor(edit: Boolean, name: String, definition: String, originalName: String,
    originalDefinition: String, sending: Boolean, failed: Boolean, lookupFailed: Boolean, loading: Boolean, onName: (String) -> Unit,
    onDefinition: (String) -> Unit, dismiss: () -> Unit, submit: () -> Unit) {
    var nameError by rememberSaveable { mutableIntStateOf(0) }
    var definitionError by rememberSaveable { mutableIntStateOf(0) }
    val currentName by rememberUpdatedState(onName)
    val currentDefinition by rememberUpdatedState(onDefinition)
    val pendingText = stringResource(if (loading) R.string.dictionary_pending else R.string.dictionary_saving)
    val failureText = stringResource(when {
        lookupFailed -> R.string.dictionary_pending_error
        else -> R.string.dictionary_write_error
    })
    val resources = androidx.compose.ui.platform.LocalResources.current
    AppAlertDialog(onDismissRequest = dismiss,
        title = stringResource(if (edit) R.string.dictionary_edit_title else R.string.dictionary_add_title),
        dismissButton = { AppDialogButton(R.string.ret, "dialog-negative", onClick = dismiss) },
        confirmButton = {
            AppDialogButton(if (edit) R.string.save else R.string.add, "dialog-positive", enabled = !sending) {
                if (lookupFailed) { submit(); return@AppDialogButton }
                val n = name.trim(); val d = definition.trim()
                val unchanged = edit && n == originalName && d == originalDefinition
                nameError = when { n.isEmpty() -> R.string.dictionary_term_required; unchanged -> R.string.dictionary_term_unchanged; else -> 0 }
                definitionError = when { d.isEmpty() -> R.string.dictionary_definition_required; unchanged -> R.string.dictionary_definition_unchanged; else -> 0 }
                if (nameError == 0 && definitionError == 0) {
                    if (!dictionaryTextValid(n, d)) definitionError = R.string.dictionary_invalid
                    else submit()
                }
            }
        }, text = {
        AndroidView(factory = { context ->
        val content = dictionaryFields(context)
        val term = content.findViewById<EditText>(R.id.wordName)
        val meaning = content.findViewById<EditText>(R.id.wordDefinition)
        val termLayout = content.findViewById<TextInputLayout>(R.id.nameTil)
        val meaningLayout = content.findViewById<TextInputLayout>(R.id.definitionTil)
        // Native FontsOverride replaced DEFAULT/MONOSPACE with this asset globally.
        val font = Typeface.createFromAsset(context.assets, "fonts/opensanshebrew.ttf")
        term.typeface = font
        meaning.typeface = font
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            term.setLocalePreferredLineHeightForMinimumUsed(false)
            meaning.setLocalePreferredLineHeightForMinimumUsed(false)
        }
        termLayout.typeface = font
        meaningLayout.typeface = font
        term.setText(name); meaning.setText(definition)
        term.doAfterTextChanged { currentName(it.toString()) }
        meaning.doAfterTextChanged { currentDefinition(it.toString()) }
        content
        }, update = { content ->
            val term = content.findViewById<EditText>(R.id.wordName)
            val meaning = content.findViewById<EditText>(R.id.wordDefinition)
            val termLayout = content.findViewById<TextInputLayout>(R.id.nameTil)
            val meaningLayout = content.findViewById<TextInputLayout>(R.id.definitionTil)
            if (term.text.toString() != name) term.setText(name)
            if (meaning.text.toString() != definition) meaning.setText(definition)
            term.isEnabled = !sending && !lookupFailed
            meaning.isEnabled = !sending && !lookupFailed
            termLayout.error = nameError.takeIf { it != 0 }?.let(resources::getString)
            meaningLayout.error = definitionError.takeIf { it != 0 }?.let(resources::getString)
            for (layout in listOf(termLayout, meaningLayout)) {
                layout.isErrorEnabled = layout.error != null
                // Material's new caption top inset was absent from the published dialog.
                val caption = layout.findViewById<TextView>(com.google.android.material.R.id.textinput_error)
                caption?.apply {
                    typeface = androidx.core.content.res.ResourcesCompat.getFont(content.context, dev.mymada.ui.R.font.opensans_hebrew)
                    if (android.os.Build.VERSION.SDK_INT >= 35) setLocalePreferredLineHeightForMinimumUsed(false)
                }
                layout.isExpandedHintEnabled = layout.error == null
                ((caption?.parent as? android.view.View)?.parent as? android.view.View)?.let { area ->
                    area.setPaddingRelative(area.paddingStart, 0, area.paddingEnd, area.paddingBottom)
                }
            }
        meaningLayout.helperText = when {
            sending -> pendingText
            failed -> failureText
            else -> null
        }
        }, modifier = Modifier.fillMaxWidth())
    })
}

/** Native editors keep IME/error behavior; Compose owns the dialog and its lifetime. */
internal fun dictionaryFields(context: android.content.Context) =
    android.widget.LinearLayout(context).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        layoutDirection = android.view.View.LAYOUT_DIRECTION_LTR
        for ((layoutId, editId, hint) in listOf(
            Triple(R.id.nameTil, R.id.wordName, R.string.wordName),
            Triple(R.id.definitionTil, R.id.wordDefinition, R.string.wordDefinition))) {
            addView(TextInputLayout(context).apply {
                id = layoutId
                addView(atlow.chemi.mymada.helpers.FixedTextInputEditText(context).apply {
                    id = editId
                    gravity = android.view.Gravity.START
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or
                        if (editId == R.id.wordDefinition) android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
                    setLines(if (editId == R.id.wordDefinition) 5 else 1)
                    setSingleLine(true)
                    setHint(hint)
                }, android.widget.LinearLayout.LayoutParams(-1, -2))
            }, android.widget.LinearLayout.LayoutParams(-1, -2))
        }
    }
