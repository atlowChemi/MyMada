package atlow.chemi.mymada.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.activity.ComponentDialog
import androidx.fragment.app.DialogFragment
import atlow.chemi.mymada.R
import atlow.chemi.mymada.fragments.fragmentContent
import atlow.chemi.mymada.integrations.IntegrationTheme

/** Shared presentation for fragment-hosted content and screen-owned alerts. */
@Composable
internal fun AppDialogContent(title: String?, modifier: Modifier = Modifier,
    scrollContent: Boolean = true,
    bodyTopPadding: Dp = if (title == null) 24.dp else 0.dp,
    actionArrangement: Arrangement.Horizontal = Arrangement.End,
    titleStyle: TextStyle = TextStyle(fontFamily = AppFont, fontSize = 20.sp, lineHeight = 22.sp,
        platformStyle = PlatformTextStyle(includeFontPadding = false)),
    buttons: (@Composable RowScope.() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    IntegrationTheme {
    val type = MaterialTheme.typography
    MaterialTheme(typography = type.copy(
        bodyLarge = type.bodyLarge.copy(lineHeight = 19.sp, platformStyle = PlatformTextStyle(includeFontPadding = true)),
        labelLarge = type.labelLarge.copy(fontWeight = FontWeight.Normal, platformStyle = PlatformTextStyle(includeFontPadding = true)),
    )) {
        Surface(modifier.semantics { testTagsAsResourceId = true }) {
            Column {
                if (title != null) Text(title, style = titleStyle,
                    modifier = Modifier.fillMaxWidth().testTag("dialog-title").padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 8.dp))
                Column(Modifier.weight(1f, fill = false)
                    .then(if (scrollContent) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(top = bodyTopPadding)) { content() }
                if (buttons != null) AppDialogActions(actionArrangement, buttons)
            }
        }
    }
    }
}

/** Shared actions can also sit alongside a specialized body, such as the landscape clock. */
@Composable
internal fun AppDialogActions(actionArrangement: Arrangement.Horizontal = Arrangement.End,
    buttons: @Composable RowScope.() -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = actionArrangement) { buttons() }
}

/** FragmentManager retains identity/state; ComponentDialog supplies only the window. */
internal fun DialogFragment.composeDialog(id: Int = R.id.compose_app_dialog,
    content: @Composable () -> Unit): android.app.Dialog =
    ComponentDialog(requireContext(), R.style.AlertDialogStyle).apply {
        setContentView(fragmentContent(id, content))
    }

@Composable
internal fun AppDialogButton(label: Int, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) {
        Text(stringResource(label))
    }
}

/** Compose owns this window; callers keep their state, dismissal and action policies. */
@Composable
internal fun AppAlertDialog(onDismissRequest: () -> Unit, confirmButton: @Composable (() -> Unit)? = null,
    title: String? = null, text: @Composable () -> Unit,
    dismissButton: @Composable (() -> Unit)? = null,
    properties: DialogProperties = DialogProperties()) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        AppDialogContent(title, buttons = if (confirmButton == null && dismissButton == null) null else {{
            dismissButton?.invoke()
            confirmButton?.invoke()
        }}) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp)
                .padding(bottom = if (confirmButton == null && dismissButton == null) 24.dp else 0.dp),
                propagateMinConstraints = true) { text() }
        }
    }
}
