package com.example.automediaplayer.ui

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/**
 * App language, backed by AppCompat's per-app locale API.
 *
 * There is intentionally no `ui_settings` key for this: the source of truth is
 * [AppCompatDelegate.getApplicationLocales]. Preferences are persisted by
 * `AppLocalesMetadataHolderService` (autoStoreLocales) in the manifest.
 */
enum class AppLanguage(val languageTag: String?) {
    SYSTEM(null),
    CHINESE("zh"),
    ENGLISH("en"),
    ;

    companion object {
        fun fromLocales(locales: LocaleListCompat): AppLanguage {
            val language = locales.get(0)?.language?.lowercase().orEmpty()
            return when {
                language.isEmpty() -> SYSTEM
                language.startsWith("zh") -> CHINESE
                language.startsWith("en") -> ENGLISH
                else -> SYSTEM
            }
        }
    }
}

object AppLanguageSettings {

    fun current(): AppLanguage =
        AppLanguage.fromLocales(AppCompatDelegate.getApplicationLocales())

    fun set(context: Context, language: AppLanguage) {
        // Keep the caller alive through the language switch; AppCompat recreates
        // active activities itself once the locale list changes.
        @Suppress("UNUSED_VARIABLE")
        val appContext = context.applicationContext
        val locales = language.languageTag
            ?.let { LocaleListCompat.forLanguageTags(it) }
            ?: LocaleListCompat.getEmptyLocaleList()
        AppCompatDelegate.setApplicationLocales(locales)
    }

    /** v0.9.4 · 恢复跟随系统语言（清空 per-app locale）。 */
    fun reset() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }

    /**
     * Non-Activity contexts (Application, Service, repository) are not localized by
     * AppCompat below API 33, so resource lookups there would fall back to the system
     * language. Wrap the context with the per-app locale before calling getString.
     */
    fun localizedContext(context: Context): Context {
        val locales = AppCompatDelegate.getApplicationLocales()
        if (locales.isEmpty) return context
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocales(LocaleList.forLanguageTags(locales.toLanguageTags()))
        return context.createConfigurationContext(configuration)
    }

    fun getString(context: Context, resId: Int, vararg formatArgs: Any): String =
        localizedContext(context).resources.getString(resId, *formatArgs)
}