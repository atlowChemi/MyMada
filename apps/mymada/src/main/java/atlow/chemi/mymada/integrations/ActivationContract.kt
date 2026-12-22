package atlow.chemi.mymada.integrations

/** The legacy key is retained as migration data only, never as an access credential. */
object ActivationContract {
    const val KEY = "firebaseGenratedKey"
    const val REQUEST_KEY = "accessRequestId"
    fun validRequestId(id: String?) = id?.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) == true
    fun validCode(code: String?) = code?.matches(Regex("[0-9]{4}")) == true

    enum class Result { READY, INVALID, USED, NOT_ALLOWED }
    fun request(id: String, email: String, name: String, reason: String): Map<String, Any> {
        require(validRequestId(id))
        require(validInputText(email, 254) && email.trim().matches(Regex("[^\\s@<>]+@[^\\s@<>]+\\.[^\\s@<>]+")))
        require(validInputText(name, 200) && validInputText(reason, 2000, multiline = true))
        return mapOf("id" to id, "email" to email.trim(), "name" to name.trim(), "reason" to reason.trim())
    }
}
