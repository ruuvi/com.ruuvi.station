package com.ruuvi.station.database.domain

import com.ruuvi.station.units.domain.mould.MouldRiskCalculator
import com.raizlabs.android.dbflow.config.FlowManager
import com.raizlabs.android.dbflow.kotlinextensions.from
import com.raizlabs.android.dbflow.sql.language.Method
import com.raizlabs.android.dbflow.sql.language.SQLite
import com.raizlabs.android.dbflow.sql.queriable.StringQuery
import com.raizlabs.android.dbflow.structure.database.DatabaseWrapper
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.database.tables.TagSensorReading_Table
import timber.log.Timber
import java.util.*

class SensorHistoryRepository {
    /**
     * History of the period, sampled once it has many points. With [mouldRiskCalibration], the
     * sample also keeps where the mould risk index is unavailable: see [prunedHistoryQuery].
     */
    fun getCompositeHistory(
        sensorId: String,
        hoursPeriod: Int,
        interval: Int,
        mouldRiskCalibration: MouldRiskCalibration? = null,
    ): List<TagSensorReading> {
        val fromDate = Calendar.getInstance()
        fromDate.time = Date()
        fromDate.add(Calendar.HOUR, -hoursPeriod)
        return getCompositeHistory(sensorId, fromDate.time, interval, mouldRiskCalibration)
    }

    fun getCompositeHistory(
        sensorId: String,
        fromDate: Date,
        interval: Int,
        mouldRiskCalibration: MouldRiskCalibration? = null,
    ): List<TagSensorReading> {
        val count = getCount(sensorId, fromDate)
        return if (count < POINT_THRESHOLD) {
            getHistory(sensorId, fromDate)
        } else {
            getPrunedHistory(sensorId, fromDate, interval, mouldRiskCalibration)
        }
    }

    fun getHistory(sensorId: String, hoursPeriod: Int): List<TagSensorReading> {
        val fromDate = Calendar.getInstance()
        fromDate.time = Date()
        fromDate.add(Calendar.HOUR, -hoursPeriod)
        return getHistory(sensorId, fromDate.time)
    }

    fun getHistory(sensorId: String, fromDate: Date): List<TagSensorReading> {
        return SQLite
            .select()
            .from(TagSensorReading::class)
            .indexedBy(TagSensorReading_Table.index_TagId)
            .where(TagSensorReading_Table.ruuviTagId.eq(sensorId))
            .and(TagSensorReading_Table.createdAt.greaterThan(fromDate))
            .orderBy(TagSensorReading_Table.createdAt, true)
            .queryList()
    }

    fun getPrunedHistory(
        sensorId: String,
        fromDate: Date,
        interval: Int,
        mouldRiskCalibration: MouldRiskCalibration? = null,
    ): List<TagSensorReading> {
        val highDensityDate = Calendar.getInstance()
        highDensityDate.time = Date()
        highDensityDate.add(Calendar.MINUTE, -HIGH_DENSITY_INTERVAL_MINUTES)

        //val pruningInterval = 1000 * 60 * interval
        val pruningInterval = (highDensityDate.time.time - fromDate.time) / MAXIMUM_POINTS_COUNT

        val sqlString = prunedHistoryQuery(
            sensorId, fromDate.time, highDensityDate.time.time, pruningInterval, mouldRiskCalibration
        )
        Timber.d("getPrunedHistory - $sqlString")
        val query = StringQuery(TagSensorReading::class.java, sqlString)
        return query.queryList()
    }

    fun getLatestForSensor(sensorId: String, limit: Int): List<TagSensorReading> =
        SQLite
            .select()
            .from(TagSensorReading::class)
            .indexedBy(TagSensorReading_Table.index_TagId)
            .where(TagSensorReading_Table.ruuviTagId.eq(sensorId))
            .orderBy(TagSensorReading_Table.createdAt, false)
            .limit(limit)
            .queryList()

    fun removeOlderThan(historyLengthHours: Int) {
        val cal = Calendar.getInstance()
        cal.time = Date()
        cal.add(Calendar.HOUR, -historyLengthHours)
        SQLite
            .delete()
            .from(TagSensorReading::class.java)
            .where(TagSensorReading_Table.createdAt.lessThan(cal.time))
            .async()
            .execute()
    }

    fun removeForSensor(sensorId: String) {
        SQLite.delete()
            .from(TagSensorReading::class.java)
            .where(TagSensorReading_Table.ruuviTagId.eq(sensorId))
            .async()
            .execute()
    }

    fun getCount(sensorId: String, fromDate: Date): Long {
        return SQLite
            .select(Method.count())
            .from(TagSensorReading::class)
            .indexedBy(TagSensorReading_Table.index_TagId)
            .where(TagSensorReading_Table.ruuviTagId.eq(sensorId))
            .and(TagSensorReading_Table.createdAt.greaterThan(fromDate))
            .longValue()
    }

    fun countAll() = SQLite.selectCountOf().from(TagSensorReading::class).longValue()

    /**
     * Inserts [readings] of one sensor, skipping each one within [TIMELINE_DISTANCE] ms of a point
     * already stored. This is the only way cloud history is written, both by the graph's history
     * download and by the latest measurement of a sync, so neither stores a point the other did.
     *
     * The check reads the stored points inside the write transaction. Android begins it as an
     * exclusive transaction, so two writers of the same points cannot both find them missing.
     * One transaction for all inserts also avoids a disk sync per batch.
     */
    fun bulkInsert(sensorId: String, readings: List<TagSensorReading>) {
        if (readings.isEmpty()) return
        val from = readings.minOf { it.createdAt.time } - TIMELINE_DISTANCE
        val to = readings.maxOf { it.createdAt.time } + TIMELINE_DISTANCE

        //todo rewrite to automatically list all fields
        val insertQuery = "insert into TagSensorReading (`ruuviTagId`, `createdAt`, `temperature`, `humidity`, `pressure`, `rssi`, `accelX`, `accelY`, `accelZ`, `voltage`, `dataFormat`, `txPower`, `movementCounter`, `measurementSequenceNumber`, `humidityOffset`, 'temperatureOffset', 'pressureOffset', 'pm1', 'pm25', 'pm4', 'pm10', 'co2', 'voc', 'nox', 'luminosity', 'dBaAvg', 'dBaPeak') values "
        val database = FlowManager.getWritableDatabase(LocalDatabase.NAME)
        database.beginTransaction()
        val inserted = try {
            val existing = getHistoryTimestamps(database, sensorId, from, to)
            val queries = readings
                .filterNot { isNearAny(existing, it.createdAt.time) }
                .map { reading ->
                    with(reading) {
                        "(\"${ruuviTagId}\", ${createdAt.time}, $temperature, $humidity, $pressure, $rssi, $accelX, $accelY, $accelZ, $voltage, $dataFormat, $txPower, $movementCounter, $measurementSequenceNumber, $humidityOffset, $temperatureOffset, $pressureOffset, $pm1, $pm25, $pm4, $pm10, $co2, $voc, $nox, $luminosity, $dBaAvg, $dBaPeak)"
                    }
                }
            for (batch in queries.chunked(BULK_INSERT_BATCH_SIZE)) {
                database.execSQL(batch.joinToString(separator = ",", prefix = insertQuery, postfix = ";"))
            }
            database.setTransactionSuccessful()
            queries.size
        } finally {
            database.endTransaction()
        }
        Timber.d("bulkInsert $sensorId inserted $inserted of ${readings.size} points")
    }

    /** Sorted creation times, in ms, of the sensor's points stored from [from] to [to], both included. */
    private fun getHistoryTimestamps(
        database: DatabaseWrapper,
        sensorId: String,
        from: Long,
        to: Long
    ): LongArray {
        val timestamps = ArrayList<Long>()
        database.rawQuery(
            "select `createdAt` from TagSensorReading " +
                "where `ruuviTagId` = ? and `createdAt` between ? and ? order by `createdAt`",
            arrayOf(sensorId, from.toString(), to.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) timestamps.add(cursor.getLong(0))
        }
        return timestamps.toLongArray()
    }

    fun recalibrate(sensorSettings: SensorSettings) {
        fun executeSQL(sql: String) {
            Timber.d("executeSQL $sql")
            FlowManager.getWritableDatabase(LocalDatabase.NAME).execSQL(sql)
        }
        val updateQuery = """
            update TagSensorReading 
                set 
                    temperature = temperature - ifnull(temperatureOffset, 0) + ${sensorSettings.temperatureOffset ?: 0.0},
                    humidity = humidity - ifnull(humidityOffset, 0) + ${sensorSettings.humidityOffset ?: 0.0},
                    pressure = pressure - ifnull(pressureOffset, 0) + ${sensorSettings.pressureOffset ?: 0.0},
                    temperatureOffset = ${sensorSettings.temperatureOffset ?: 0.0},
                    humidityOffset = ${sensorSettings.humidityOffset ?: 0.0},
                    pressureOffset = ${sensorSettings.pressureOffset ?: 0.0}
            where ruuviTagId = "${sensorSettings.id}"
        """
        executeSQL(updateQuery)
    }

    /** Calibration offsets added to a sensor's stored readings before its mould risk is calculated. */
    data class MouldRiskCalibration(val temperatureOffset: Double, val humidityOffset: Double)

    companion object {
        /**
         * Before the last [HIGH_DENSITY_INTERVAL_MINUTES], keeps the first reading of each
         * [pruningInterval]; after it, every reading.
         *
         * With [mouldRiskCalibration], each interval also keeps its first reading whose mould
         * risk index is unavailable, with the limits of MouldRiskCalculator on calibrated values.
         * Without it, an interval whose first reading is valid would hide the unavailable time,
         * and the graph would draw its line across it.
         */
        internal fun prunedHistoryQuery(
            sensorId: String,
            fromTime: Long,
            highDensityTime: Long,
            pruningInterval: Long,
            mouldRiskCalibration: MouldRiskCalibration? = null,
        ): String {
            val sampled = "where RuuviTagId = '$sensorId' and createdAt > $fromTime and createdAt < $highDensityTime"
            val bucket = "group by createdAt / $pruningInterval"
            var ids = "select min(id) as id from TagSensorReading $sampled $bucket"
            if (mouldRiskCalibration != null) {
                val temperature = "(temperature + ${mouldRiskCalibration.temperatureOffset})"
                val humidity = "(humidity + ${mouldRiskCalibration.humidityOffset})"
                val available = "temperature is not null and humidity is not null and " +
                    "$temperature > 0 and $temperature < 50 and $humidity >= 0 and $humidity <= ${MouldRiskCalculator.MAX_RELATIVE_HUMIDITY}"
                ids += " UNION select min(id) as id from TagSensorReading $sampled and not ($available) $bucket"
            }
            return "Select tr.* from ($ids) gr join TagSensorReading tr on gr.id = tr.id " +
                "UNION ALL Select * from TagSensorReading where RuuviTagId = '$sensorId' and createdAt >= $highDensityTime order by createdAt asc"
        }

        const val POINT_THRESHOLD = 1000
        const val HIGH_DENSITY_INTERVAL_MINUTES = 15
        // Rows per insert statement: about 300 bytes each, far below SQLite's 1 MB statement limit.
        const val BULK_INSERT_BATCH_SIZE = 500
        const val MAXIMUM_POINTS_COUNT = 3000
        const val TIMELINE_DISTANCE = 1500
    }
}
/**
 * True if a time in [sortedTimes] lies within [distance] ms of [time]. A binary search: a linear scan
 * per point made a sync with long local history take seconds.
 */
internal fun isNearAny(
    sortedTimes: LongArray,
    time: Long,
    distance: Long = SensorHistoryRepository.TIMELINE_DISTANCE.toLong()
): Boolean {
    val found = sortedTimes.binarySearch(time)
    if (found >= 0) return true
    val insertion = -(found + 1)
    return (insertion < sortedTimes.size && sortedTimes[insertion] - time < distance) ||
        (insertion > 0 && time - sortedTimes[insertion - 1] < distance)
}
