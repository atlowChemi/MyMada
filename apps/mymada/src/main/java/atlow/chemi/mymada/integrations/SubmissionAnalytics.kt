package atlow.chemi.mymada.integrations

import android.content.Context
import android.database.sqlite.SQLiteException
import android.os.Bundle
import com.google.android.gms.tasks.RuntimeExecutionException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuthException
import org.json.JSONException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException

internal enum class SubmissionFailure { NETWORK, TIMEOUT, AUTH, CLIENT, SERVER, INVALID_RESPONSE, STORAGE, INTERNAL }
internal enum class SubmissionResult { ATTEMPTED, QUEUED, ACKNOWLEDGED, REJECTED, FAILED, BLOCKED, RESET, RECOVERED }
internal enum class SubmissionReason { FORM, INCOMPLETE, INVALID_CODE, MISSING_REQUEST, INVALID_LINK, DENIED, RESTORED, CONFLICT, DEPENDENCY }
internal enum class SubmissionPath { CODE, LINK, DIRECT, FALLBACK }

internal enum class Submission {
    ACTIVATION_REQUEST, ACTIVATION_REDEEM, ACTIVATION_HISTORY, ACTIVATION_VALIDATION,
    CHAT_SEND, CHAT_CONNECT, CHAT_HISTORY, CHAT_FALLBACK, IDENTITY_RECOVERY, IDENTITY_RESET,
    DICTIONARY_ADD, DICTIONARY_EDIT;

    fun record(context: Context, result: SubmissionResult, failure: SubmissionFailure? = null,
               path: SubmissionPath? = null, reason: SubmissionReason? = null) {
        SdkAnalytics.event(context, name.lowercase(), Bundle().apply {
            putString("result", result.name.lowercase())
            failure?.let { putString("failure_category", it.name.lowercase()) }
            path?.let { putString("delivery_path", it.name.lowercase()) }
            reason?.let { putString("reason", it.name.lowercase()) }
        })
    }
}

internal fun submissionFailure(error: Throwable?): SubmissionFailure = when (error) {
    is ExecutionException, is RuntimeExecutionException -> submissionFailure(error.cause)
    is AccessApiException -> when (error.status) {
        401, 403 -> SubmissionFailure.AUTH
        408, 504 -> SubmissionFailure.TIMEOUT
        in 400..499 -> SubmissionFailure.CLIENT
        in 500..599 -> SubmissionFailure.SERVER
        else -> SubmissionFailure.INVALID_RESPONSE
    }
    is SocketTimeoutException, is TimeoutException -> SubmissionFailure.TIMEOUT
    is SocketException, is UnknownHostException, is FirebaseNetworkException, is AccessTransportException -> SubmissionFailure.NETWORK
    is FirebaseAuthException -> SubmissionFailure.AUTH
    is SQLiteException, is IdentityStorageException -> SubmissionFailure.STORAGE
    is JSONException -> SubmissionFailure.INVALID_RESPONSE
    else -> SubmissionFailure.INTERNAL
}
