package atlow.chemi.mymada.integrations

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject

enum class ChatDelivery { QUEUED, CONFIRMED }

internal class ChatRejected(val failure: SubmissionFailure) : Exception()

internal fun Exception?.terminalChatDenial() =
    this is AccessApiException && status in 400..499 && status !in listOf(408, 429)

/** An ambiguous HTTP failure retries the same command ID through the durable queue. */
internal fun deliverChat(context: android.content.Context, id: String, online: () -> Task<JSONObject>, queue: () -> Task<Void>): Task<ChatDelivery> =
    online().continueWithTask { response ->
        if (response.isSuccessful) {
            val receipt = response.result
            when (receipt.optString("result").takeIf { receipt.optString("id") == id }) {
                "accepted" -> Tasks.forResult(ChatDelivery.CONFIRMED)
                "forbidden" -> Tasks.forException(ChatRejected(SubmissionFailure.AUTH))
                "rate_limited", "room_not_found", "claim_unavailable", "invalid" -> Tasks.forException(ChatRejected(SubmissionFailure.CLIENT))
                else -> Tasks.forException(org.json.JSONException("Invalid chat receipt"))
            }
        } else {
            val error = response.exception
            if (error.terminalChatDenial()) Tasks.forException(ChatRejected(submissionFailure(error)))
            else {
                val failure = if (error is java.io.IOException && error !is java.net.SocketTimeoutException)
                    SubmissionFailure.NETWORK else submissionFailure(error)
                Submission.CHAT_FALLBACK.record(context, SubmissionResult.ATTEMPTED, failure, SubmissionPath.FALLBACK)
                queue().onSuccessTask { Tasks.forResult(ChatDelivery.QUEUED) }
            }
        }
    }
