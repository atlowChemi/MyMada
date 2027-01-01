package atlow.chemi.mymada.helpers

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import java.util.Locale

/** Keep the installed native locale API while importing RN application locales at startup. */
object LocalHelper {
    @JvmStatic fun onAttachApplication(context: Context): Context {
        if (Build.VERSION.SDK_INT < 33) return onAttach(context)
        val manager = context.getSystemService(LocaleManager::class.java)
        // Import once: an empty framework selection afterward means "System default".
        val preferences = context.getSharedPreferences("Settings", 0)
        if (!preferences.getBoolean("frameworkLocaleImported", false)) {
            val saved = preferences.getString("lng", null)
            if (manager.applicationLocales.isEmpty && saved != null) {
                manager.applicationLocales = LocaleList.forLanguageTags(saved)
            }
            preferences.edit(commit = true) { putBoolean("frameworkLocaleImported", true) }
        }
        // Never pin Application to a createConfigurationContext override on API33+.
        return context
    }

    @JvmStatic fun onAttach(context: Context): Context = onAttach(context, Locale.getDefault().language)

    @JvmStatic fun onAttach(context: Context, defaultLanguage: String): Context {
        return localized(context, language(context, defaultLanguage))
    }

    @JvmStatic fun getLanguage(context: Context): String = language(context, Locale.getDefault().language)

    @JvmStatic fun setLocale(context: Context, language: String): Context {
        val tag = Locale.forLanguageTag(language).toLanguageTag()
        context.getSharedPreferences("Settings", 0).edit { putString("lng", tag) }
        if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            // Pre-33 has no application-locale API. Keep application strings and
            // locale-directed framework views in sync with newly attached Activities.
            val locale = Locale.forLanguageTag(tag)
            val resources = context.applicationContext.resources
            @Suppress("DEPRECATION")
            resources.updateConfiguration(Configuration(resources.configuration).apply { setLocale(locale) }, resources.displayMetrics)
            Locale.setDefault(locale)
        }
        return localized(context, tag)
    }

    private fun language(context: Context, defaultLanguage: String): String {
        if (Build.VERSION.SDK_INT >= 33) {
            val manager = context.getSystemService(LocaleManager::class.java)
            return (manager.applicationLocales[0] ?: manager.systemLocales[0]).toLanguageTag()
        }
        return context.getSharedPreferences("Settings", 0).getString("lng", defaultLanguage) ?: defaultLanguage
    }

    private fun localized(context: Context, language: String): Context =
        context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            val manager = if (Build.VERSION.SDK_INT >= 33) context.getSystemService(LocaleManager::class.java) else null
            // Keep the entire system list so Android can match a supported secondary language.
            if (Build.VERSION.SDK_INT >= 33 && manager != null && manager.applicationLocales.isEmpty) setLocales(manager.systemLocales)
            else setLocale(Locale.forLanguageTag(language))
        })
}
