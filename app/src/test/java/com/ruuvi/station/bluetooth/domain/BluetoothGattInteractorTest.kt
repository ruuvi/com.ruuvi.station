package com.ruuvi.station.bluetooth.domain

import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.bluetooth.BluetoothInteractor
import com.ruuvi.station.bluetooth.contract.IRuuviGattListener
import com.ruuvi.station.bluetooth.contract.LogReading
import com.ruuvi.station.bluetooth.model.GattSyncStatus
import com.ruuvi.station.bluetooth.model.SyncProgress
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.dataforwarding.domain.DataForwardingSender
import com.ruuvi.station.firebase.domain.FirebaseInteractor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Date

class BluetoothGattInteractorTest {
    private val bluetoothInteractor = mock<BluetoothInteractor>()
    private val sensorHistoryRepository = mock<SensorHistoryRepository>()
    private val sensorSettingsRepository = mock<SensorSettingsRepository>()
    private val firebaseInteractor = mock<FirebaseInteractor>()
    private val dataForwardingSender = mock<DataForwardingSender>()
    private val preferencesRepository = mock<PreferencesRepository>()
    private val interactor = BluetoothGattInteractor(
        interactor = bluetoothInteractor,
        tagRepository = mock<TagRepository>(),
        sensorSettingsRepository = sensorSettingsRepository,
        sensorHistoryRepository = sensorHistoryRepository,
        firebaseInteractor = firebaseInteractor,
        dataForwardingSender = dataForwardingSender,
        preferencesRepository = preferencesRepository
    )

    @Test
    fun `saving GATT readings converts log records before storing them`() {
        val sensorId = "AA:BB:CC:DD:EE:FF"
        val timestamp = Date(1_000L)
        val log = mock<LogReading>()
        val savedReadings = argumentCaptor<List<TagSensorReading>>()
        whenever(log.id).thenReturn(sensorId)
        whenever(log.date).thenReturn(timestamp)
        whenever(log.temperature).thenReturn(21.5)

        interactor.saveGattReadings(sensorId, listOf(log))

        verify(sensorHistoryRepository).bulkInsert(eq(sensorId), savedReadings.capture())
        val reading = savedReadings.lastValue.single()
        assertEquals(sensorId, reading.ruuviTagId)
        assertEquals(timestamp, reading.createdAt)
        assertEquals(21.5, reading.temperature)
        verify(firebaseInteractor).logGattSync(1)
        verify(sensorSettingsRepository).updateLastSync(eq(sensorId), any())
    }

    @Test
    fun `GATT callbacks update status forward readings and complete the session`() {
        val sensorId = "AA:BB:CC:DD:EE:FF"
        val listener = argumentCaptor<IRuuviGattListener>()
        val sensorSettings = mock<SensorSettings>()
        val log = logReading(sensorId)
        whenever(bluetoothInteractor.readLogs(eq(sensorId), any(), listener.capture())).thenReturn(true)
        whenever(preferencesRepository.getDataForwardingDuringSyncEnabled()).thenReturn(true)
        whenever(preferencesRepository.getDataForwardingUrl()).thenReturn("https://example.com")
        whenever(sensorSettingsRepository.getSensorSettings(sensorId)).thenReturn(sensorSettings)

        assertTrue(interactor.readLogs(sensorId, Date()))
        assertEquals(SyncProgress.CONNECTING, interactor.syncStatusFlow.value?.syncProgress)
        assertTrue(interactor.isSyncInProgress(sensorId))

        listener.lastValue.connected(true)
        assertEquals(SyncProgress.READING_INFO, interactor.syncStatusFlow.value?.syncProgress)
        listener.lastValue.deviceInfo("Ruuvi Air", "1.0.0", true, null)
        assertEquals(SyncProgress.READING_DATA, interactor.syncStatusFlow.value?.syncProgress)
        listener.lastValue.syncProgress(9)
        assertEquals(0, interactor.syncStatusFlow.value?.syncedDataPoints)
        listener.lastValue.syncProgress(10)
        assertEquals(10, interactor.syncStatusFlow.value?.syncedDataPoints)
        listener.lastValue.dataReady(listOf(log))
        assertEquals(SyncProgress.SAVING_DATA, interactor.syncStatusFlow.value?.syncProgress)
        verify(dataForwardingSender).sendGattSyncData(listOf(log), sensorSettings)

        listener.lastValue.connected(false)
        assertEquals(SyncProgress.DONE, interactor.syncStatusFlow.value?.syncProgress)
        assertFalse(interactor.isSyncInProgress(sensorId))

        interactor.resetGattStatus(sensorId)
        assertEquals(SyncProgress.STILL, interactor.syncStatusFlow.value?.syncProgress)
    }

    @Test
    fun `disconnecting before data is saved marks the session disconnected`() {
        val sensorId = "AA:BB:CC:DD:EE:FF"
        val listener = argumentCaptor<IRuuviGattListener>()
        whenever(bluetoothInteractor.readLogs(eq(sensorId), any(), listener.capture())).thenReturn(true)

        interactor.readLogs(sensorId, Date())
        listener.lastValue.connected(false)

        assertEquals(SyncProgress.DISCONNECTED, interactor.syncStatusFlow.value?.syncProgress)
        assertFalse(interactor.isSyncInProgress(sensorId))
    }

    @Test
    fun `GATT status retains whether the download is automatic`() {
        val sensorId = "AA:BB:CC:DD:EE:FF"
        val listener = argumentCaptor<IRuuviGattListener>()
        whenever(bluetoothInteractor.readLogs(eq(sensorId), any(), listener.capture())).thenReturn(true)

        interactor.readLogs(sensorId, Date(), manualSync = false)
        assertFalse(interactor.syncStatusFlow.value?.manualSync ?: true)

        listener.lastValue.connected(true)
        assertFalse(interactor.syncStatusFlow.value?.manualSync ?: true)

        listener.lastValue.deviceInfo("Ruuvi Air", "1.0.0", false, null)
        assertFalse(interactor.syncStatusFlow.value?.manualSync ?: true)
    }

    @Test
    fun `unsupported missing and failed GATT sessions are terminal`() {
        val sensorId = "AA:BB:CC:DD:EE:FF"
        val listener = argumentCaptor<IRuuviGattListener>()
        whenever(bluetoothInteractor.readLogs(eq(sensorId), any(), listener.capture())).thenReturn(true)

        interactor.readLogs(sensorId, Date())
        listener.lastValue.deviceInfo("Ruuvi Air", "1.0.0", false, null)
        assertEquals(SyncProgress.NOT_SUPPORTED, interactor.syncStatusFlow.value?.syncProgress)
        assertFalse(interactor.isSyncInProgress(sensorId))

        interactor.readLogs(sensorId, Date())
        listener.lastValue.error("Connection failed")
        assertEquals(SyncProgress.ERROR, interactor.syncStatusFlow.value?.syncProgress)
        assertFalse(interactor.isSyncInProgress(sensorId))

        whenever(bluetoothInteractor.readLogs(eq(sensorId), any(), any())).thenReturn(false)
        assertFalse(interactor.readLogs(sensorId, Date()))
        assertEquals(SyncProgress.NOT_FOUND, interactor.syncStatusFlow.value?.syncProgress)
        assertFalse(interactor.isSyncInProgress(sensorId))
    }

    @Test
    fun `duplicate GATT download does not start another session`() {
        val sensorId = "AA:BB:CC:DD:EE:FF"
        whenever(bluetoothInteractor.readLogs(eq(sensorId), any(), any())).thenReturn(true)

        assertTrue(interactor.readLogs(sensorId, Date()))
        assertFalse(interactor.readLogs(sensorId, Date()))

        verify(bluetoothInteractor, times(1)).readLogs(eq(sensorId), any(), any())
    }

    @Test
    fun `GATT progress is tracked independently for each sensor`() = runBlocking<Unit> {
        val firstSensorId = "AA:BB:CC:DD:EE:FF"
        val secondSensorId = "11:22:33:44:55:66"
        interactor.setSyncStatus(GattSyncStatus(firstSensorId, SyncProgress.READING_DATA))
        interactor.setSyncStatus(GattSyncStatus(secondSensorId, SyncProgress.SAVING_DATA))

        assertEquals(
            SyncProgress.READING_DATA,
            interactor.getSyncStatusFlow(firstSensorId).first()?.syncProgress
        )
        assertEquals(
            SyncProgress.SAVING_DATA,
            interactor.getSyncStatusFlow(secondSensorId).first()?.syncProgress
        )
    }

    private fun logReading(sensorId: String): LogReading = mock<LogReading>().also {
        whenever(it.id).thenReturn(sensorId)
        whenever(it.date).thenReturn(Date(1_000L))
    }
}
