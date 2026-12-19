package com.ruuvi.station.network.domain

import android.app.Application
import android.app.LocaleManager
import android.content.res.Configuration
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.google.gson.Gson
import com.ruuvi.station.app.locale.LocaleInteractor
import com.ruuvi.station.app.preferences.Preferences
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.network.data.NetworkTokenInfo
import com.ruuvi.station.network.data.response.GetUserSettingsResponseBody
import com.ruuvi.station.network.data.response.NetworkUserSettings
import com.ruuvi.station.network.data.response.RuuviNetworkResponse
import com.ruuvi.station.network.domain.NetworkSettingNames.PROFILE_LANGUAGE_CODE
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS")
class ProfileLanguageSyncTest {
    private val app = RuntimeEnvironment.getApplication()
    private val preferences = PreferencesRepository(Preferences(app))
    private val tokens = mock<NetworkTokenRepository>()
    private val repository = mock<RuuviNetworkRepository>()
    private val network = mock<RuuviNetworkInteractor>()
    private val locale = LocaleInteractor(app)
    private val settings = settingsFor(locale)

    private fun settingsFor(locale: LocaleInteractor) =
        NetworkApplicationSettings(tokens, repository, network, preferences, mock(), locale)

    @Before
    fun setUp() {
        whenever(network.signedIn).thenReturn(true)
        whenever(tokens.getTokenInfo()).thenReturn(NetworkTokenInfo("first@example.com", "first"))
    }

    @Test
    fun `regional preferences do not change the language uploaded for the device`() = runBlocking {
        val config = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("fi-FI-u-fw-mon"))
        }
        val finnish = LocaleInteractor(app.createConfigurationContext(config))
        preferences.setNetworkSetting(PROFILE_LANGUAGE_CODE, "fi", 100L)

        settingsFor(finnish).uploadChangedAppLanguage()

        assertEquals("fi", finnish.getProfileLanguage())
        verify(network, never()).updateUserSetting(any(), any(), any())
    }

    @Test
    fun `cloud language tags with regional preferences use their base language`() = runBlocking {
        sync("""{"PROFILE_LANGUAGE_CODE":"de-DE-u-nu-latn","PROFILE_LANGUAGE_CODE_lastUpdated":100}""")

        assertEquals("de", preferences.getNetworkSetting(PROFILE_LANGUAGE_CODE))
        assertEquals("de", locale.getProfileLanguage())
        verify(network, never()).updateUserSetting(any(), any(), any())
    }

    @Test
    fun `a new account without a language starts with the device default`() = runBlocking {
        sync("""{"PROFILE_LANGUAGE_CODE":"fr","PROFILE_LANGUAGE_CODE_lastUpdated":100}""")
        assertEquals("fr", locale.getProfileLanguage())

        preferences.resetAppSettings()
        assertNull(preferences.getNetworkSetting(PROFILE_LANGUAGE_CODE))
        assertEquals("", locale.getAppLocaleTags())
        whenever(tokens.getTokenInfo()).thenReturn(NetworkTokenInfo("second@example.com", "second"))
        sync("""{"UNIT_TEMPERATURE":"C","UNIT_TEMPERATURE_lastUpdated":100}""")

        assertEquals("en", locale.getProfileLanguage())
        verify(network).updateUserSetting(eq(PROFILE_LANGUAGE_CODE), eq("en"), any())
    }

    @Test
    fun `successive cloud changes preserve the original app locales in storage`() = runBlocking {
        val manager = app.getSystemService(LocaleManager::class.java)
        val original = LocaleList.forLanguageTags("de-DE,sv-SE")
        manager.applicationLocales = original
        sync("""{"PROFILE_LANGUAGE_CODE":"fr","PROFILE_LANGUAGE_CODE_lastUpdated":100}""")
        sync("""{"PROFILE_LANGUAGE_CODE":"pl","PROFILE_LANGUAGE_CODE_lastUpdated":200}""")
        assertEquals("pl", locale.getProfileLanguage())

        PreferencesRepository(Preferences(app)).resetAppSettings()

        assertEquals(original, manager.applicationLocales)
    }

    @Test
    fun `sign out keeps an Android language selection before and after upload`() = runBlocking {
        val manager = app.getSystemService(LocaleManager::class.java)
        for (upload in listOf(false, true)) {
            manager.applicationLocales = LocaleList.getEmptyLocaleList()
            sync("""{"PROFILE_LANGUAGE_CODE":"fr","PROFILE_LANGUAGE_CODE_lastUpdated":100}""")
            manager.applicationLocales = LocaleList.forLanguageTags("sv")
            if (upload) settings.uploadChangedAppLanguage()

            preferences.resetAppSettings()

            assertEquals("sv", manager.applicationLocales.toLanguageTags())
        }
    }

    @Test
    @Config(sdk = [30])
    fun `sign out clears a cloud override on Android versions using AppCompat`() = runBlocking {
        try {
            sync("""{"PROFILE_LANGUAGE_CODE":"fr","PROFILE_LANGUAGE_CODE_lastUpdated":100}""")
            assertEquals("fr", locale.getProfileLanguage())

            preferences.resetAppSettings()

            assertEquals("", AppCompatDelegate.getApplicationLocales().toLanguageTags())
        } finally {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
        }
    }

    private suspend fun sync(json: String) {
        val values = Gson().fromJson(json, NetworkUserSettings::class.java)
        whenever { repository.getUserSettings(any()) }.thenReturn(
            RuuviNetworkResponse(RuuviNetworkResponse.successResult, "", GetUserSettingsResponseBody(values), null)
        )
        settings.updateSettingsFromNetwork()
    }
}
