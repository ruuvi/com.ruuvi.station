package com.ruuvi.station.network.domain

import com.ruuvi.station.alarm.domain.AlarmType
import com.ruuvi.station.database.domain.AlarmRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.tables.Alarm
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.network.data.response.NetworkAlertItem
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Date

class NetworkAlertsSyncInteractorTest {
    private val alarmRepository = mock<AlarmRepository>()
    private val sensorSettingsRepository = mock<SensorSettingsRepository>()
    private val networkInteractor = mock<RuuviNetworkInteractor>()
    private val interactor = NetworkAlertsSyncInteractor(
        alarmRepository,
        sensorSettingsRepository,
        networkInteractor,
    )

    @Before
    fun setUp() {
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(SensorSettings(SYNC_SENSOR_ID))
        whenever(alarmRepository.getForSensor(any())).thenReturn(emptyList())
    }

    @Test
    fun `newer cloud alert replaces local values while preserving the local mute`() {
        val mutedTill = Date(50_000L)
        val local = localAlert(timestamp = 100L).copy(mutedTill = mutedTill)
        whenever(alarmRepository.getForSensor(SYNC_SENSOR_ID)).thenReturn(listOf(local))
        val cloud = cloudAlert(timestamp = 200L).copy(enabled = false)

        syncAlerts(cloud)

        verify(alarmRepository, times(1)).upsertAlarm(
            sensorId = SYNC_SENSOR_ID,
            min = cloud.min,
            max = cloud.max,
            enabled = false,
            type = AlarmType.TEMPERATURE.value,
            description = cloud.description,
            mutedTill = mutedTill,
            timestamp = 200L,
            )
        verify(networkInteractor, never()).setAlert(anyOrNull())
    }

    @Test
    fun `newer local alert is uploaded without applying stale cloud data`() {
        val local = localAlert(timestamp = 300L)
        whenever(alarmRepository.getForSensor(SYNC_SENSOR_ID)).thenReturn(listOf(local))

        syncAlerts(cloudAlert(timestamp = 200L))

        verify(networkInteractor, times(1)).setAlert(local)
        verifyNoLocalWrites()
    }

    @Test
    fun `equal alert timestamps cause no writes in either direction`() {
        whenever(alarmRepository.getForSensor(SYNC_SENSOR_ID)).thenReturn(listOf(localAlert(timestamp = 200L)))

        syncAlerts(cloudAlert(timestamp = 200L))

        verify(networkInteractor, never()).setAlert(anyOrNull())
        verifyNoLocalWrites()
    }

    @Test
    fun `local alert missing from cloud is uploaded including disabled alerts`() {
        val local = localAlert(timestamp = 0L).copy(enabled = false)
        whenever(alarmRepository.getForSensor(SYNC_SENSOR_ID)).thenReturn(listOf(local))

        syncAlerts()

        verify(networkInteractor, times(1)).setAlert(local)
        verifyNoLocalWrites()
    }

    @Test
    fun `every supported cloud alert type is saved using its database type`() {
        val types = AlarmType.entries.filter { it.networkCode != null }
        val alerts = types.map { cloudAlert(timestamp = 200L).copy(type = requireNotNull(it.networkCode)) }

        syncAlerts(*alerts.toTypedArray())

        types.forEach { type ->
            verify(alarmRepository, times(1)).upsertAlarm(
                sensorId = SYNC_SENSOR_ID,
                min = -10.0,
                max = 30.0,
                enabled = true,
                type = type.value,
                description = "Cloud alert",
                mutedTill = null,
                timestamp = 200L,
                )
        }
        verify(networkInteractor, never()).setAlert(anyOrNull())
    }

    @Test
    fun `unknown cloud alert type is ignored without blocking known alerts`() {
        val known = cloudAlert(timestamp = 200L)

        syncAlerts(known.copy(type = "future-alert"), known)

        verify(alarmRepository, times(1)).upsertAlarm(
            SYNC_SENSOR_ID, known.min, known.max, AlarmType.TEMPERATURE.value,
            known.enabled, known.description, null, known.lastUpdated,
            )
        verify(alarmRepository, times(1)).upsertAlarm(any(), any(), any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `alerts for sensors without local settings are ignored`() {
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(null)

        syncAlerts(cloudAlert(timestamp = 200L))

        verify(alarmRepository, never()).getForSensor(anyOrNull())
        verify(networkInteractor, never()).setAlert(anyOrNull())
        verifyNoLocalWrites()
    }

    @Test
    fun `missing response data does not read or change alerts`() {
        interactor.updateAlertsFromNetwork(denseResponse().copy(data = null))

        verify(sensorSettingsRepository, never()).getSensorSettings(anyOrNull())
        verify(alarmRepository, never()).getForSensor(anyOrNull())
        verify(networkInteractor, never()).setAlert(anyOrNull())
        verifyNoLocalWrites()
    }

    @Test
    fun `timestamp conflicts are resolved independently for each alert type`() {
        val temperature = localAlert(timestamp = 300L)
        val humidityMute = Date(60_000L)
        val humidity = localAlert(timestamp = 100L).copy(type = AlarmType.HUMIDITY.value, mutedTill = humidityMute)
        whenever(alarmRepository.getForSensor(SYNC_SENSOR_ID)).thenReturn(listOf(humidity, temperature))

        syncAlerts(
            cloudAlert(timestamp = 200L),
            cloudAlert(timestamp = 200L).copy(type = "humidity"),
        )

        verify(networkInteractor, times(1)).setAlert(temperature)
        verify(networkInteractor, times(1)).setAlert(any())
        verify(alarmRepository, times(1)).upsertAlarm(
            SYNC_SENSOR_ID, -10.0, 30.0, AlarmType.HUMIDITY.value,
            true, "Cloud alert", humidityMute, 200L,
            )
        verify(alarmRepository, times(1)).upsertAlarm(any(), any(), any(), any(), any(), any(), anyOrNull(), any())
    }

    private fun syncAlerts(vararg alerts: NetworkAlertItem) {
        interactor.updateAlertsFromNetwork(denseResponse(denseSensor().copy(alerts = alerts.toList())))
    }

    private fun verifyNoLocalWrites() {
        verify(alarmRepository, never())
            .upsertAlarm(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    private fun localAlert(timestamp: Long) = Alarm(
        ruuviTagId = SYNC_SENSOR_ID,
        type = AlarmType.TEMPERATURE.value,
        min = 0.0,
        max = 20.0,
        enabled = true,
        customDescription = "Local alert",
        lastUpdated = timestamp,
    )

    private fun cloudAlert(timestamp: Long) = NetworkAlertItem(
        type = "temperature",
        min = -10.0,
        max = 30.0,
        enabled = true,
        description = "Cloud alert",
        lastUpdated = timestamp,
    )
}
