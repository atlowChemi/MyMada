package atlow.chemi.mymada.integrations

/** The legacy key is retained as migration data only, never as an access credential. */
object ActivationContract {
    const val KEY = "firebaseGenratedKey"
    const val REQUEST_KEY = "accessRequestId"
    fun validRequestId(id: String?) = id?.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) == true
    fun validCode(code: String?) = code?.matches(Regex("[0-9]{4}")) == true
    fun validKey(key: String?) = !key.isNullOrBlank() && key.none { it in ".#$[]/" || it.code < 32 || it.code == 127 }

    enum class Result { READY, INVALID, USED, NOT_ALLOWED }
    fun validText(value: String, max: Int, multiline: Boolean = false) =
        value.trim().length in 1..max && value.none {
            (it.code < 32 || it.code == 127) && !(multiline && it in "\t\r\n")
        }
    fun request(id: String, email: String, name: String, reason: String): Map<String, Any> {
        require(validRequestId(id))
        require(validText(email, 254) && email.trim().matches(Regex("[^\\s@<>]+@[^\\s@<>]+\\.[^\\s@<>]+")))
        require(validText(name, 200) && validText(reason, 2000, multiline = true))
        return mapOf("id" to id, "email" to email.trim(), "name" to name.trim(), "reason" to reason.trim())
    }
}
