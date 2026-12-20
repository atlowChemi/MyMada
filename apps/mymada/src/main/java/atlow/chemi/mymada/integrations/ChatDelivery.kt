package atlow.chemi.mymada.integrations

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject

enum class ChatDelivery { QUEUED, CONFIRMED }

/** An ambiguous HTTP failure retries the same command ID through the durable queue. */
internal fun deliverChat(id: String, online: () -> Task<JSONObject>, queue: () -> Task<Void>): Task<ChatDelivery> =
    online().continueWithTask { response ->
        if (response.isSuccessful) {
            val receipt = response.result
            if (receipt.optString("id") == id && receipt.optString("result") == "accepted")
                Tasks.forResult(ChatDelivery.CONFIRMED)
            else Tasks.forException(IllegalStateException("Chat command was not accepted"))
        } else {
            val error = response.exception
            if (error is AccessApiException && error.status in 400..499 && error.status !in listOf(408, 429))
                Tasks.forException(error)
            else queue().onSuccessTask { Tasks.forResult(ChatDelivery.QUEUED) }
        }
    }
