package com.ruuvi.station.database.domain

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.raizlabs.android.dbflow.config.FlowConfig
import com.raizlabs.android.dbflow.config.FlowManager
import com.ruuvi.station.database.tables.SensorSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date
import org.mockito.kotlin.*

/** The sync's and the history download's timestamps, against a real SQLite database. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SensorSettingsSyncTimestampsTest {
    private val repository = SensorSettingsRepository()

    @Before
    fun setUp() {
        FlowManager.init(FlowConfig.Builder(ApplicationProvider.getApplicationContext()).build())
    }

    @After
    fun tearDown() {
        FlowManager.destroy()
    }

    @Test
    fun `each timestamp is stored in its own column and leaves the rest of the row alone`() {
        SensorSettings(SENSOR_ID, Date(0L), name = "Sensor").insert()

        repository.updateNetworkHistoryLastSync(SENSOR_ID, Date(10_000L))
        repository.updateNetworkLastSync(SENSOR_ID, Date(30_000L))

        val stored = repository.getSensorSettings(SENSOR_ID)!!
        assertEquals(Date(10_000L), stored.networkHistoryLastSync)
        assertEquals(Date(30_000L), stored.networkLastSync)
        assertEquals("Sensor", stored.name)
    }

    @Test
    fun `timestamps of a deleted sensor do not create its settings again`() {
        repository.updateNetworkLastSync(SENSOR_ID, Date(30_000L))
        repository.updateNetworkHistoryLastSync(SENSOR_ID, Date(10_000L))

        assertNull(repository.getSensorSettings(SENSOR_ID))
    }

    @Test
    fun `unrelated settings writers cannot restore an allowance from a stale row`() {
        SensorSettings(SENSOR_ID, Date(0), maxHistoryDays = 10).insert()
        val stale = repository.getSensorSettings(SENSOR_ID)!!
        val writer = spy(repository)
        doReturn(stale).whenever(writer).getSensorSettings(SENSOR_ID)
        repository.updateHistoryAllowance(SENSOR_ID, 1096)
        val writes = listOf<() -> Unit>(
            { writer.updateSensorName(SENSOR_ID, "Renamed") },
            { writer.setSensorTemperatureCalibrationOffset(SENSOR_ID, 2.0) },
            { writer.clearTemperatureCalibration(SENSOR_ID) },
            { writer.setSensorPressureCalibrationOffset(SENSOR_ID, 3.0) },
            { writer.clearPressureCalibration(SENSOR_ID) },
            { writer.setSensorHumidityOffset(SENSOR_ID, 4.0) },
            { writer.clearHumidityCalibration(SENSOR_ID) },
            { writer.setDefaultSensorBackground(SENSOR_ID, 1) },
            { writer.updateSensorBackground(SENSOR_ID, "local", 2, null) },
            { writer.updateNetworkBackground(SENSOR_ID, "network") },
            { writer.setSensorOwner(SENSOR_ID, "synthetic@example.invalid", true) },
            { writer.updateLastSync(SENSOR_ID, Date(123)) },
            { writer.clearLastSync(SENSOR_ID) },
            { writer.setSensorFirmware(SENSOR_ID, "1.0") },
            { writer.updateUseDefaultSensorOrder(SENSOR_ID, false, 100) },
            { writer.newDisplayOrder(SENSOR_ID, "temperature", 100) },
            { writer.newDescription(SENSOR_ID, "Description", 100) },
            { stale.updateImageUrlFromNetwork("synthetic.png") }
        )
        writes.forEach { write ->
            write()
            assertEquals(1096, repository.getSensorSettings(SENSOR_ID)!!.maxHistoryDays)
        }
        val stored = repository.getSensorSettings(SENSOR_ID)!!
        assertEquals("Renamed", stored.name)
        assertEquals("Description", stored.description)
        assertEquals("synthetic.png", stored.imageUrl)
        val info = com.ruuvi.station.network.data.response.SensorsDenseInfo(SENSOR_ID,
            "synthetic@example.invalid", "Cloud name", "", false, false, 1.0, 2.0, 3.0,
            emptyList(), emptyList(), 200,
            com.ruuvi.station.network.data.response.SensorSubscription(10, 1, false, false, "Basic"),
            null, emptyList(), emptyList())
        stale.updateFromNetwork(info)
        assertEquals(1096, repository.getSensorSettings(SENSOR_ID)!!.maxHistoryDays)
        assertEquals("Cloud name", repository.getSensorSettings(SENSOR_ID)!!.name)
    }

    private companion object {
        const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
    }
}
