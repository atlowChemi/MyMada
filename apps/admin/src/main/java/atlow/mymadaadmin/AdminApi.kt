package atlow.mymadaadmin

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class AdminApiException(val status: Int) : Exception("Admin API failed ($status)")

internal fun <T> Task<JSONObject>.mapAdminResult(
    failureMessage: String? = null,
    decode: (JSONObject) -> T,
): Task<T> = continueWith { task ->
    if (!task.isSuccessful) {
        if (failureMessage != null) throw task.exception ?: IllegalStateException(failureMessage)
        throw requireNotNull(task.exception)
    }
    decode(task.result)
}

internal class AdminApi(
    private val account: AdminAccount,
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    companion object {
        private val executor = Executors.newFixedThreadPool(2)
        // Keep chat writes ordered and independent of history, read receipts and other HTTP work.
        private val chatWrites = Executors.newSingleThreadExecutor()
    }

    fun authorize(): Task<Set<String>> = call("GET", "/api/admin/session").mapAdminResult("No authorization") { json ->
        require(json.getString("uid") == account.uid)
        val grants = json.getJSONArray("grants")
        (0 until grants.length()).map { grants.getString(it) }.toSet().also { permissions ->
            require(permissions.any { it in adminPermissionLabels })
        }
    }

    fun register(id: String, token: String) = call("PUT", "/api/devices/$id",
        JSONObject().put("token", token).put("app", "admin"))
    fun revoke(id: String) = call("DELETE", "/api/devices/$id")

    private fun worker(path: String) = if (path == "/api/chat/commands") chatWrites else executor

    internal fun call(method: String, path: String, body: JSONObject? = null): Task<JSONObject> = Tasks.call(worker(path)) {
        for (refresh in listOf(false, true)) {
            // account is captured, including forced refresh; never use FirebaseAuth.currentUser here.
            val bearer = Tasks.await(account.bearer(refresh), 30, TimeUnit.SECONDS)
            val connection = connect(URL(BuildConfig.BACKEND_URL + path))
            try {
                try {
                    connection.requestMethod = method
                } catch (unsupported: java.net.ProtocolException) {
                    // Some Android HttpURLConnection versions restrict methods before connecting.
                    if (method != "QUERY") throw unsupported
                    connection.requestMethod = "POST"
                }
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Authorization", "Bearer $bearer")
                connection.setRequestProperty("Accept", "application/json")
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                val status = connection.responseCode
                if (status == 401 && !refresh) continue
                if (status !in 200..299) throw AdminApiException(status)
                val bytes = connection.inputStream.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (output.size() <= 512 * 1024) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                require(bytes.size <= 512 * 1024)
                return@call if (bytes.isEmpty()) JSONObject() else JSONObject(String(bytes, Charsets.UTF_8))
            } finally { connection.disconnect() }
        }
        throw AdminApiException(401)
    }
}
