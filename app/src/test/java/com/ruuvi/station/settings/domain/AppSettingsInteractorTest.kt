package com.ruuvi.station.settings.domain

import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.dataforwarding.domain.DataForwardingSender
import com.ruuvi.station.network.domain.NetworkApplicationSettings
import com.ruuvi.station.network.domain.NetworkSettingNames
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.Accuracy
import com.ruuvi.station.units.model.UnitType.TemperatureUnit
import com.ruuvi.station.util.BackgroundScanModes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class AppSettingsInteractorTest {
    private val preferencesRepository = mock<PreferencesRepository>()
    private val networkApplicationSettings = mock<NetworkApplicationSettings>()
    private val sensorSettingsRepository = mock<SensorSettingsRepository>()
    private val interactor = AppSettingsInteractor(
        preferencesRepository = preferencesRepository,
        dataForwardingSender = mock(),
        unitsConverter = mock<UnitsConverter>(),
        networkApplicationSettings = networkApplicationSettings,
        sensorSettingsRepository = sensorSettingsRepository,
        tagRepository = mock<TagRepository>(),
    )

    @Before
    fun setUp() {
        whenever(preferencesRepository.isShowAllGraphPoint()).thenReturn(false)
        whenever(preferencesRepository.graphDrawDots()).thenReturn(false)
        whenever(preferencesRepository.getBackgroundScanMode()).thenReturn(BackgroundScanModes.BACKGROUND)
        whenever(preferencesRepository.getBackgroundScanInterval()).thenReturn(15)
        whenever(preferencesRepository.getGraphViewPeriodHours()).thenReturn(24)
    }

    @Test
    fun `temperature unit setting is persisted and scheduled for cloud sync`() {
        val before = System.currentTimeMillis() / 1000

        interactor.setTemperatureUnit(TemperatureUnit.Fahrenheit)

        val timestamp = argumentCaptor<Long>()
        verify(preferencesRepository).setNetworkSetting(
            eq(NetworkSettingNames.UNIT_TEMPERATURE),
            eq(TemperatureUnit.Fahrenheit.unitCode),
            timestamp.capture())
        assertTrue(timestamp.lastValue in before..System.currentTimeMillis() / 1000)
        verify(networkApplicationSettings).updateNetworkSetting(NetworkSettingNames.UNIT_TEMPERATURE)
    }

    @Test
    fun `humidity accuracy updates all dependent cloud settings`() {
        interactor.setHumidityAccuracy(Accuracy.Accuracy1)

        verify(preferencesRepository).setNetworkSetting(
            eq(NetworkSettingNames.ACCURACY_HUMIDITY),
            eq(Accuracy.Accuracy1.code.toString()),
            any())
        verify(networkApplicationSettings).updateNetworkSetting(NetworkSettingNames.ACCURACY_HUMIDITY)
        verify(networkApplicationSettings).updateNetworkSetting(NetworkSettingNames.ACCURACY_HUMIDITY_RELATIVE)
        verify(networkApplicationSettings).updateNetworkSetting(NetworkSettingNames.ACCURACY_HUMIDITY_ABSOLUTE)
        verify(networkApplicationSettings).updateNetworkSetting(NetworkSettingNames.ACCURACY_HUMIDITY_DEW_POINT)
    }

    @Test
    fun `setting a routed resolution persists its matching network setting`() {
        interactor.setAccuracy(ResolutionSettingsTarget.Voltage, Accuracy.Accuracy0)

        verify(preferencesRepository).setNetworkSetting(
            eq(NetworkSettingNames.ACCURACY_VOLTAGE),
            eq(Accuracy.Accuracy0.code.toString()),
            any())
        verify(networkApplicationSettings).updateNetworkSetting(NetworkSettingNames.ACCURACY_VOLTAGE)
    }

    @Test
    fun `unchanged chart and scan preferences are not rewritten`() {
        interactor.setIsShowAllGraphPoint(false)
        interactor.setGraphDrawDots(false)
        interactor.setBackgroundScanMode(BackgroundScanModes.BACKGROUND)
        interactor.setBackgroundScanInterval(15)
        interactor.setGraphViewPeriod(24)

        verify(preferencesRepository, never()).setNetworkSetting(anyOrNull(), anyOrNull(), anyOrNull())
        verify(preferencesRepository, never()).setBackgroundScanMode(anyOrNull())
        verify(preferencesRepository, never()).setBackgroundScanInterval(anyOrNull())
        verify(preferencesRepository, never()).setGraphViewPeriodHours(anyOrNull())
    }

    @Test
    fun `changed chart display setting is persisted and scheduled for cloud sync`() {
        interactor.setGraphDrawDots(true)

        verify(preferencesRepository).setNetworkSetting(
            eq(NetworkSettingNames.CHART_DRAW_DOTS),
            eq("true"),
            any())
        verify(networkApplicationSettings).updateNetworkSetting(NetworkSettingNames.CHART_DRAW_DOTS)
    }

    @Test
    fun `cloud settings are shown only for signed in users with synced network sensors`() {
        whenever(preferencesRepository.signedIn()).thenReturn(true)
        whenever(sensorSettingsRepository.getSensorSettings()).thenReturn(listOf(
            SensorSettings(networkSensor = true, networkLastSync = java.util.Date()),
        ))

        assertTrue(interactor.shouldShowCloudMode())

        whenever(preferencesRepository.signedIn()).thenReturn(false)
        assertFalse(interactor.shouldShowCloudMode())
    }

    @Test
    fun `alert toggles store inverse disable flags and queue both settings`() {
        interactor.setEmailAlerts(true)
        interactor.setPushAlerts(false)

        verify(preferencesRepository).setNetworkSetting(
            eq(NetworkSettingNames.DISABLE_EMAIL_NOTIFICATIONS),
            eq("false"),
            any())
        verify(preferencesRepository).setNetworkSetting(
            eq(NetworkSettingNames.DISABLE_PUSH_NOTIFICATIONS),
            eq("true"),
            any())
        verify(networkApplicationSettings).updateNetworkSetting(NetworkSettingNames.DISABLE_EMAIL_NOTIFICATIONS)
        verify(networkApplicationSettings).updateNetworkSetting(NetworkSettingNames.DISABLE_PUSH_NOTIFICATIONS)
    }
}
