package com.ruuvi.station.database.domain

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.raizlabs.android.dbflow.config.FlowConfig
import com.raizlabs.android.dbflow.config.FlowManager
import com.ruuvi.station.database.domain.SensorHistoryRepository.Companion.prunedHistoryQuery
import com.ruuvi.station.database.domain.SensorHistoryRepository.MouldRiskCalibration
import com.ruuvi.station.database.tables.TagSensorReading
import java.util.Date
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Runs the sampled history query on SQLite, with only the columns it reads. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PrunedHistoryQueryTest {
    private lateinit var db: SQLiteDatabase

    @Before
    fun setUp() {
        db = SQLiteDatabase.create(null)
        db.execSQL(
            "create table TagSensorReading (id integer primary key, RuuviTagId text, createdAt integer, " +
                "temperature real, humidity real)"
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `sampling keeps only the first reading of each interval`() {
        insertBuckets()

        assertEquals(listOf(1, 4, 7, 10), query(calibration = null))
    }

    @Test
    fun `sampling for the mould index keeps the unavailable reading of an interval`() {
        insertBuckets()

        // 5 is too cold and 6 has no humidity: the first of them keeps the break.
        assertEquals(listOf(1, 4, 5, 7, 10), query(MouldRiskCalibration(0.0, 0.0)))
    }

    @Test
    fun `availability is judged on calibrated values`() {
        insert(1, 0, temperature = 20.0, humidity = 70.0)
        insert(2, 10, temperature = 20.0, humidity = 98.0)
        insert(3, 100, temperature = 20.0, humidity = 70.0)

        // 98% + 8% calibration is above the 105% limit, so reading 2 makes the index unavailable.
        assertEquals(listOf(1, 2, 3), query(MouldRiskCalibration(temperatureOffset = 0.0, humidityOffset = 8.0)))
        // 98% + 5% is a little over 100%, which the calculator treats as 100%: still available.
        assertEquals(listOf(1, 3), query(MouldRiskCalibration(temperatureOffset = 0.0, humidityOffset = 5.0)))
        // -3 °C calibration takes 20 °C to 17 °C: still available, nothing is added.
        assertEquals(listOf(1, 3), query(MouldRiskCalibration(temperatureOffset = -3.0, humidityOffset = 0.0)))
    }

    @Test
    fun `temperature limits match the calculator`() {
        insert(1, 0, temperature = 20.0, humidity = 70.0)
        insert(2, 10, temperature = 0.0, humidity = 70.0)
        insert(3, 100, temperature = 20.0, humidity = 70.0)
        insert(4, 110, temperature = 50.0, humidity = 70.0)
        insert(5, 200, temperature = 20.0, humidity = 70.0)
        insert(6, 210, temperature = 0.1, humidity = 0.0)
        insert(7, 300, temperature = 20.0, humidity = 70.0)
        insert(8, 310, temperature = 49.9, humidity = 100.0)

        assertEquals(listOf(1, 2, 3, 4, 5, 7), query(MouldRiskCalibration(0.0, 0.0)))
    }

    @Test
    fun `other sensors and recent readings are unaffected`() {
        insert(1, 0, temperature = 20.0, humidity = 70.0)
        insert(2, 10, temperature = -5.0, humidity = 70.0, sensorId = OTHER_SENSOR)
        insert(3, HIGH_DENSITY + 1, temperature = 20.0, humidity = 70.0)
        insert(4, HIGH_DENSITY + 2, temperature = -5.0, humidity = 70.0)

        assertEquals(listOf(1, 3, 4), query(MouldRiskCalibration(0.0, 0.0)))
    }

    @Test
    fun `composite history keeps unavailable readings only when the index requests them`() {
        FlowManager.init(FlowConfig.Builder(ApplicationProvider.getApplicationContext()).build())
        try {
            val repository = SensorHistoryRepository()
            val oldTime = Date(System.currentTimeMillis() - 3_600_000L)
            val valid = TagSensorReading(ruuviTagId = SENSOR, createdAt = oldTime, temperature = 20.0, humidity = 80.0)
            val unavailable = valid.copy(humidity = null)
            repository.bulkInsert(SENSOR, listOf(valid, unavailable))
            val calibration = MouldRiskCalibration(temperatureOffset = 0.0, humidityOffset = 0.0)

            assertEquals(listOf(80.0, null), repository.getCompositeHistory(SENSOR, 24, 5, calibration).map { it.humidity })

            // Put enough readings in the same interval for composite history to sample it.
            FlowManager.getWritableDatabase(LocalDatabase.NAME).execSQL(
                "with recursive count(x) as (values(1) union all select x + 1 from count where x < 1000) " +
                    "insert into TagSensorReading (ruuviTagId, createdAt, temperature, humidity) " +
                    "select '$SENSOR', ${oldTime.time}, 20.0, 80.0 from count"
            )

            assertEquals(listOf(80.0), repository.getCompositeHistory(SENSOR, 24, 5).map { it.humidity })
            assertEquals(listOf(80.0, null), repository.getCompositeHistory(SENSOR, 24, 5, calibration).map { it.humidity })
        } finally {
            FlowManager.destroy()
        }
    }

    /** Four intervals of three readings; the second interval starts valid and turns unavailable. */
    private fun insertBuckets() {
        insert(1, 0, temperature = 20.0, humidity = 70.0)
        insert(2, 10, temperature = 20.0, humidity = 70.0)
        insert(3, 20, temperature = 20.0, humidity = 70.0)
        insert(4, 100, temperature = 20.0, humidity = 70.0)
        insert(5, 110, temperature = -2.0, humidity = 70.0)
        insert(6, 120, temperature = 20.0, humidity = null)
        insert(7, 200, temperature = 20.0, humidity = 70.0)
        insert(8, 210, temperature = 20.0, humidity = 70.0)
        insert(9, 220, temperature = 20.0, humidity = 70.0)
        insert(10, 300, temperature = 20.0, humidity = 70.0)
    }

    private fun insert(
        id: Int,
        createdAt: Long,
        temperature: Double?,
        humidity: Double?,
        sensorId: String = SENSOR,
    ) {
        db.execSQL(
            "insert into TagSensorReading (id, RuuviTagId, createdAt, temperature, humidity) values (?, ?, ?, ?, ?)",
            arrayOf<Any?>(id, sensorId, createdAt, temperature, humidity)
        )
    }

    private fun query(calibration: MouldRiskCalibration?): List<Int> {
        // From before the first reading; intervals of 100 ms.
        val sql = prunedHistoryQuery(SENSOR, -1, HIGH_DENSITY, 100, calibration)
        return db.rawQuery(sql, null).use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow("id")
            buildList { while (cursor.moveToNext()) add(cursor.getInt(idColumn)) }
        }
    }

    companion object {
        private const val SENSOR = "AA:BB:CC:DD:EE:FF"
        private const val OTHER_SENSOR = "11:22:33:44:55:66"
        private const val HIGH_DENSITY = 1_000L
    }
}
