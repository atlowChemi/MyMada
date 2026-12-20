package atlow.mymadaadmin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.google.android.gms.tasks.Task
import dev.mymada.common.VitalRange
import org.json.JSONObject

private val bounds = listOf("low", "high")
private val ageLabels = listOf(R.string.vitals_adult, R.string.vitals_child, R.string.vitals_baby)
private val metricLabels = listOf(R.string.vitals_pulse, R.string.vitals_breathing,
    R.string.vitals_systolic, R.string.vitals_diastolic)

internal class AdminVitals(private val call: (String, String, JSONObject?) -> Task<JSONObject>) {
    private var revision by mutableLongStateOf(0)
    private var original by mutableStateOf(emptyMap<String, String>())
    var draft by mutableStateOf(emptyMap<String, String>()); private set
    var busy by mutableStateOf(false); private set
    var notice by mutableStateOf<Int?>(null); private set
    val dirty get() = original != draft
    val editable get() = !busy && revision > 0 && notice != R.string.vitals_conflict
    val canPublish get() = editable && dirty && VitalRange.ages.all { age ->
        VitalRange.metrics.all { valid("$age.$it") }
    }

    fun valid(key: String): Boolean {
        val low = draft["$key.low"]?.toIntOrNull() ?: return false
        val high = draft["$key.high"]?.toIntOrNull() ?: return false
        return low >= 0 && low <= high
    }

    fun edit(key: String, value: String) {
        if (!editable || key !in draft || value.length > 10 || value.any { it !in '0'..'9' }) return
        draft = draft + (key to value)
        notice = null
    }

    fun load() {
        if (busy) return
        busy = true
        call("GET", "/api/vitals", null).addOnCompleteListener { task ->
            busy = false
            if (!task.isSuccessful) return@addOnCompleteListener fail(task.exception)
            try {
                val json = task.result
                val next = json.get("revision").toString().toLong()
                require(next > 0)
                val ranges = json.getJSONObject("ranges")
                require(ranges.length() == VitalRange.ages.size)
                val values = mutableMapOf<String, String>()
                for (age in VitalRange.ages) {
                    val group = ranges.getJSONObject(age)
                    require(group.length() == VitalRange.metrics.size)
                    for (metric in VitalRange.metrics) {
                        val pair = group.getJSONObject(metric)
                        require(pair.length() == 2)
                        fun number(key: String) = (pair.get(key) as Number).toString().toInt()
                        val range = VitalRange(number("low"), number("high"))
                        values["$age.$metric.low"] = range.low.toString()
                        values["$age.$metric.high"] = range.high.toString()
                    }
                }
                revision = next
                original = values
                draft = values
                notice = null
            } catch (_: Exception) { fail(null) }
        }
    }

    fun publish() {
        if (!canPublish) return
        val ranges = JSONObject()
        for (age in VitalRange.ages) {
            val group = JSONObject()
            for (metric in VitalRange.metrics) {
                val pair = JSONObject()
                for (bound in bounds) pair.put(bound, draft.getValue("$age.$metric.$bound").toInt())
                group.put(metric, pair)
            }
            ranges.put(age, group)
        }
        busy = true
        val body = JSONObject().put("revision", revision).put("ranges", ranges)
        call("PUT", "/api/admin/vitals", body).addOnCompleteListener { task ->
            busy = false
            if (!task.isSuccessful || task.result.optLong("revision") != revision + 1)
                return@addOnCompleteListener fail(task.exception)
            revision++
            original = draft
            notice = R.string.vitals_published
        }
    }

    private fun fail(error: Exception?) {
        notice = when ((error as? AdminApiException)?.status) {
            401, 403 -> {
                revision = 0
                original = emptyMap()
                draft = emptyMap()
                R.string.requests_denied
            }
            409 -> R.string.vitals_conflict
            else -> if (notice == R.string.vitals_conflict) R.string.vitals_conflict else R.string.vitals_failed
        }
    }
}

@Composable
internal fun AdminVitalsScreen(store: AdminVitals?, modifier: Modifier, authorized: Boolean) {
    Column(modifier.fillMaxSize().imePadding().padding(16.dp).testTag("vitals-screen")) {
        if (store == null) {
            Text(stringResource(R.string.vitals_denied))
            return@Column
        }
        LaunchedEffect(store) { if (store.draft.isEmpty() && authorized) store.load() }
        var confirm by remember(store) { mutableStateOf(false) }
        if (confirm && authorized && store.canPublish) AlertDialog(
            onDismissRequest = { confirm = false },
            text = { Text(stringResource(R.string.vitals_confirm)) },
            confirmButton = {
                TextButton(onClick = { confirm = false; store.publish() }, modifier = Modifier.testTag("vitals-confirm")) {
                    Text(stringResource(R.string.vitals_publish))
                }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) } })
        if (store.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (store.draft.isNotEmpty()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                VitalRange.ages.forEachIndexed { i, age ->
                    Text(stringResource(ageLabels[i]), Modifier.padding(vertical = 12.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge)
                    VitalRange.metrics.forEachIndexed { j, metric ->
                        val key = "$age.$metric"
                        val valid = store.valid(key)
                        Text(stringResource(metricLabels[j]), style = MaterialTheme.typography.titleMedium)
                        Row(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (bound in bounds) {
                                val field = "$key.$bound"
                                OutlinedTextField(store.draft.getValue(field), { store.edit(field, it) },
                                    modifier = Modifier.weight(1f).testTag(field), singleLine = true,
                                    label = { Text(stringResource(if (bound == "low") R.string.vitals_min else R.string.vitals_max)) },
                                    enabled = authorized && store.editable, isError = !valid,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            }
                        }
                        if (!valid) Text(stringResource(R.string.vitals_invalid), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        store.notice?.let { Text(stringResource(it)) }
        if (store.draft.isEmpty() || store.notice == R.string.vitals_conflict) {
            if (!store.busy && store.notice != R.string.requests_denied)
                Button(onClick = store::load, enabled = authorized, modifier = Modifier.testTag("vitals-reload")) {
                    Text(stringResource(R.string.users_retry))
                }
        } else Button(onClick = { confirm = true }, enabled = authorized && store.canPublish,
            modifier = Modifier.fillMaxWidth().testTag("vitals-publish")) {
            Text(stringResource(R.string.vitals_publish))
        }
    }
}
