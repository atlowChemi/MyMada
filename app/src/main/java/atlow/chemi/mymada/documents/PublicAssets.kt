package atlow.chemi.mymada.documents

import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import java.net.URI

internal object PublicAssets {
    fun refresh() {
        // Cached activated values remain usable offline; the SDK throttles fetches (12h by default).
        FirebaseRemoteConfig.getInstance().fetchAndActivate()
    }

    fun url(file: String): String = publicAssetUrl(
        file, FirebaseRemoteConfig.getInstance().getString("public_assets_base_url"))
}

/** Only HTTPS origins are configurable: reject credentials, paths, queries and fragments. */
internal fun publicAssetUrl(file: String, configured: String): String {
    val origin = runCatching { URI(configured) }.getOrNull()?.takeIf {
        it.scheme == "https" && !it.host.isNullOrEmpty() && it.userInfo == null &&
            it.port in listOf(-1, 443) && it.path.orEmpty() in listOf("", "/") &&
            it.query == null && it.fragment == null
    } ?: URI("https://assets.mymada.atlow.dev")
    return URI("https", null, origin.host, origin.port, "/$file", null, null).toASCIIString()
}
