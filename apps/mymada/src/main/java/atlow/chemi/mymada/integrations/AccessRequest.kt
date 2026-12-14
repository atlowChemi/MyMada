package atlow.chemi.mymada.integrations

import java.net.URI
import java.net.URLDecoder

data class AccessRequest(
    val id: String,
    val state: String,
    val name: String,
    val email: String,
    val reason: String,
    val createdAt: Long,
    val decisionReason: String? = null,
    val expiresAt: Long? = null,
) {
    val active get() = state in setOf("queued", "pending", "approved", "activated")
}

internal object ActivationLink {
    fun parse(value: String, origin: String): Pair<String, String>? = runCatching {
        val uri = URI(value)
        val expected = URI(origin)
        require(uri.scheme == "https" && uri.host == expected.host && uri.port == expected.port)
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawPath == "/activate")
        val fields = requireNotNull(uri.rawFragment).split("&").map {
            val parts = it.split("=", limit = 2)
            require(parts.size == 2)
            URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts[1], "UTF-8")
        }
        require(fields.size == 2 && fields.map { it.first }.toSet() == setOf("id", "token"))
        val data = fields.toMap()
        val id = data.getValue("id")
        val token = data.getValue("token")
        require(ActivationContract.validRequestId(id) && token.matches(Regex("[A-Za-z0-9_-]{43}")))
        id to token
    }.getOrNull()
}
