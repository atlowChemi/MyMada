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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import atlow.chemi.mymada.integrations.IntegrationTheme

/** Shared presentation for fragment-hosted content and screen-owned alerts. */
@Composable
internal fun AppDialogContent(title: String?, modifier: Modifier = Modifier,
    actionArrangement: Arrangement.Horizontal = Arrangement.End,
    titleStyle: TextStyle = TextStyle(fontFamily = AppFont, fontSize = 20.sp, lineHeight = 22.sp,
        platformStyle = PlatformTextStyle(includeFontPadding = false)),
    buttons: @Composable RowScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    IntegrationTheme {
    val type = MaterialTheme.typography
    MaterialTheme(typography = type.copy(
        bodyLarge = type.bodyLarge.copy(lineHeight = 19.sp, platformStyle = PlatformTextStyle(includeFontPadding = true)),
        labelLarge = type.labelLarge.copy(fontWeight = FontWeight.Normal, platformStyle = PlatformTextStyle(includeFontPadding = true)),
    )) {
        Surface(modifier) {
            Column {
                if (title != null) Text(title, style = titleStyle,
                    modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 8.dp))
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                    .then(if (title == null) Modifier.padding(top = 24.dp) else Modifier)) { content() }
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = actionArrangement) { buttons() }
            }
        }
    }
    }
}

/** Compose owns this window; callers keep their state, dismissal and action policies. */
@Composable
internal fun AppAlertDialog(onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit,
    title: String? = null, text: @Composable () -> Unit,
    dismissButton: @Composable (() -> Unit)? = null,
    properties: DialogProperties = DialogProperties()) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        AppDialogContent(title, buttons = {
            dismissButton?.invoke()
            confirmButton()
        }) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp), propagateMinConstraints = true) { text() }
        }
    }
}
