package atlow.chemi.mymada.integrations

data class PushRoute(val kind: Kind, val title: String, val message: String, val code: String = "", val key: String = "",
                     val messageId: String = "") {
    enum class Kind { CHAT, ACTIVATION, REQUEST, GENERIC, ACCESS_STATUS }
    companion object {
        fun parse(data: Map<String, String>): PushRoute? {
            val message = data["msg"].orEmpty()
            val title = data["title"].orEmpty()
            val code = data["code"].orEmpty()
            val key = (data["key"] ?: data["firebaseKey"]).orEmpty()
            return when {
                data["event"] == "chat_message" ->
                    if (ActivationContract.validRequestId(data["message_id"].orEmpty()) && !data["room_id"].isNullOrBlank())
                        PushRoute(Kind.CHAT, "", message, messageId = data["message_id"].orEmpty()) else null
                data["event"] == "activation_email_sent" -> PushRoute(Kind.ACCESS_STATUS, "", "")
                data["type"] == "newChat" || data["target"] == "ContactUs" -> PushRoute(Kind.CHAT, "", message)
                data["type"] == "newC" -> PushRoute(Kind.REQUEST, "", message.ifEmpty { title })
                data["type"] == "codeApproval" || code.isNotEmpty() ->
                    if (ActivationContract.validCode(code) && (key.isEmpty() || ActivationContract.validKey(key)))
                        PushRoute(Kind.ACTIVATION, "", "", code, key) else null
                message.isNotEmpty() && title.isNotEmpty() -> PushRoute(Kind.GENERIC, title, message)
                else -> null
            }
        }
    }
}
