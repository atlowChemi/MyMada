package atlow.chemi.mymada.integrations

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atlow.chemi.mymada.R
import java.text.SimpleDateFormat
import java.util.Date

@Composable
fun ChatScreen(state: ChatModel.State, name: String, changeName: () -> Unit, send: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf("") }
    var sent by rememberSaveable { mutableLongStateOf(state.sent) }
    val list = rememberLazyListState()
    var count by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current
    val font = FontFamily(Font(R.font.opensans_hebrew))
    val fallbackName = stringResource(R.string.user)
    val whatsappMessage = stringResource(R.string.whatsapp_message, name)
    val locale = LocalLocale.current.platformLocale
    val dates = remember(locale) { SimpleDateFormat("dd/MM/yyyy HH:mm:ss", locale) }
    LaunchedEffect(state.sent) { if (sent != state.sent) { draft = ""; sent = state.sent } }
    LaunchedEffect(state.messages.size) {
        if (state.messages.size > count) list.animateScrollToItem(state.messages.size)
        count = state.messages.size
    }
    Column(Modifier.fillMaxSize().padding(8.dp)) {
        LazyColumn(state = list, modifier = Modifier.weight(1f).testTag("chat-messages"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item(key = "change-name") {
                Surface(Modifier.fillMaxWidth().padding(8.dp).clickable(onClick = changeName),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp), shadowElevation = 4.dp,
                    color = colorResource(R.color.White)) {
                    Text(stringResource(R.string.changeName), fontFamily = font, fontSize = 19.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Right,
                        modifier = Modifier.padding(10.dp))
                }
            }
            items(state.messages, key = { it.key }) { message ->
                val action = if (message.whatsApp) Modifier.clickable {
                    val uri = Uri.parse("http://api.whatsapp.com/send").buildUpon()
                        .appendQueryParameter("phone", "+972557249771")
                        .appendQueryParameter("text", whatsappMessage).build()
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    catch (_: ActivityNotFoundException) { Toast.makeText(context, R.string.whatsapp_missing, Toast.LENGTH_SHORT).show() }
                } else Modifier
                Surface(Modifier.fillMaxWidth().then(action), color = colorResource(if (message.sender == "admin" || message.whatsApp) R.color.chatAdmin else R.color.White)) {
                    Column(Modifier.padding(10.dp)) {
                        if (!message.whatsApp) Text(if (message.sender == "admin") stringResource(R.string.admin) else name.ifBlank { fallbackName }, fontFamily = font)
                        Text(if (message.whatsApp) stringResource(R.string.whatsapp_instructions) else message.text, fontFamily = font)
                        if (message.whatsApp) Icon(painterResource(R.drawable.ic_whatsapp), contentDescription = "WhatsApp", modifier = Modifier.size(48.dp), tint = androidx.compose.ui.graphics.Color.Unspecified)
                        Text(message.time?.let { dates.format(Date(it)) }.orEmpty(), fontFamily = font, fontSize = 12.sp)
                    }
                }
            }
        }
        Text(state.seen?.let { stringResource(if (it) R.string.msgSeen else R.string.msgNotSeen) }.orEmpty(),
            fontFamily = font, color = colorResource(R.color.DarkGrey), modifier = Modifier.testTag("chat-seen"))
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            IntegrationField(draft, { draft = it }, enabled = !state.busy, singleLine = true,
                label = stringResource(R.string.mailBT), inputMinHeight = 72.dp,
                modifier = Modifier.weight(1f).testTag("chat-draft"))
            Surface(Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(15.dp), shadowElevation = 4.dp,
                color = colorResource(R.color.ColorNice)) {
                IconButton(onClick = { send(draft) }, enabled = state.ready && !state.busy,
                    modifier = Modifier.width(56.dp).heightIn(min = 60.dp).testTag("chat-send")) {
                    Icon(painterResource(R.drawable.ic_send), contentDescription = stringResource(R.string.send),
                        modifier = Modifier.size(24.dp), tint = androidx.compose.ui.graphics.Color.White)
                }
            }
        }
    }
}
