package atlow.chemi.mymada.integrations

object ChatContract {
    data class Receipt(val kind: String, val result: String?)

    fun initialization(initialId: String, fallbackId: String, legacy: String?,
                       receipts: Map<String, Receipt>, failures: Set<String>): Pair<String, String>? {
        if (initialId !in receipts && initialId !in failures)
            return initialId to if (identity(legacy) == null) "open" else "claim"
        val initial = receipts[initialId]
        if (initial?.kind == "claim" && initial.result == "claim_unavailable" &&
            fallbackId !in receipts && fallbackId !in failures)
            return fallbackId to "open"
        return null
    }

    fun text(value: String, multiline: Boolean = false): String {
        val trimmed = value.trim()
        require(trimmed.length in 1..if (multiline) 4000 else 200)
        require(value.none { (it.code < 32 || it.code == 127) && !(multiline && it in "\t\r\n") })
        return trimmed
    }
    data class Message(val key: String, val sender: String, val text: String, val time: Long?,
                       val pending: Boolean = false, val localOrder: Long = 0, val failed: Boolean = false,
                       val confirmed: Boolean = false)
    fun identity(value: String?): String? = value?.takeIf {
        it.isNotBlank() && it != "empty" && it.toByteArray(Charsets.UTF_8).size <= 768 &&
            it.none { c -> c in ".#$[]/" || c.code < 32 || c.code == 127 }
    }
    fun message(key: String, value: Any?): Message? {
        val map = value as? Map<*, *> ?: return null
        val sender = map["sender"] as? String ?: return null
        val text = map["msg"] as? String ?: return null
        return Message(key, sender, text, (map["time"] as? Number)?.toLong(), map["pending"] == true,
            (map["localOrder"] as? Number)?.toLong() ?: 0)
    }
    fun payload(key: String, identity: String, name: String, text: String, time: Long): Map<String, Any> {
        require(identity(identity) != null && identity(key) != null)
        require(name.isNotBlank() && text.isNotBlank())
        return mapOf("Name" to name, "LastSent" to time, "SeenByAdmin" to false,
            key to mapOf("sender" to identity, "msg" to text.trim(), "time" to time))
    }
}
