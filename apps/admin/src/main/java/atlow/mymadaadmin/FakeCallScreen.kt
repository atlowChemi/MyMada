package atlow.mymadaadmin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.mymada.ui.CodePicker
import dev.mymada.ui.MedicalCatalog
import dev.mymada.ui.PickerCode
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

internal enum class Simulation(val label: Int, val prefix: String? = null) {
    Responder(R.string.sim_responder, "אירוע חדש."),
    Group(R.string.sim_group, "הודעת קבוצת התראה צוות."),
    Crew(R.string.sim_crew, "הודעת צוות."),
    Free(R.string.sim_free),
    Administrative(R.string.sim_admin),
}

// These are the listener's wire markers, independent of the Admin UI language.
internal fun simulatedCall(mode: Simulation, address: String, dispatch: String, medical: String,
    message: String, time: String, number: Int): Pair<String, String> {
    val title = if (mode == Simulation.Administrative) "*הודעה מנהלתית חדשה*" else "*אירוע חדש*"
    val text = mode.prefix?.let {
        "$it $time מונה: $number כתובת: $address. קוד הזנקה: $dispatch. קוד רפואי: $medical."
    } ?: message
    return "$title$time" to text
}

private fun postSimulation(context: Context, title: String, body: String): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java)
    val channel = "FakeCall"
    manager.createNotificationChannel(NotificationChannel(channel, context.getString(R.string.fake_call),
        NotificationManager.IMPORTANCE_DEFAULT))
    if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(channel).importance == NotificationManager.IMPORTANCE_NONE ||
        (android.os.Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED)) return false
    return try {
        manager.notify(channel, System.currentTimeMillis().toInt(), Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.fake_call).setContentTitle(title).setContentText(body)
            .setSubText(context.getString(R.string.fake_call))
            .setStyle(Notification.BigTextStyle().bigText(body)).build())
        true
    } catch (_: SecurityException) { false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FakeCallScreen(modifier: Modifier, authorized: Boolean,
    post: (Context, String, String) -> Boolean = ::postSimulation) {
    val context = LocalContext.current
    var mode by rememberSaveable { mutableStateOf(Simulation.Responder) }
    var address by rememberSaveable { mutableStateOf("") }
    var dispatch by rememberSaveable { mutableStateOf("") }
    var medical by rememberSaveable { mutableStateOf("") }
    var free by rememberSaveable { mutableStateOf("") }
    var admin by rememberSaveable { mutableStateOf("") }
    var picker by rememberSaveable { mutableStateOf<Int?>(null) }
    var posted by remember(mode, address, dispatch, medical, free, admin) { mutableStateOf<Boolean?>(null) }
    val message = if (mode == Simulation.Administrative) admin else free
    val canSend = authorized && (mode.prefix != null || message.isNotBlank())
    val shape = MaterialTheme.shapes.medium
    val colors = MaterialTheme.colorScheme
    val outline = colors.outline
    val fieldColors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = outline)
    var actionHeight by remember { mutableIntStateOf(0) }
    Box(modifier.fillMaxSize().testTag("simulation-screen").imePadding().padding(16.dp)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(bottom = with(LocalDensity.current) { actionHeight.toDp() } + 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Simulation.entries.forEach { option ->
                    val selected = mode == option
                    FilterChip(selected, { mode = option }, enabled = authorized, shape = shape,
                        border = BorderStroke(1.dp, if (selected) colors.primary else outline),
                        colors = FilterChipDefaults.filterChipColors(
                            labelColor = colors.onSurfaceVariant,
                            selectedContainerColor = colors.primary.copy(alpha = 0.09f),
                            selectedLabelColor = colors.primary),
                        label = { Text(stringResource(option.label)) })
                }
            }
            if (mode.prefix != null) {
                OutlinedTextField(address, { address = it.take(500) }, Modifier.fillMaxWidth(), enabled = authorized,
                    shape = shape, colors = fieldColors,
                    label = { Text(stringResource(R.string.sim_address)) })
                for ((label, value) in listOf(R.string.sim_dispatch to dispatch, R.string.sim_medical to medical)) {
                    OutlinedButton({ picker = label }, Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .testTag(if (label == R.string.sim_dispatch) "sim-dispatch" else "sim-medical"),
                        enabled = authorized, shape = shape, border = BorderStroke(1.dp, outline),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurfaceVariant),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(label), style = if (value.isEmpty()) MaterialTheme.typography.bodyLarge
                                else MaterialTheme.typography.bodySmall)
                            if (value.isNotEmpty()) Text(value, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                        }
                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = picker == label)
                    }
                }
            } else {
                OutlinedTextField(message, {
                    if (mode == Simulation.Administrative) admin = it.take(4000) else free = it.take(4000)
                }, Modifier.fillMaxWidth(), enabled = authorized, minLines = 3, shape = shape, colors = fieldColors,
                    label = { Text(stringResource(R.string.sim_message)) })
            }
            if (posted == true) Text(stringResource(R.string.sim_posted))
            if (posted == false) TextButton({
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }) { Text(stringResource(R.string.sim_blocked)) }
        }
        ExtendedFloatingActionButton(
            onClick = {
                if (canSend) {
                    val time = LocalTime.now().format(DateTimeFormatter.ofPattern("H:mm", Locale.ROOT))
                    val (title, body) = simulatedCall(mode, address.trim(), dispatch.substringAfter(' ').trim(),
                        medical.substringAfter(' ').trim(), message.trim(), time, Random.nextInt(10, 10000))
                    posted = post(context, title, body)
                }
            },
            modifier = Modifier.align(Alignment.BottomEnd).onSizeChanged { actionHeight = it.height }
                .testTag("sim-send").semantics { if (!canSend) disabled() },
            containerColor = if (canSend) colors.primaryContainer else colors.surfaceVariant,
            contentColor = if (canSend) colors.onPrimaryContainer else colors.onSurfaceVariant,
        ) {
            Text(stringResource(R.string.sim_send))
            Spacer(Modifier.width(12.dp))
            Icon(painterResource(dev.mymada.ui.R.drawable.ic_send), contentDescription = null)
        }
    }
    picker?.let { label ->
        val resources = LocalResources.current
        val options = remember(label, resources) {
            if (label == R.string.sim_dispatch) resources.getStringArray(R.array.sim_dispatch_names)
                .map { PickerCode(it, it.substringBefore(' '), "dispatch") }
            else MedicalCatalog.codes
        }
        var search by rememberSaveable { mutableStateOf("") }
        var selected by rememberSaveable { mutableStateOf(if (label == R.string.sim_dispatch) dispatch else medical) }
        AlertDialog(onDismissRequest = { picker = null }, title = { Text(stringResource(label)) }, text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                CodePicker(options, search, checked = { it.name == selected },
                    toggle = { selected = if (selected == it.name) "" else it.name }) { field ->
                    OutlinedTextField(search, { search = it }, field, singleLine = true, shape = shape, colors = fieldColors,
                        label = { Text(stringResource(R.string.chat_search)) })
                }
            }
        }, confirmButton = { TextButton({
            if (label == R.string.sim_dispatch) dispatch = selected else medical = selected
            picker = null
        }, Modifier.testTag("medical-done"), enabled = authorized) { Text(stringResource(R.string.sim_done)) } },
            dismissButton = { TextButton({ picker = null }) { Text(stringResource(R.string.requests_cancel)) } })
    }
}
