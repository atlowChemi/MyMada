package atlow.chemi.mymada

import android.content.Context
import androidx.core.content.edit
import com.google.firebase.remoteconfig.ConfigUpdate
import com.google.firebase.remoteconfig.ConfigUpdateListener
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigException

internal enum class Experience { Legacy, Redesign, RedesignWithEmergency }

internal object ResponderRollout {
    private const val enabled = "responder_redesign_enabled"
    private const val emergency = "responder_redesign_emergency_enabled"
    private const val kill = "responder_redesign_kill_switch"

    internal fun decide(values: Map<String, String>, override: String? = null): Experience {
        if (values[kill]?.let { it != "false" } == true) return Experience.Legacy
        if (override != null) return Experience.entries.firstOrNull { it.name == override } ?: Experience.Legacy
        return when {
            values[enabled] != "true" -> Experience.Legacy
            values[emergency] == "true" -> Experience.RedesignWithEmergency
            else -> Experience.Redesign
        }
    }

    // Read once per new flow. Never observe config changes from an active screen.
    fun next(context: Context): Experience {
        val prefs = context.getSharedPreferences("responder_rollout", 0)
        val override = if (BuildConfig.DEBUG) prefs.getString("debug_override", null) else null
        return decide(prefs.all.mapValues { it.value.toString() }, override)
    }

    fun refresh(context: Context) {
        // This startup fetch also supplies public_assets_base_url. Mirror the three activated
        // values together so startup never waits on Firebase's disk cache or a network task.
        val keys = setOf(enabled, emergency, kill)
        val config = FirebaseRemoteConfig.getInstance()
        fun cache() {
            val values = config.all
            context.getSharedPreferences("responder_rollout", 0).edit {
                for (key in keys) putString(key, values[key]?.asString())
            }
        }
        config.fetchAndActivate().addOnSuccessListener { cache() }
        config.addOnConfigUpdateListener(object : ConfigUpdateListener {
            override fun onUpdate(update: ConfigUpdate) {
                if (update.updatedKeys.any { it in keys }) config.activate().addOnSuccessListener { cache() }
            }

            override fun onError(error: FirebaseRemoteConfigException) {
                // Keep the last activated assignment offline. Firebase retries the connection.
            }
        })
    }
}
