package atlow.chemi.mymada.integrations

import android.app.Application
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import atlow.chemi.mymada.R
import atlow.chemi.mymada.helpers.commitChanges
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
    private var historyFailure: SubmissionFailure? = null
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
        if (code.length < 4) blocked(R.string.activationCodeIncomplete, SubmissionReason.INCOMPLETE)
        else activate(code, null)
    }

    private fun blocked(message: Int, reason: SubmissionReason) {
        Submission.ACTIVATION_VALIDATION.record(getApplication(), SubmissionResult.BLOCKED, reason = reason)
        state.value = State(message = message)
    }

    fun activate(code: String?, suppliedKey: String?) {
        if (state.value?.busy == true) return
        revision++
        val key = suppliedKey?.takeIf { it.isNotEmpty() } ?: preferences.getString(ActivationContract.REQUEST_KEY, "").orEmpty()
        if (!ActivationContract.validCode(code)) return blocked(R.string.codeBad, SubmissionReason.INVALID_CODE)
        if (!ActivationContract.validRequestId(key)) return blocked(R.string.codeNotExist, SubmissionReason.MISSING_REQUEST)
        state.value = State(busy = true)
        Submission.ACTIVATION_REDEEM.record(getApplication(), SubmissionResult.ATTEMPTED, path = SubmissionPath.CODE)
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
        if (link == null) return blocked(R.string.codeBad, SubmissionReason.INVALID_LINK)
        state.value = State(busy = true)
        revision++
        Submission.ACTIVATION_REDEEM.record(getApplication(), SubmissionResult.ATTEMPTED, path = SubmissionPath.LINK)
        completeActivation(backend.redeemLink(link.first, link.second), "")
    }

    private fun completeActivation(result: Task<ActivationContract.Result>, code: String) {
        result.addOnCompleteListener { task ->
            Submission.ACTIVATION_REDEEM.record(getApplication(), when {
                !task.isSuccessful -> SubmissionResult.FAILED
                task.result == ActivationContract.Result.READY -> SubmissionResult.ACKNOWLEDGED
                else -> SubmissionResult.REJECTED
            }, failure = if (task.isSuccessful) null else submissionFailure(task.exception),
                path = if (code.isEmpty()) SubmissionPath.LINK else SubmissionPath.CODE)
            if (!task.isSuccessful) state.value = State(message = R.string.emailBad)
            else when (task.result) {
                ActivationContract.Result.READY -> {
                    // Only an authenticated server acknowledgement grants permanent local access.
                    preferences.edit { putBoolean("realM", true) }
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
        catch (_: IllegalArgumentException) { return blocked(R.string.accessInvalidRequest, SubmissionReason.FORM) }
        if (!preferences.commitChanges {
            putString("accessSubmission", fingerprint)
            putString("accessSubmissionId", id)
        }) {
            Submission.ACTIVATION_VALIDATION.record(getApplication(), SubmissionResult.BLOCKED, SubmissionFailure.STORAGE)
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
                preferences.edit {
                    putString(ActivationContract.REQUEST_KEY, task.result)
                    remove("accessSubmission")
                    remove("accessSubmissionId")
                }
                state.value = State(message = if (backend.queuesOffline) R.string.accessQueued else R.string.requestGood)
                loadHistory()
            } else {
                val error = task.exception as? AccessApiException
                Submission.ACTIVATION_REQUEST.record(getApplication(),
                    if (error?.error == "active_request_exists") SubmissionResult.REJECTED else SubmissionResult.FAILED,
                    submissionFailure(task.exception))
                if (error?.error == "active_request_exists" && error.request != null) {
                    preferences.edit {
                        remove("accessSubmission")
                        remove("accessSubmissionId")
                    }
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
                if (task.isSuccessful) {
                    historyFailure = null
                    acceptHistory(task.result)
                } else {
                    val failure = submissionFailure(task.exception)
                    if (failure != historyFailure)
                        Submission.ACTIVATION_HISTORY.record(getApplication(), SubmissionResult.FAILED, failure)
                    historyFailure = failure
                    if (state.value?.message == 0) state.value = State(message = R.string.emailBad)
                }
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
        preferences.edit {
            if (rows.any { it.id == preferences.getString("accessSubmissionId", null) }) {
                remove("accessSubmission")
                remove("accessSubmissionId")
            }
            if (active != null) putString(ActivationContract.REQUEST_KEY, active.id)
            else remove(ActivationContract.REQUEST_KEY)
            if (rows.any { it.state == "activated" }) putBoolean("realM", true)
        }
    }
}
