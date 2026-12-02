package com.ruuvi.station.app.locale

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.IllformedLocaleException
import java.util.Locale

private val profileLanguages = setOf("en", "fi", "sv", "de", "fr", "pl")

internal fun normalizeProfileLanguage(value: String?): String? {
    val tag = value?.trim()?.replace('_', '-') ?: return null
    return try {
        Locale.Builder().setLanguageTag(tag).build().language.takeIf(profileLanguages::contains)
    } catch (_: IllformedLocaleException) {
        null
    }
}

class LocaleInteractor(val context: Context) {
    fun getCurrentLocaleLanguage(): String {
        val locale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.resources.configuration.locales.get(0)
        } else {
            context.resources.configuration.locale
        }
        return locale.language
    }

    private fun appLocales(): LocaleListCompat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        LocaleListCompat.wrap(context.getSystemService(LocaleManager::class.java).applicationLocales)
    } else {
        AppCompatDelegate.getApplicationLocales()
    }

    private fun LocaleListCompat.firstProfileLanguage(): String? =
        (0 until size()).firstNotNullOfOrNull { get(it)?.language?.takeIf(profileLanguages::contains) }

    fun getProfileLanguage(): String =
        appLocales().firstProfileLanguage()
            ?: LocaleListCompat.wrap(context.resources.configuration.locales).firstProfileLanguage()
            ?: "en"

    fun getAppLocaleTags(): String = appLocales().toLanguageTags()

    suspend fun setAppLocaleTags(tags: String) = withContext(Dispatchers.Main.immediate) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tags)
        } else {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tags))
        }
    }
}
