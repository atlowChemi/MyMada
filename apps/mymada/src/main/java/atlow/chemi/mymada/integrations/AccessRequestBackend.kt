package atlow.chemi.mymada.integrations

import android.app.Application
import atlow.chemi.mymada.BuildConfig
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class AccessApiException(val status: Int, val error: String, val request: AccessRequest? = null) :
    Exception("Access request failed ($status, $error)")

internal data class ApiResponse(val status: Int, val etag: String?, val json: JSONObject)

/** Private authenticated API; recovery uses a separate, explicitly supplied bearer. */
class FirebaseActivationBackend internal constructor(
    private val application: Application,
    private val credentials: (Boolean) -> Task<String> = { InstallationIdentity.token(application, it) },
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) : ActivationBackend {
    companion object {
        private val executor = Executors.newFixedThreadPool(2)
    }

    override fun token() = InstallationIdentity.token(application).addOnSuccessListener {
        // Push is a convenience, never a prerequisite for submission or activation.
        DeviceRegistration.retry(application)
    }

    internal fun registerDevice(token: String): Task<JSONObject> {
        val id = InstallationIdentity.id(application)
            ?: return Tasks.forException(IllegalStateException("No installation identity"))
        return call("PUT", "/api/devices/$id", JSONObject().put("token", token).put("app", "mymada"))
    }

    internal fun registerRecovery(id: String, secret: String) =
        call("PUT", "/api/devices/$id/recovery", JSONObject().put("secret", secret))

    internal fun recover(uid: String) = call("POST", "/api/recovery").continueWith { response ->
        val error = response.exception
        if (error is AccessApiException && error.status == 403 && error.error == "recovery_unavailable")
            return@continueWith null
        if (error != null) throw error
        check(response.result.getString("uid") == uid)
        response.result
    }

    private fun call(method: String, path: String, body: JSONObject? = null): Task<JSONObject> =
        response(method, path, body).continueWith { task ->
            if (!task.isSuccessful) throw task.exception ?: IllegalStateException("Request failed")
            task.result.json
        }

    internal fun dispatchConfiguration(etag: String?) =
        response("GET", "/api/dispatch/configuration", etag = etag)

    internal fun requestDispatchAccess() = call("POST", "/api/dispatch/access",
        JSONObject().put("volunteer", true))

    internal fun sendChat(id: String, text: String) = call("POST", "/api/chat/commands",
        JSONObject().put("id", id).put("kind", "send").put("text", text))

    private fun response(method: String, path: String, body: JSONObject? = null, etag: String? = null): Task<ApiResponse> = Tasks.call(executor) {
        for (refresh in listOf(false, true)) {
            val bearer = Tasks.await(credentials(refresh), 30, TimeUnit.SECONDS)
            val connection = openConnection(URL(BuildConfig.BACKEND_URL + path))
            try {
                connection.requestMethod = method
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Authorization", "Bearer $bearer")
                connection.setRequestProperty("Accept", "application/json")
                if (etag != null) connection.setRequestProperty("If-None-Match", etag)
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                val status = connection.responseCode
                if (status == 401 && !refresh) continue
                if (status == 304 && etag != null)
                    return@call ApiResponse(status, connection.getHeaderField("ETag"), JSONObject())
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val bytes = stream?.use {
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (output.size() <= 1_048_576) {
                        val count = it.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                } ?: byteArrayOf()
                require(bytes.size <= 1_048_576) { "Response too large" }
                val result = if (bytes.isEmpty()) JSONObject() else JSONObject(String(bytes, Charsets.UTF_8))
                if (status !in 200..299) throw AccessApiException(status, result.optString("error", "unavailable"),
                    result.optJSONObject("request")?.let(::requestFromJson))
                return@call ApiResponse(status, connection.getHeaderField("ETag"), result)
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException("Authentication failed")
    }

    override fun request(payload: Map<String, Any>): Task<String> =
        call("POST", "/api/requests", JSONObject(payload)).continueWith { task ->
            if (!task.isSuccessful) throw task.exception ?: IllegalStateException("Request failed")
            requestFromJson(task.result).id
        }

    override fun history(): Task<List<AccessRequest>> {
        DeviceRegistration.retry(application)
        fun page(cursor: String?, rows: List<AccessRequest>): Task<List<AccessRequest>> =
            call("GET", "/api/requests" + (cursor?.let { "?after=$it" } ?: "")).onSuccessTask { json ->
                val array = json.getJSONArray("requests")
                val all = rows + (0 until array.length()).map { requestFromJson(array.getJSONObject(it)) }
                val next = json.optString("next").takeUnless { it.isEmpty() || it == "null" }
                if (next == null) Tasks.forResult(all.sortedByDescending { it.createdAt })
                else {
                    require(ActivationContract.validRequestId(next) && next != cursor)
                    page(next, all)
                }
            }
        return page(null, emptyList())
    }

    override fun activate(key: String, code: String) = redeem(key, JSONObject().put("code", code))
    override fun redeemLink(key: String, token: String) = redeem(key, JSONObject().put("token", token))

    private fun redeem(key: String, payload: JSONObject): Task<ActivationContract.Result> {
        require(ActivationContract.validRequestId(key))
        DeviceRegistration.retry(application)
        return call("POST", "/api/requests/$key/redeem", payload).continueWithTask { task ->
            if (task.isSuccessful) {
                Tasks.forResult(if (requestFromJson(task.result).state == "activated") ActivationContract.Result.READY
                    else ActivationContract.Result.INVALID)
            } else {
                // Recover a committed redemption whose acknowledgement was lost. This read is owner-scoped.
                call("GET", "/api/requests/$key").continueWith { status ->
                    if (status.isSuccessful && requestFromJson(status.result).state == "activated") ActivationContract.Result.READY
                    else {
                        val error = task.exception
                        if (error is AccessApiException && error.status in listOf(400, 404, 409))
                            ActivationContract.Result.INVALID
                        else throw error ?: IllegalStateException("Activation failed")
                    }
                }
            }
        }
    }

    private fun requestFromJson(json: JSONObject): AccessRequest {
        val id = json.getString("id")
        val state = json.getString("state")
        require(ActivationContract.validRequestId(id))
        require(state in setOf("pending", "approved", "rejected", "expired", "activated"))
        return AccessRequest(id, state, json.getString("name"), json.getString("email"), json.getString("reason"),
            json.getLong("created_at"), if (json.isNull("decision_reason")) null else json.getString("decision_reason"),
            if (json.isNull("expires_at")) null else json.getLong("expires_at"))
    }
}
