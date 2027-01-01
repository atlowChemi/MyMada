package atlow.mymadaadmin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.mymada.ui.*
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
    Column(modifier.fillMaxSize().testTag("simulation-screen").imePadding()) {
        AppFilters {
            Simulation.entries.forEach { option ->
                AppFilterChip(stringResource(option.label), mode == option, { mode = option },
                    Modifier.testTag("sim-${option.name}"), enabled = authorized)
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(color = colors.secondaryContainer, shape = shape) {
                Text(stringResource(R.string.simulation_local), Modifier.fillMaxWidth().padding(14.dp))
            }
            if (mode.prefix != null) {
                AppTextField(address, { address = it.take(500) }, stringResource(R.string.sim_address),
                    enabled = authorized, singleLine = true)
                for ((label, value) in listOf(R.string.sim_dispatch to dispatch, R.string.sim_medical to medical)) {
                    val title = stringResource(label)
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    AppMenuRow(value.ifEmpty { stringResource(R.string.sim_choose) }, dev.mymada.ui.R.drawable.ic_pencil,
                        { picker = label }, Modifier.semantics { contentDescription = title }
                        .testTag(if (label == R.string.sim_dispatch) "sim-dispatch" else "sim-medical"),
                        enabled = authorized)
                }
            } else {
                AppTextField(message, {
                    if (mode == Simulation.Administrative) admin = it.take(4000) else free = it.take(4000)
                }, stringResource(R.string.sim_message), Modifier.testTag("sim-message"), enabled = authorized)
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        if (posted == true) AppStatus(stringResource(R.string.sim_posted))
        if (posted == false) TextButton({
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }) { Text(stringResource(R.string.sim_blocked)) }
        AppPrimaryButton(stringResource(R.string.simulation_action),
            onClick = {
                if (canSend) {
                    val time = LocalTime.now().format(DateTimeFormatter.ofPattern("H:mm", Locale.ROOT))
                    // Android can redact four-digit counters as verification codes for listeners.
                    val (title, body) = simulatedCall(mode, address.trim(), dispatch.substringAfter(' ').trim(),
                        medical.substringAfter(' ').trim(), message.trim(), time, Random.nextInt(10, 100))
                    posted = post(context, title, body)
                }
            },
            modifier = Modifier.padding(12.dp).testTag("sim-send"), enabled = canSend)
    }
    if (authorized) picker?.let { label ->
        val resources = LocalResources.current
        val options = remember(label, resources) {
            if (label == R.string.sim_dispatch) resources.getStringArray(R.array.sim_dispatch_names)
                .map { PickerCode(it, it.substringBefore(' '), "dispatch") }
            else MedicalCatalog.codes
        }
        var search by rememberSaveable { mutableStateOf("") }
        var selected by rememberSaveable { mutableStateOf(if (label == R.string.sim_dispatch) dispatch else medical) }
        AlertDialog(onDismissRequest = { picker = null }, containerColor = colors.surfaceContainer,
            title = { Text(stringResource(label), fontWeight = FontWeight.Bold) }, text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                CodePicker(options, search, checked = { it.name == selected },
                    toggle = { selected = it.name }, singleSelect = true) { field ->
                    AppTextField(search, { search = it }, stringResource(R.string.chat_search), field, singleLine = true)
                }
            }
        }, confirmButton = {
            Column {
                AppPrimaryButton(stringResource(R.string.sim_done), {
                    if (label == R.string.sim_dispatch) dispatch = selected else medical = selected
                    picker = null
                }, Modifier.testTag("medical-done"))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton({ selected = "" }, enabled = selected.isNotEmpty(), modifier = Modifier.testTag("medical-clear")) {
                        Text(stringResource(R.string.sim_clear), fontWeight = FontWeight.Bold)
                    }
                    TextButton({ picker = null }) { Text(stringResource(R.string.requests_cancel), fontWeight = FontWeight.Bold) }
                }
            }
        })
    }
}
