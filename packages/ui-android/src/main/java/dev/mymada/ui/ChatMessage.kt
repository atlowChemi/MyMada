package dev.mymada.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ChatMessage(sender: String, text: String, status: String, color: Color, modifier: Modifier = Modifier,
    senderColor: Color = Color.Unspecified, textColor: Color = Color.Unspecified, statusColor: Color = Color.Unspecified) {
    Surface(modifier.fillMaxWidth(), color = color) {
        Column(Modifier.padding(10.dp)) {
            Text(sender, color = senderColor, fontFamily = AppFont, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(text, color = textColor, fontFamily = AppFont, fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp))
            Text(status, color = statusColor, fontFamily = AppFont, fontSize = 12.sp)
        }
    }
}

@Composable
fun ChatBubble(sender: String, text: String, status: String, outgoing: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val corners = MaterialTheme.shapes.medium
    val tail = CornerSize(3.dp)
    val shape = if (outgoing) corners.copy(bottomStart = tail) else corners.copy(bottomEnd = tail)
    val inset = if (outgoing) Modifier.padding(end = 36.dp) else Modifier.padding(start = 36.dp)
    Box(Modifier.fillMaxWidth().then(inset),
        contentAlignment = if (outgoing) Alignment.CenterStart else Alignment.CenterEnd) {
        ChatMessage(sender, text, status, if (outgoing) colors.primaryContainer else colors.surfaceContainer,
            modifier.width(IntrinsicSize.Max).clip(shape)
                .then(if (outgoing) Modifier else Modifier.border(1.dp, colors.outlineVariant, shape)),
            senderColor = colors.primary, textColor = colors.onSurface, statusColor = colors.onSurfaceVariant)
    }
}

@Composable
fun ChatComposer(draft: String, edit: (String) -> Unit, send: () -> Unit, hint: String, sendLabel: String,
    enabled: Boolean, canSend: Boolean, fieldModifier: Modifier = Modifier, sendModifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val action = LocalAppAccents.current.action
    Row(Modifier.padding(vertical = 10.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(draft, edit, enabled = enabled, placeholder = { Text(hint) }, maxLines = 4,
            shape = MaterialTheme.shapes.medium,
            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = colors.surfaceContainer,
                focusedContainerColor = colors.surfaceContainer, unfocusedBorderColor = colors.outlineVariant),
            modifier = fieldModifier.weight(1f).fillMaxHeight().semantics { contentDescription = hint })
        FilledIconButton(onClick = send, enabled = enabled && canSend && draft.isNotBlank(),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = action, contentColor = Color.White,
                disabledContainerColor = action.copy(alpha = .6f), disabledContentColor = Color.White),
            shape = MaterialTheme.shapes.medium, modifier = sendModifier.width(56.dp).fillMaxHeight()) {
            Icon(painterResource(R.drawable.ic_send), sendLabel)
        }
    }
}
