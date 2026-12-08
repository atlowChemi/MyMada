package atlow.chemi.mymada

import android.content.res.Configuration
import java.util.Locale

/** Validation-only API24 helper, invoked by root app_process without installing the candidate. */
object ReferenceLocale {
    @JvmStatic
    fun main(args: Array<String>) {
        check(android.os.Build.VERSION.SDK_INT == 24)
        val language = args.single()
        check(language in listOf("en", "he"))
        val manager = Class.forName("android.app.ActivityManagerNative")
            .getMethod("getDefault").invoke(null)
        val api = Class.forName("android.app.IActivityManager")
        val read = api.getMethod("getConfiguration")
        val configuration = Configuration(read.invoke(manager) as Configuration)
        configuration.setLocale(Locale.forLanguageTag(language))
        Configuration::class.java.getField("userSetLocale").setBoolean(configuration, true)
        api.getMethod("updatePersistentConfiguration", Configuration::class.java)
            .invoke(manager, configuration)
        val actual = (read.invoke(manager) as Configuration).locales[0].language
        check(actual == language || language == "he" && actual == "iw") {
            "Requested $language, got $actual"
        }
        println("Verified device locale: $actual")
    }
}
