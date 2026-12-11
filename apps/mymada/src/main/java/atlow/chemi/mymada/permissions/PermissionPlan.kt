package atlow.chemi.mymada.permissions

internal enum class PermissionStep { NOTIFICATIONS, LISTENER, OVERLAY, AUDIO }

/** Only access used by the selected features belongs in their setup flow. */
internal fun permissionPlan(values: Map<String, *>, detection: Boolean, sdk: Int, audioOnly: Boolean = false): List<PermissionStep> {
    if (audioOnly) return listOf(PermissionStep.AUDIO)
    fun enabled(key: String, default: Boolean) = values[key] as? Boolean ?: default
    val popup = enabled("win", true)
    val types = (if (enabled("cut", false)) (1..3).filter { enabled("callT$it", true) } else listOf(0)) +
        if (enabled("callT4", true) || enabled("callT6", true)) listOf(4) else emptyList()
    return buildList {
        if (detection) {
            add(PermissionStep.NOTIFICATIONS)
            add(PermissionStep.LISTENER)
            // Background popup launches on Android 10+ also rely on overlay access.
            if ((popup && sdk >= 29) || (!popup && enabled("not", true))) add(PermissionStep.OVERLAY)
        }
        if (types.any {
            val suffix = if (it == 0) "" else "T$it"
            enabled("Nsou$suffix", true) && enabled("Napp$suffix", false)
        }) add(PermissionStep.AUDIO)
    }
}
