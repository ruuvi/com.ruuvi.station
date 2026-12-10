package com.ruuvi.station.app.locale

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private val profileLanguages = setOf("en", "fi", "sv", "de", "fr", "pl")
private val profileLocaleTag = Regex("[a-z]{2,3}(?:[-_][a-z0-9]{2,8})*")

internal fun normalizeProfileLanguage(value: String?): String? {
    val tag = value?.trim()?.lowercase(Locale.ROOT) ?: return null
    if (!tag.matches(profileLocaleTag)) return null
    return tag.substringBefore('-').substringBefore('_').takeIf(profileLanguages::contains)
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

    fun getProfileLanguage(): String {
        val selected = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
        } else {
            AppCompatDelegate.getApplicationLocales().toLanguageTags()
        }
        val system = context.resources.configuration.locales.toLanguageTags()
        return (selected.split(',') + system.split(','))
            .firstNotNullOfOrNull(::normalizeProfileLanguage) ?: "en"
    }

    suspend fun applyProfileLanguage(language: String) = withContext(Dispatchers.Main.immediate) {
        if (getProfileLanguage() == language) return@withContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(language)
        } else {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(language))
        }
    }
}