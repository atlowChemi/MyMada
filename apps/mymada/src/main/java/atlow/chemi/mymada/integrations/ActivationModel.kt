package atlow.chemi.mymada.integrations

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import atlow.chemi.mymada.R
import com.google.android.gms.tasks.Task
import java.util.UUID

/** Small SDK seam for deterministic failure/acknowledgement tests; no test switches in release UI. */
interface ActivationBackend {
    val queuesOffline: Boolean get() = false
    fun refresh() {}
    fun observe(changed: () -> Unit): java.io.Closeable = java.io.Closeable {}
    fun token(): Task<String>
    fun request(payload: Map<String, Any>): Task<String>
    fun activate(key: String, code: String): Task<ActivationContract.Result>
    fun history(): Task<List<AccessRequest>>
    fun redeemLink(key: String, token: String): Task<ActivationContract.Result>
}

/** Own pending SDK work across rotation without retaining a window or repeating a request. */
class ActivationModel(application: Application) : AndroidViewModel(application) {
    companion object {
        /** Allows cold-entry instrumentation to inject before onCreate consumes an intent. */
        internal var backendFactory: (Application) -> ActivationBackend = ::SyncActivationBackend
    }
    internal var backend: ActivationBackend = backendFactory(application)
    data class State(val busy: Boolean = false, val message: Int = 0, val activated: Boolean = false, val code: String = "")
    val state = MutableLiveData(State())
    val requests = MutableLiveData<List<AccessRequest>>(emptyList())
    private val preferences = application.getSharedPreferences("Settings", 0)
    private var handledEntry: Pair<String?, String?>? = null
    private val pendingEntries = ArrayDeque<Pair<String?, String?>>()
    private val pendingLinks = ArrayDeque<String>()
    private val handledLinks = mutableSetOf<String>()
    private var historyLoading = false
    private var historyRequested = false
    private var revision = 0
    private var observation: java.io.Closeable? = null
    private val queuedRequests = mutableSetOf<String>()

    fun watchHistory() {
        if (observation == null) observation = backend.observe { loadHistory(false) }
        loadHistory()
    }
    override fun onCleared() { observation?.close() }

    fun dismiss() { state.value = State(); nextEntry() }
    fun enter(code: String?, key: String?) {
        val entry = code to key
        if (handledEntry == entry || entry in pendingEntries) return
        pendingEntries.addLast(entry)
        nextEntry()
    }
    private fun nextEntry() {
        if (state.value?.busy == true || state.value?.message != 0) return
        if (pendingLinks.isNotEmpty()) { redeemLink(pendingLinks.removeFirst()); return }
        if (pendingEntries.isEmpty()) return
        val entry = pendingEntries.removeFirst()
        handledEntry = entry
        activate(entry.first, entry.second)
    }

    fun submit(code: String) {
        if (state.value?.busy == true) return
        revision++
        if (code.length < 4) state.value = State(message = R.string.activationCodeIncomplete)
        else activate(code, null)
    }

    fun activate(code: String?, suppliedKey: String?) {
        if (state.value?.busy == true) return
        revision++
        val key = suppliedKey?.takeIf { it.isNotEmpty() } ?: preferences.getString(ActivationContract.REQUEST_KEY, "").orEmpty()
        if (!ActivationContract.validCode(code)) { state.value = State(message = R.string.codeBad); return }
        if (!ActivationContract.validRequestId(key)) { state.value = State(message = R.string.codeNotExist); return }
        state.value = State(busy = true)
        Submission.ACTIVATION_REDEEM.record(getApplication(), SubmissionResult.ATTEMPTED)
        completeActivation(backend.activate(key, code!!), code)
    }

    fun enterLink(value: String, retry: Boolean = false) {
        if (retry && state.value?.busy != true) handledLinks.remove(value)
        if (!handledLinks.add(value)) return
        pendingLinks.addLast(value)
        nextEntry()
    }

    private fun redeemLink(value: String) {
        val link = ActivationLink.parse(value, atlow.chemi.mymada.BuildConfig.BACKEND_URL)
        if (link == null) { state.value = State(message = R.string.codeBad); return }
        state.value = State(busy = true)
        revision++
        Submission.ACTIVATION_REDEEM.record(getApplication(), SubmissionResult.ATTEMPTED)
        completeActivation(backend.redeemLink(link.first, link.second), "")
    }

    private fun completeActivation(result: Task<ActivationContract.Result>, code: String) {
        result.addOnCompleteListener { task ->
            Submission.ACTIVATION_REDEEM.record(getApplication(), when {
                !task.isSuccessful -> SubmissionResult.FAILED
                task.result == ActivationContract.Result.READY -> SubmissionResult.ACKNOWLEDGED
                else -> SubmissionResult.REJECTED
            })
            if (!task.isSuccessful) state.value = State(message = R.string.emailBad)
            else when (task.result) {
                ActivationContract.Result.READY -> {
                    // Only an authenticated server acknowledgement grants permanent local access.
                    preferences.edit().putBoolean("realM", true).apply()
                    state.value = State(message = R.string.codeGood, activated = true)
                }
                ActivationContract.Result.USED -> state.value = State(message = R.string.codeUsed, code = code)
                ActivationContract.Result.NOT_ALLOWED -> state.value = State(message = R.string.codeNotAllowed, code = code)
                else -> state.value = State(message = R.string.codeBad)
            }
            if (historyRequested) loadHistory()
        }
    }

    fun request(email: String, name: String, reason: String) {
        if (state.value?.busy == true) return
        revision++
        // Persist the same submission ID across uncertain acknowledgements/process restarts.
        val fields = listOf(email.trim(), name.trim(), reason.trim())
        val fingerprint = org.json.JSONArray(fields).toString()
        val id = if (preferences.getString("accessSubmission", null) == fingerprint)
            preferences.getString("accessSubmissionId", null) ?: UUID.randomUUID().toString()
        else UUID.randomUUID().toString()
        val payload = try { ActivationContract.request(id, email, name, reason) }
        catch (_: IllegalArgumentException) { state.value = State(message = R.string.accessInvalidRequest); return }
        if (!preferences.edit().putString("accessSubmission", fingerprint).putString("accessSubmissionId", id).commit()) {
            state.value = State(message = R.string.emailBad); return
        }
        state.value = State(busy = true)
        Submission.ACTIVATION_REQUEST.record(getApplication(), SubmissionResult.ATTEMPTED)
        backend.token().onSuccessTask {
            backend.request(payload)
        }.addOnCompleteListener { task ->
            if (task.isSuccessful) {
                if (backend.queuesOffline) queuedRequests += task.result
                Submission.ACTIVATION_REQUEST.record(getApplication(),
                    if (backend.queuesOffline) SubmissionResult.QUEUED else SubmissionResult.ACKNOWLEDGED)
                preferences.edit().putString(ActivationContract.REQUEST_KEY, task.result)
                    .remove("accessSubmission").remove("accessSubmissionId").apply()
                state.value = State(message = if (backend.queuesOffline) R.string.accessQueued else R.string.requestGood)
                loadHistory()
            } else {
                val error = task.exception as? AccessApiException
                Submission.ACTIVATION_REQUEST.record(getApplication(),
                    if (error?.error == "active_request_exists") SubmissionResult.REJECTED else SubmissionResult.FAILED)
                if (error?.error == "active_request_exists" && error.request != null) {
                    preferences.edit().remove("accessSubmission").remove("accessSubmissionId").apply()
                    acceptHistory(listOf(error.request))
                    state.value = State(message = R.string.accessDuplicate)
                } else state.value = State(message = R.string.emailBad)
            }
            if (historyRequested) loadHistory()
        }
    }

    fun loadHistory(refresh: Boolean = true) {
        if (state.value?.busy == true || historyLoading) { historyRequested = true; return }
        historyRequested = false
        historyLoading = true
        val currentRevision = revision
        backend.history().addOnCompleteListener { task ->
            historyLoading = false
            if (currentRevision == revision) {
                if (task.isSuccessful) acceptHistory(task.result)
                else if (state.value?.message == 0) state.value = State(message = R.string.emailBad)
            }
            if (historyRequested) loadHistory()
        }
        if (refresh) backend.refresh()
    }

    private fun acceptHistory(rows: List<AccessRequest>) {
        // A review decision (even denial) implies the server received the submission.
        for (row in rows) {
            if (row.id !in queuedRequests) continue
            val result = when (row.state) {
                "invalid", "duplicate" -> SubmissionResult.REJECTED
                "pending", "approved", "rejected", "expired", "activated" -> SubmissionResult.ACKNOWLEDGED
                else -> continue
            }
            queuedRequests.remove(row.id)
            Submission.ACTIVATION_REQUEST.record(getApplication(), result)
        }
        requests.value = rows
        val active = rows.firstOrNull { it.active }
        preferences.edit().apply {
            if (rows.any { it.id == preferences.getString("accessSubmissionId", null) }) {
                remove("accessSubmission")
                remove("accessSubmissionId")
            }
            if (active != null) putString(ActivationContract.REQUEST_KEY, active.id)
            else remove(ActivationContract.REQUEST_KEY)
            if (rows.any { it.state == "activated" }) putBoolean("realM", true)
        }.apply()
    }
}
