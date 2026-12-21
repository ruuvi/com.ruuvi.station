package com.ruuvi.station.bluetooth

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.raizlabs.android.dbflow.config.FlowManager
import com.ruuvi.station.alarm.domain.AlarmCheckInteractor
import com.ruuvi.station.app.preferences.GlobalSettings
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.bluetooth.contract.FoundRuuviTag
import com.ruuvi.station.bluetooth.domain.AutomaticGattSyncInteractor
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.tables.RuuviTagEntity
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.dataforwarding.domain.DataForwardingSender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DefaultOnTagFoundListenerTest {
    private val context = mock<Context>()
    private val preferencesRepository = mock<PreferencesRepository>()
    private val dataForwardingSender = mock<DataForwardingSender>()
    private val repository = mock<TagRepository>()
    private val alarmCheckInteractor = mock<AlarmCheckInteractor>()
    private val sensorSettingsRepository = mock<SensorSettingsRepository>()
    private val sensorHistoryRepository = mock<SensorHistoryRepository>()
    private val automaticGattSyncInteractor = mock<AutomaticGattSyncInteractor>()
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val persistedReadings = mutableListOf<TagSensorReading>()
    private val refreshedSensors = mutableListOf<String>()
    private var now = 1_000_000L

    @Before
    fun setUp() {
        FlowManager.init(ApplicationProvider.getApplicationContext())
        whenever(preferencesRepository.getBackgroundScanInterval()).thenReturn(60)
    }

    @Test
    fun `new valid sensor is saved with the current timestamp`() {
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(null)
        val listener = listener()

        listener.onTagFound(tag())
        scope.advanceUntilIdle()

        verify(repository).saveTag(
            argThat { id == SENSOR_ID && updateAt == Date(now) },
        )
        verifyNoInteractions(sensorSettingsRepository)
    }

    @Test
    fun `invalid RSSI and descending air particulate values are dropped`() {
        val listener = listener()

        listener.onTagFound(tag(rssi = 1))
        listOf(
            listOf(2.0, 1.0, 3.0, 4.0),
            listOf(1.0, 3.0, 2.0, 4.0),
            listOf(1.0, 2.0, 4.0, 3.0),
        ).forEach { particulateValues ->
            listener.onTagFound(
                tag(
                    dataFormat = AIR_DATA_FORMAT,
                    pm1 = particulateValues[0],
                    pm25 = particulateValues[1],
                    pm4 = particulateValues[2],
                    pm10 = particulateValues[3],
                ),
            )
        }
        scope.advanceUntilIdle()

        verify(repository, never()).getTagById(any())
    }

    @Test
    fun `existing sensor without settings only updates latest advertisement`() {
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(RuuviTagEntity(id = SENSOR_ID))
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(null)
        val listener = listener()

        listener.onTagFound(tag())
        scope.advanceUntilIdle()

        verify(repository).updateTag(any())
        verifyNoInteractions(automaticGattSyncInteractor)
        verifyNoInteractions(alarmCheckInteractor)
        assertTrue(persistedReadings.isEmpty())
    }

    @Test
    fun `favorite readings are throttled in background and resume after interval`() {
        val existingTag = RuuviTagEntity(id = SENSOR_ID, favorite = true)
        val settings = SensorSettings(id = SENSOR_ID)
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(existingTag)
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(settings)
        val listener = listener()

        listener.onTagFound(tag())
        scope.advanceUntilIdle()
        listener.onTagFound(tag())
        scope.advanceUntilIdle()
        now += 61_000L
        listener.onTagFound(tag())
        scope.advanceUntilIdle()

        assertEquals(2, persistedReadings.size)
        assertEquals(listOf(SENSOR_ID, SENSOR_ID), refreshedSensors)
        verify(dataForwardingSender, times(2)).sendData(any(), eq(settings))
        verify(repository, org.mockito.kotlin.times(3)).updateTag(any())
        verify(alarmCheckInteractor, times(3)).checkAlarmsForSensor(any(), eq(settings), localOnly = eq(false))
    }

    @Test
    fun `foreground reading starts automatic sync and bypasses background throttle`() {
        val settings = SensorSettings(id = SENSOR_ID, lastSync = Date(500L))
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(RuuviTagEntity(id = SENSOR_ID))
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(settings)
        val listener = listener().apply { isForeground = true }

        listener.onTagFound(
            tag(
                dataFormat = AIR_DATA_FORMAT,
                pm1 = 1.0,
                pm25 = 2.0,
                pm4 = 3.0,
                pm10 = 4.0,
            ),
        )
        scope.advanceUntilIdle()

        verify(automaticGattSyncInteractor).syncIfEligible(
            sensorId = SENSOR_ID,
            lastSync = settings.lastSync,
            isAir = true,
            networkSensor = false,
            )
        assertEquals(1, persistedReadings.size)
    }

    @Test
    fun `cloud mode leaves synced network sensor unchanged after automatic sync check`() {
        val settings = SensorSettings(
            id = SENSOR_ID,
            networkSensor = true,
            networkLastSync = Date(500L),
        )
        whenever(preferencesRepository.signedIn()).thenReturn(true)
        whenever(preferencesRepository.isCloudModeEnabled()).thenReturn(true)
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(RuuviTagEntity(id = SENSOR_ID))
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(settings)
        val listener = listener().apply { isForeground = true }

        listener.onTagFound(tag())
        scope.advanceUntilIdle()

        verify(automaticGattSyncInteractor).syncIfEligible(SENSOR_ID, null, false, true)
        verify(repository, never()).updateTag(any())
        verify(alarmCheckInteractor).checkAlarmsForSensor(any(), eq(settings), localOnly = eq(true))
        org.mockito.kotlin.verifyNoMoreInteractions(alarmCheckInteractor)
        assertTrue(persistedReadings.isEmpty())
    }

    @Test
    fun `automatic sync is attempted when updating the tag throws`() {
        val settings = SensorSettings(id = SENSOR_ID, lastSync = Date(500L))
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(RuuviTagEntity(id = SENSOR_ID))
        whenever(repository.updateTag(any())).thenThrow(IllegalStateException())
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(settings)
        val listener = listener().apply { isForeground = true }

        listener.onTagFound(tag(dataFormat = AIR_DATA_FORMAT))
        scope.advanceUntilIdle()

        verify(automaticGattSyncInteractor).syncIfEligible(
            SENSOR_ID,
            settings.lastSync,
            true,
            false,
            )
    }

    @Test
    fun `automatic sync is attempted when saving a favorite reading throws`() {
        val settings = SensorSettings(id = SENSOR_ID, lastSync = Date(500L))
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(RuuviTagEntity(id = SENSOR_ID))
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(settings)
        val listener = listener(
            persistReading = { throw IllegalStateException() },
        ).apply { isForeground = true }

        listener.onTagFound(tag(dataFormat = AIR_DATA_FORMAT))
        scope.advanceUntilIdle()

        verify(automaticGattSyncInteractor).syncIfEligible(
            SENSOR_ID,
            settings.lastSync,
            true,
            false,
            )
    }

    @Test
    fun `automatic sync is attempted when checking alarms throws`() {
        val settings = SensorSettings(id = SENSOR_ID, lastSync = Date(500L))
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(RuuviTagEntity(id = SENSOR_ID))
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(settings)
        whenever(alarmCheckInteractor.checkAlarmsForSensor(any(), eq(settings), localOnly = eq(false))).thenThrow(IllegalStateException())
        val listener = listener().apply { isForeground = true }

        listener.onTagFound(tag(dataFormat = AIR_DATA_FORMAT))
        scope.advanceUntilIdle()

        verify(automaticGattSyncInteractor).syncIfEligible(
            SENSOR_ID,
            settings.lastSync,
            true,
            false,
            )
    }

    @Test
    fun `legacy air readings are forwarded at the normal interval without saving history`() {
        setExtendedAdvertisingSupport(false)
        val settings = SensorSettings(id = SENSOR_ID)
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(RuuviTagEntity(id = SENSOR_ID))
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(settings)
        val listener = listener()

        listener.onTagFound(tag(dataFormat = 0x06, pm25 = 2.5))
        scope.advanceUntilIdle()
        listener.onTagFound(tag(dataFormat = 0x06, pm25 = 3.0))
        scope.advanceUntilIdle()
        now += 61_000L
        listener.onTagFound(tag(dataFormat = 0xF0, pm25 = 4.0))
        scope.advanceUntilIdle()

        verify(dataForwardingSender).sendData(argThat { dataFormat == 0x06 && pm25 == 2.5 }, eq(settings))
        verify(dataForwardingSender).sendData(argThat { dataFormat == 0xF0 && pm25 == 4.0 }, eq(settings))
        verify(dataForwardingSender, times(2)).sendData(any(), eq(settings))
        verify(repository, times(3)).updateTag(any())
        verify(alarmCheckInteractor, times(3)).checkAlarmsForSensor(any(), eq(settings), localOnly = eq(false))
        assertTrue(persistedReadings.isEmpty())
        assertTrue(refreshedSensors.isEmpty())
    }

    @Test
    fun `extended air reading is forwarded and saved after legacy readings`() {
        val settings = SensorSettings(id = SENSOR_ID)
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(RuuviTagEntity(id = SENSOR_ID))
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(settings)
        val listener = listener()

        listener.onTagFound(tag(dataFormat = 0x06, pm25 = 2.5))
        scope.advanceUntilIdle()
        now += 61_000L
        listener.onTagFound(tag(dataFormat = 0xE1, pm1 = 1.0, pm25 = 2.5, pm4 = 3.0, pm10 = 4.0))
        scope.advanceUntilIdle()

        verify(dataForwardingSender).sendData(argThat { dataFormat == 0x06 && pm25 == 2.5 }, eq(settings))
        verify(dataForwardingSender).sendData(argThat { dataFormat == 0xE1 && pm1 == 1.0 }, eq(settings))
        assertEquals(1, persistedReadings.size)
        assertEquals(listOf(SENSOR_ID), refreshedSensors)
    }

    @Test
    fun `old history cleanup runs at most once per ten minute window`() {
        val listener = listener()
        now += 10 * 60 * 1_000L + 1

        listener.onTagFound(FoundRuuviTag())
        listener.onTagFound(FoundRuuviTag())
        scope.advanceUntilIdle()

        verify(sensorHistoryRepository, times(1)).removeOlderThan(GlobalSettings.historyLengthHours)
    }

    @Test
    fun `legacy air packets are dropped when extended advertising is supported`() {
        setExtendedAdvertisingSupport(true)
        val listener = listener()

        listener.onTagFound(tag(dataFormat = 0x06))
        listener.onTagFound(tag(dataFormat = 0xF0))
        scope.advanceUntilIdle()

        verifyNoInteractions(repository, alarmCheckInteractor, dataForwardingSender)
        assertTrue(persistedReadings.isEmpty())
    }

    @Test
    fun `legacy air reading can be forwarded when the Bluetooth adapter is unavailable`() {
        val manager = mock<BluetoothManager>()
        whenever(context.getSystemService(BluetoothManager::class.java)).thenReturn(manager)
        val settings = SensorSettings(id = SENSOR_ID)
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(RuuviTagEntity(id = SENSOR_ID))
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(settings)

        listener().onTagFound(tag(dataFormat = 0x06, pm25 = 2.5))
        scope.advanceUntilIdle()

        verify(dataForwardingSender).sendData(argThat { dataFormat == 0x06 && pm25 == 2.5 }, eq(settings))
    }

    @Test
    fun `extended advertising support is read from the adapter only once`() {
        setExtendedAdvertisingSupport(true)
        val listener = listener()

        repeat(3) { listener.onTagFound(tag(dataFormat = 0x06)) }
        scope.advanceUntilIdle()

        verify(context, times(1)).getSystemService(BluetoothManager::class.java)
        verifyNoInteractions(repository, dataForwardingSender)
    }

    @Test
    fun `support is not cached while Bluetooth is off`() {
        val manager = mock<BluetoothManager>()
        val adapter = mock<BluetoothAdapter>()
        whenever(context.getSystemService(BluetoothManager::class.java)).thenReturn(manager)
        whenever(manager.adapter).thenReturn(adapter)
        whenever(adapter.isEnabled).thenReturn(false, true)
        whenever(adapter.isLeExtendedAdvertisingSupported).thenReturn(true)
        whenever(repository.getTagById(SENSOR_ID)).thenReturn(null)
        val listener = listener()

        listener.onTagFound(tag(dataFormat = 0x06))
        scope.advanceUntilIdle()
        listener.onTagFound(tag(dataFormat = 0x06))
        scope.advanceUntilIdle()

        verify(repository, times(1)).saveTag(any())
    }

    private fun setExtendedAdvertisingSupport(supported: Boolean) {
        val manager = mock<BluetoothManager>()
        val adapter = mock<BluetoothAdapter>()
        whenever(context.getSystemService(BluetoothManager::class.java)).thenReturn(manager)
        whenever(manager.adapter).thenReturn(adapter)
        whenever(adapter.isEnabled).thenReturn(true)
        whenever(adapter.isLeExtendedAdvertisingSupported).thenReturn(supported)
    }

    private fun listener(
        persistReading: (TagSensorReading) -> Unit = persistedReadings::add,
    ): DefaultOnTagFoundListener = DefaultOnTagFoundListener(
        context = context,
        preferencesRepository = preferencesRepository,
        dataForwardingSender = dataForwardingSender,
        repository = repository,
        alarmCheckInteractor = alarmCheckInteractor,
        sensorSettingsRepository = sensorSettingsRepository,
        sensorHistoryRepository = sensorHistoryRepository,
        automaticGattSyncInteractor = automaticGattSyncInteractor,
        ioScope = CoroutineScope(scope.coroutineContext),
        currentTimeMillis = { now },
        persistReading = persistReading,
        refreshWidgets = { _, sensorId -> refreshedSensors.add(sensorId) },
    )

    private fun tag(
        rssi: Int = -50,
        dataFormat: Int = 5,
        pm1: Double? = null,
        pm25: Double? = null,
        pm4: Double? = null,
        pm10: Double? = null,
    ) = FoundRuuviTag(
        id = SENSOR_ID,
        rssi = rssi,
        dataFormat = dataFormat,
        pm1 = pm1,
        pm25 = pm25,
        pm4 = pm4,
        pm10 = pm10,
    )

    private companion object {
        const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
        const val AIR_DATA_FORMAT = 0xE0
    }
}
