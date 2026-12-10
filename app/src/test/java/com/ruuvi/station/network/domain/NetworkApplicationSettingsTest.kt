package com.ruuvi.station.network.domain

import com.ruuvi.station.app.locale.LocaleInteractor
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.network.data.NetworkTokenInfo
import com.ruuvi.station.network.data.response.GetUserSettingsResponseBody
import com.ruuvi.station.network.data.response.NetworkUserSettings
import com.ruuvi.station.network.data.response.RuuviNetworkResponse
import com.ruuvi.station.units.domain.UnitsConverter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever

class NetworkApplicationSettingsTest {
    private val tokenRepository = mock<NetworkTokenRepository>()
    private val networkRepository = mock<RuuviNetworkRepository>()
    private val networkInteractor = mock<RuuviNetworkInteractor>()
    private val preferencesRepository = mock<PreferencesRepository>()
    private val localeInteractor = mock<LocaleInteractor>()
    private val interactor = NetworkApplicationSettings(
        tokenRepository = tokenRepository,
        networkRepository = networkRepository,
        networkInteractor = networkInteractor,
        preferencesRepository = preferencesRepository,
        unitsConverter = mock<UnitsConverter>(),
        localeInteractor = localeInteractor,
    )

    @Before
    fun setUp() {
        whenever(tokenRepository.getTokenInfo()).thenReturn(NetworkTokenInfo(SYNC_USER_EMAIL, TOKEN))
        whenever(networkInteractor.signedIn).thenReturn(true)
        whenever(localeInteractor.getProfileLanguage()).thenReturn("fi")
        whenever(preferencesRepository.getNetworkSetting(any())).thenReturn("local-value")
        whenever(preferencesRepository.getNetworkSetting(NetworkSettingNames.PROFILE_LANGUAGE_CODE)).thenReturn("fi")
        whenever(preferencesRepository.getNetworkSettingLastUpdated(any())).thenReturn(0L)
    }

    @Test
    fun `signed out users do not fetch or change settings`() = runBlocking<Unit> {
        whenever(tokenRepository.getTokenInfo()).thenReturn(null)

        interactor.updateSettingsFromNetwork()

        verifyBlocking(networkRepository, never()) { getUserSettings(anyOrNull()) }
        verify(preferencesRepository, never()).setNetworkSetting(anyOrNull(), anyOrNull(), anyOrNull())
        verify(networkInteractor, never()).updateUserSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `null response leaves local settings and upload queue unchanged`() = runBlocking<Unit> {
        whenever { networkRepository.getUserSettings(TOKEN) }.thenReturn(null)

        interactor.updateSettingsFromNetwork()

        verify(preferencesRepository, never()).setNetworkSetting(anyOrNull(), anyOrNull(), anyOrNull())
        verify(networkInteractor, never()).updateUserSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `unsuccessful response does not apply even populated settings`() = runBlocking<Unit> {
        whenever { networkRepository.getUserSettings(TOKEN) }.thenReturn(RuuviNetworkResponse(
            result = RuuviNetworkResponse.errorResult,
            error = "Unavailable",
            data = GetUserSettingsResponseBody(temperatureSettings(timestamp = 200L)),
            code = null,
        ))

        interactor.updateSettingsFromNetwork()

        verify(preferencesRepository, never()).setNetworkSetting(anyOrNull(), anyOrNull(), anyOrNull())
        verify(networkInteractor, never()).updateUserSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `successful response without data does not initialize cloud settings`() = runBlocking<Unit> {
        whenever { networkRepository.getUserSettings(TOKEN) }.thenReturn(RuuviNetworkResponse(
            result = RuuviNetworkResponse.successResult,
            error = "",
            data = null,
            code = null,
        ))

        interactor.updateSettingsFromNetwork()

        verify(preferencesRepository, never()).setNetworkSetting(anyOrNull(), anyOrNull(), anyOrNull())
        verify(networkInteractor, never()).updateUserSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `newer cloud setting is applied with its timestamp without uploading`() = runBlocking<Unit> {
        whenever(preferencesRepository.getNetworkSettingLastUpdated(TEMPERATURE)).thenReturn(100L)
        stubSettings(temperatureSettings(timestamp = 200L))

        interactor.updateSettingsFromNetwork()

        verify(preferencesRepository, times(1)).setNetworkSetting(TEMPERATURE, "F", 200L)
        verify(networkInteractor, never()).updateUserSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `newer local setting is uploaded without overwriting local data`() = runBlocking<Unit> {
        whenever(preferencesRepository.getNetworkSettingLastUpdated(TEMPERATURE)).thenReturn(300L)
        whenever(preferencesRepository.getNetworkSetting(TEMPERATURE)).thenReturn("C")
        stubSettings(temperatureSettings(timestamp = 200L))

        interactor.updateSettingsFromNetwork()

        verify(networkInteractor, times(1)).updateUserSetting(TEMPERATURE, "C", 300L)
        verify(preferencesRepository, never()).setNetworkSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `equal nonzero timestamps cause no writes in either direction`() = runBlocking<Unit> {
        whenever(preferencesRepository.getNetworkSettingLastUpdated(TEMPERATURE)).thenReturn(200L)
        stubSettings(temperatureSettings(timestamp = 200L))

        interactor.updateSettingsFromNetwork()

        verify(preferencesRepository, never()).setNetworkSetting(anyOrNull(), anyOrNull(), anyOrNull())
        verify(networkInteractor, never()).updateUserSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `each setting resolves its own conflict independently`() = runBlocking<Unit> {
        whenever(preferencesRepository.getNetworkSettingLastUpdated(TEMPERATURE)).thenReturn(100L)
        whenever(preferencesRepository.getNetworkSettingLastUpdated(NetworkSettingNames.SENSOR_ORDER)).thenReturn(300L)
        whenever(preferencesRepository.getNetworkSettingLastUpdated(NetworkSettingNames.PROFILE_LANGUAGE_CODE)).thenReturn(200L)
        stubSettings(temperatureSettings(timestamp = 200L).copy(
            SENSOR_ORDER = "cloud-order",
            SENSOR_ORDER_lastUpdated = 100L,
            PROFILE_LANGUAGE_CODE = "de",
            PROFILE_LANGUAGE_CODE_lastUpdated = 200L,
        ))

        interactor.updateSettingsFromNetwork()

        verify(preferencesRepository, times(1)).setNetworkSetting(TEMPERATURE, "F", 200L)
        verify(preferencesRepository).setNetworkSetting(NetworkSettingNames.PROFILE_LANGUAGE_CODE, "de", 200L)
        verifyBlocking(localeInteractor) { applyProfileLanguage("de") }
        verify(preferencesRepository, times(2)).setNetworkSetting(any(), any(), any())
        verify(networkInteractor, times(1)).updateUserSetting(NetworkSettingNames.SENSOR_ORDER, "local-value", 300L)
        verify(networkInteractor, times(1)).updateUserSetting(any(), any(), any())
    }

    @Test
    fun `legacy cloud value without timestamps is applied with a current epoch second`() = runBlocking<Unit> {
        stubSettings(temperatureSettings(timestamp = null))
        val before = System.currentTimeMillis() / 1000

        interactor.updateSettingsFromNetwork()

        val timestamp = argumentCaptor<Long>()
        verify(preferencesRepository, times(1)).setNetworkSetting(eq(TEMPERATURE), eq("F"), timestamp.capture())
        assertTrue(timestamp.lastValue in before..System.currentTimeMillis() / 1000)
        verify(networkInteractor, never()).updateUserSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `missing cloud setting uploads only a locally timestamped value`() = runBlocking<Unit> {
        whenever(preferencesRepository.getNetworkSettingLastUpdated(NetworkSettingNames.SENSOR_ORDER)).thenReturn(300L)
        whenever(preferencesRepository.getNetworkSetting(NetworkSettingNames.SENSOR_ORDER)).thenReturn("[\"sensor\"]")
        stubSettings(temperatureSettings(timestamp = 200L))

        interactor.updateSettingsFromNetwork()

        verify(networkInteractor, times(1)).updateUserSetting(NetworkSettingNames.SENSOR_ORDER, "[\"sensor\"]", 300L)
        verify(networkInteractor, times(1)).updateUserSetting(any(), any(), any())
    }

    @Test
    fun `empty cloud initializes every tracked setting and uses the actual locale`() = runBlocking<Unit> {
        stubSettings(emptySettings())
        val before = System.currentTimeMillis() / 1000

        interactor.updateSettingsFromNetwork()

        val after = System.currentTimeMillis() / 1000
        NetworkSettingNames.TRACKED_SETTINGS.forEach { name ->
            val expectedValue = if (name == NetworkSettingNames.PROFILE_LANGUAGE_CODE) "fi" else "local-value"
            val timestamp = argumentCaptor<Long>()
            verify(preferencesRepository, times(1)).setNetworkSetting(eq(name), eq(expectedValue), timestamp.capture())
            assertTrue(timestamp.lastValue in before..after)
            verify(networkInteractor, times(1)).updateUserSetting(name, expectedValue, timestamp.lastValue)
        }
        verify(networkInteractor, times(NetworkSettingNames.TRACKED_SETTINGS.size))
            .updateUserSetting(any(), any(), any())
    }

    @Test
    fun `empty cloud preserves existing local timestamps`() = runBlocking<Unit> {
        whenever(preferencesRepository.getNetworkSettingLastUpdated(any())).thenReturn(100L)
        stubSettings(emptySettings())

        interactor.updateSettingsFromNetwork()

        NetworkSettingNames.TRACKED_SETTINGS.forEach { name ->
            val expectedValue = if (name == NetworkSettingNames.PROFILE_LANGUAGE_CODE) "fi" else "local-value"
            verify(networkInteractor, times(1)).updateUserSetting(name, expectedValue, 100L)
        }
        verify(preferencesRepository, never()).setNetworkSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `null local value is not uploaded over a cloud value`() = runBlocking<Unit> {
        whenever(preferencesRepository.getNetworkSettingLastUpdated(TEMPERATURE)).thenReturn(300L)
        whenever(preferencesRepository.getNetworkSetting(TEMPERATURE)).thenReturn(null)
        stubSettings(temperatureSettings(timestamp = 200L))

        interactor.updateSettingsFromNetwork()

        verify(networkInteractor, never()).updateUserSetting(anyOrNull(), anyOrNull(), anyOrNull())
        verify(preferencesRepository, never()).setNetworkSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `signing out before conflict resolution prevents uploading local values`() = runBlocking<Unit> {
        whenever(networkInteractor.signedIn).thenReturn(false)
        whenever(preferencesRepository.getNetworkSettingLastUpdated(TEMPERATURE)).thenReturn(300L)
        stubSettings(temperatureSettings(timestamp = 200L))

        interactor.updateSettingsFromNetwork()

        verify(networkInteractor, never()).updateUserSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `a language change in Android settings is published`() = runBlocking<Unit> {
        val name = NetworkSettingNames.PROFILE_LANGUAGE_CODE
        whenever(preferencesRepository.getNetworkSettingLastUpdated(name)).thenReturn(300L)
        whenever(preferencesRepository.getNetworkSetting(name)).thenReturn("en")
        stubSettings(emptySettings().copy(PROFILE_LANGUAGE_CODE = "de", PROFILE_LANGUAGE_CODE_lastUpdated = 200L))

        interactor.updateSettingsFromNetwork()

        val timestamp = argumentCaptor<Long>()
        verify(preferencesRepository).setNetworkSetting(eq(name), eq("fi"), timestamp.capture())
        verify(networkInteractor).updateUserSetting(name, "fi", timestamp.lastValue)
    }

    @Test
    fun `cloud language is applied on a new device without uploading the device default`() = runBlocking<Unit> {
        val name = NetworkSettingNames.PROFILE_LANGUAGE_CODE
        whenever(preferencesRepository.getNetworkSetting(name)).thenReturn(null)
        stubSettings(emptySettings().copy(PROFILE_LANGUAGE_CODE = "FR_ca", PROFILE_LANGUAGE_CODE_lastUpdated = 200L))

        interactor.updateSettingsFromNetwork()

        verify(preferencesRepository).setNetworkSetting(name, "fr", 200L)
        verifyBlocking(localeInteractor) { applyProfileLanguage("fr") }
        verify(networkInteractor, never()).updateUserSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `a profile change during a settings request keeps the new language`() = runBlocking<Unit> {
        val name = NetworkSettingNames.PROFILE_LANGUAGE_CODE
        whenever(preferencesRepository.getNetworkSetting(name)).thenReturn("fi", "sv")
        stubSettings(emptySettings().copy(PROFILE_LANGUAGE_CODE = "de", PROFILE_LANGUAGE_CODE_lastUpdated = 200L))

        interactor.updateSettingsFromNetwork()

        verify(preferencesRepository, never()).setNetworkSetting(eq(name), anyOrNull(), anyOrNull())
        verifyBlocking(localeInteractor, never()) { applyProfileLanguage(any()) }
    }

    @Test
    fun `offline setting edit is timestamped locally for a later sync`() {
        whenever(networkInteractor.signedIn).thenReturn(false)
        val before = System.currentTimeMillis() / 1000

        interactor.updateNetworkSetting(TEMPERATURE)

        val timestamp = argumentCaptor<Long>()
        verify(preferencesRepository, times(1)).setNetworkSetting(eq(TEMPERATURE), eq("local-value"), timestamp.capture())
        assertTrue(timestamp.lastValue in before..System.currentTimeMillis() / 1000)
        verify(networkInteractor, never()).updateUserSetting(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `online setting edit uses the same local and queued timestamps`() {
        interactor.updateNetworkSetting(TEMPERATURE)

        val localTimestamp = argumentCaptor<Long>()
        val queuedTimestamp = argumentCaptor<Long>()
        verify(preferencesRepository).setNetworkSetting(eq(TEMPERATURE), eq("local-value"), localTimestamp.capture())
        verify(networkInteractor).updateUserSetting(eq(TEMPERATURE), eq("local-value"), queuedTimestamp.capture())
        assertEquals(localTimestamp.lastValue, queuedTimestamp.lastValue)
    }

    @Test
    fun `system language change queues an update without fetching account settings`() = runBlocking<Unit> {
        val name = NetworkSettingNames.PROFILE_LANGUAGE_CODE
        whenever(preferencesRepository.getNetworkSetting(name)).thenReturn("sv")

        interactor.uploadChangedAppLanguage()

        val timestamp = argumentCaptor<Long>()
        verify(preferencesRepository).setNetworkSetting(eq(name), eq("fi"), timestamp.capture())
        verify(networkInteractor).updateUserSetting(name, "fi", timestamp.lastValue)
        verifyBlocking(networkRepository, never()) { getUserSettings(anyOrNull()) }
    }

    @Test
    fun `system language unchanged from the profile does not enqueue an update`() = runBlocking<Unit> {
        interactor.uploadChangedAppLanguage()

        verify(networkInteractor, never()).updateUserSetting(any(), any(), any())
    }

    @Test
    fun `signed out user does not upload a system language change`() = runBlocking<Unit> {
        whenever(networkInteractor.signedIn).thenReturn(false)
        whenever(preferencesRepository.getNetworkSetting(NetworkSettingNames.PROFILE_LANGUAGE_CODE)).thenReturn("sv")

        interactor.uploadChangedAppLanguage()

        verify(networkInteractor, never()).updateUserSetting(any(), any(), any())
    }

    @Test
    fun `sensor ordering edit persists and queues the same value`() {
        val name = NetworkSettingNames.SENSOR_ORDER
        whenever(preferencesRepository.getNetworkSetting(name)).thenReturn("[\"first\",\"second\"]")

        interactor.updateSensorsOrder()

        val timestamp = argumentCaptor<Long>()
        verify(preferencesRepository).setNetworkSetting(eq(name), eq("[\"first\",\"second\"]"), timestamp.capture())
        verify(networkInteractor).updateUserSetting(name, "[\"first\",\"second\"]", timestamp.lastValue)
    }

    private fun stubSettings(settings: NetworkUserSettings) {
        whenever { networkRepository.getUserSettings(TOKEN) }.thenReturn(RuuviNetworkResponse(
            result = RuuviNetworkResponse.successResult,
            error = "",
            data = GetUserSettingsResponseBody(settings),
            code = null,
        ))
    }

    private fun temperatureSettings(timestamp: Long?) = emptySettings().copy(
        UNIT_TEMPERATURE = "F",
        UNIT_TEMPERATURE_lastUpdated = timestamp,
        PROFILE_LANGUAGE_CODE = "fi",
        PROFILE_LANGUAGE_CODE_lastUpdated = 0,
    )

    private fun emptySettings() = NetworkUserSettings(
        UNIT_TEMPERATURE = null,
        UNIT_TEMPERATURE_lastUpdated = null,
        UNIT_HUMIDITY = null,
        UNIT_HUMIDITY_lastUpdated = null,
        UNIT_PRESSURE = null,
        UNIT_PRESSURE_lastUpdated = null,
        ACCURACY_TEMPERATURE = null,
        ACCURACY_TEMPERATURE_lastUpdated = null,
        ACCURACY_HUMIDITY = null,
        ACCURACY_HUMIDITY_lastUpdated = null,
        ACCURACY_HUMIDITY_RELATIVE = null,
        ACCURACY_HUMIDITY_RELATIVE_lastUpdated = null,
        ACCURACY_HUMIDITY_ABSOLUTE = null,
        ACCURACY_HUMIDITY_ABSOLUTE_lastUpdated = null,
        ACCURACY_HUMIDITY_DEW_POINT = null,
        ACCURACY_HUMIDITY_DEW_POINT_lastUpdated = null,
        ACCURACY_PRESSURE = null,
        ACCURACY_PRESSURE_lastUpdated = null,
        ACCURACY_PM = null,
        ACCURACY_PM_lastUpdated = null,
        ACCURACY_ACCELERATION = null,
        ACCURACY_ACCELERATION_lastUpdated = null,
        ACCURACY_VOLTAGE = null,
        ACCURACY_VOLTAGE_lastUpdated = null,
        CLOUD_MODE_ENABLED = null,
        CLOUD_MODE_ENABLED_lastUpdated = null,
        CHART_SHOW_ALL_POINTS = null,
        CHART_SHOW_ALL_POINTS_lastUpdated = null,
        CHART_DRAW_DOTS = null,
        CHART_DRAW_DOTS_lastUpdated = null,
        DASHBOARD_TYPE = null,
        DASHBOARD_TYPE_lastUpdated = null,
        DASHBOARD_TAP_ACTION = null,
        DASHBOARD_TAP_ACTION_lastUpdated = null,
        PROFILE_LANGUAGE_CODE = null,
        PROFILE_LANGUAGE_CODE_lastUpdated = null,
        SENSOR_ORDER = null,
        SENSOR_ORDER_lastUpdated = null,
        DISABLE_EMAIL_NOTIFICATIONS = null,
        DISABLE_EMAIL_NOTIFICATIONS_lastUpdated = null,
        DISABLE_PUSH_NOTIFICATIONS = null,
        DISABLE_PUSH_NOTIFICATIONS_lastUpdated = null,
        DISABLE_TELEGRAM_NOTIFICATIONS = null,
        DISABLE_TELEGRAM_NOTIFICATIONS_lastUpdated = null,
        TIPS_ALLOWED = null,
        TIPS_ALLOWED_lastUpdated = null,
    )

    companion object {
        private const val TOKEN = "test-token"
        private const val TEMPERATURE = NetworkSettingNames.UNIT_TEMPERATURE
    }
}
