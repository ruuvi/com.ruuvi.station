package com.ruuvi.station.database.domain

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.raizlabs.android.dbflow.config.FlowConfig
import com.raizlabs.android.dbflow.config.FlowManager
import com.ruuvi.station.database.tables.TagSensorReading
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

/** bulkInsert against a real SQLite database: its duplicate check is partly an SQL query. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SensorHistoryBulkInsertTest {
    private val repository = SensorHistoryRepository()

    @Before
    fun setUp() {
        FlowManager.init(FlowConfig.Builder(ApplicationProvider.getApplicationContext()).build())
    }

    @After
    fun tearDown() {
        FlowManager.destroy()
    }

    @Test
    fun `a single point already stored is not inserted again`() {
        repository.bulkInsert(SENSOR_ID, listOf(reading(10_000L)))

        repository.bulkInsert(SENSOR_ID, listOf(reading(10_000L)))

        assertEquals(listOf(10_000L), storedTimes())
    }

    @Test
    fun `a point stored just before the earliest new point is a duplicate`() {
        repository.bulkInsert(SENSOR_ID, listOf(reading(9_000L)))

        repository.bulkInsert(SENSOR_ID, listOf(reading(10_000L), reading(20_000L)))

        assertEquals(listOf(9_000L, 20_000L), storedTimes())
    }

    @Test
    fun `a point stored just after the newest new point is a duplicate`() {
        repository.bulkInsert(SENSOR_ID, listOf(reading(21_000L)))

        repository.bulkInsert(SENSOR_ID, listOf(reading(10_000L), reading(20_000L)))

        assertEquals(listOf(10_000L, 21_000L), storedTimes())
    }

    @Test
    fun `history download after the latest measurement stores each point once`() {
        // The sync stores the latest measurement, then the graph's download returns it in a page.
        repository.bulkInsert(SENSOR_ID, listOf(reading(30_000L)))

        repository.bulkInsert(SENSOR_ID, listOf(reading(10_000L), reading(20_000L), reading(30_000L)))

        assertEquals(listOf(10_000L, 20_000L, 30_000L), storedTimes())
    }

    @Test
    fun `latest measurement after the history download is not stored again`() {
        repository.bulkInsert(SENSOR_ID, listOf(reading(10_000L), reading(20_000L)))

        repository.bulkInsert(SENSOR_ID, listOf(reading(20_000L)))

        assertEquals(listOf(10_000L, 20_000L), storedTimes())
    }

    @Test
    fun `points of other sensors do not hide new points`() {
        repository.bulkInsert(OTHER_SENSOR_ID, listOf(reading(10_000L, OTHER_SENSOR_ID)))

        repository.bulkInsert(SENSOR_ID, listOf(reading(10_000L)))

        assertEquals(listOf(10_000L), storedTimes())
    }

    @Test
    fun `more points than one insert statement holds are all stored`() {
        val count = SensorHistoryRepository.BULK_INSERT_BATCH_SIZE * 2 + 1
        val readings = (0 until count).map { reading(it * 60_000L) }

        repository.bulkInsert(SENSOR_ID, readings)

        assertEquals(readings.map { it.createdAt.time }, storedTimes())
    }

    private fun storedTimes(): List<Long> =
        repository.getHistory(SENSOR_ID, Date(Long.MIN_VALUE)).map { it.createdAt.time }

    private fun reading(time: Long, sensorId: String = SENSOR_ID) =
        TagSensorReading(ruuviTagId = sensorId, createdAt = Date(time), temperature = 20.0)

    private companion object {
        const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
        const val OTHER_SENSOR_ID = "11:22:33:44:55:66"
    }
}
