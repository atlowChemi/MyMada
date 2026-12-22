package atlow.chemi.mymada.integrations

internal fun validLegacyKey(key: String) =
    key.isNotBlank() && key.none { it in ".#$[]/" || it.code < 32 || it.code == 127 }

internal fun validInputText(value: String, max: Int, multiline: Boolean = false) =
    value.trim().length in 1..max && value.none {
        (it.code < 32 || it.code == 127) && !(multiline && it in "\t\r\n")
    }
