package com.ruuvi.station.database.domain

import android.os.SystemClock
import com.raizlabs.android.dbflow.config.FlowManager
import com.raizlabs.android.dbflow.kotlinextensions.from
import com.raizlabs.android.dbflow.sql.language.Method
import com.raizlabs.android.dbflow.sql.language.SQLite
import com.raizlabs.android.dbflow.sql.queriable.StringQuery
import com.raizlabs.android.dbflow.structure.database.DatabaseWrapper
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.database.tables.TagSensorReading_Table
import com.ruuvi.station.history.HistoryRetention
import timber.log.Timber
import java.util.*
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

class SensorHistoryRepository(
    private val elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
    private val pruningScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val pruning = AtomicBoolean(false)
    @Volatile private var localPrunedAt: Long? = null
    @Volatile private var cloudPrunedAt: Long? = null

    /** Local sensors expire by the phone clock that stamped their readings. A cloud sensor's
     * plan window is counted in server time: without [serverMillis] its readings are kept.
     * Each kind runs hourly by a monotonic clock, which clock edits cannot stall or hurry. */
    fun schedulePruning(serverMillis: Long? = null) {
        val elapsed = elapsedMillis()
        fun due(last: Long?) = last == null || elapsed - last >= 3_600_000
        val local = due(localPrunedAt); val cloud = serverMillis != null && due(cloudPrunedAt)
        if (!local && !cloud || !pruning.compareAndSet(false, true)) return
        pruningScope.launch {
            try {
                pruneExpired(System.currentTimeMillis().takeIf { local }, serverMillis.takeIf { cloud })
                if (local) localPrunedAt = elapsed
                if (cloud) cloudPrunedAt = elapsed
            }
            catch (_: Exception) { currentCoroutineContext().ensureActive(); Timber.w("History cleanup failed; will retry") }
            finally { pruning.set(false) }
        }
    }

    /** Every delete seeks on the (ruuviTagId, createdAt) index in bounded batches, one write
     * transaction each. A pass with nothing to delete never scans the table, however much
     * history the plans keep. A null clock or an unknown cloud allowance leaves that sensor's
     * readings untouched. */
    internal suspend fun pruneExpired(deviceMillis: Long?, serverMillis: Long?) {
        val database = FlowManager.getDatabase(LocalDatabase::class.java).writableDatabase
        for (sensor in sensorsWithHistory(database)) {
            if (retentionCutoff(database, sensor, deviceMillis, serverMillis) == null) continue
            while (true) {
                currentCoroutineContext().ensureActive()
                if (pruneBatch(database, sensor, deviceMillis, serverMillis) < PRUNE_BATCH) break
                yield()
            }
        }
    }

    private fun retentionCutoff(database: DatabaseWrapper, sensor: String?, deviceMillis: Long?, serverMillis: Long?): Long? {
        var cloud = false; var allowance: Int? = null
        if (sensor != null) database.rawQuery("SELECT networkSensor, maxHistoryDays FROM SensorSettings WHERE id = ?",
            arrayOf(sensor)).use { cursor ->
            if (cursor.moveToFirst()) { cloud = cursor.getInt(0) == 1; allowance = if (cursor.isNull(1)) null else cursor.getInt(1) }
        }
        return (if (cloud) serverMillis else deviceMillis)?.let { HistoryRetention.cutoffMillis(it, cloud, allowance) }
    }
    /** Raw archives share the same plan-write lock as local SQL retention. A removed sensor,
     * unknown plan or upgrade cannot authorize a cutoff captured before that change. */
    internal fun authorizeArchivePrune(sensor: String, cutoff: Long, nowMillis: Long, publish: () -> Unit): Boolean {
        val database = FlowManager.getDatabase(LocalDatabase::class.java).writableDatabase
        database.beginTransaction()
        try {
            val exists = database.rawQuery("SELECT id FROM SensorSettings WHERE id = ?", arrayOf(sensor)).use { it.moveToFirst() }
            val current = if (exists) retentionCutoff(database, sensor, nowMillis, nowMillis) else null
            val allowed = current != null && current >= cutoff
            if (allowed) publish()
            database.setTransactionSuccessful()
            return allowed
        } finally { database.endTransaction() }
    }
    private fun sensorsWithHistory(database: DatabaseWrapper): List<String?> {
        // Readings can outlive their settings. Include null IDs and seek once per sensor.
        val sensors = mutableListOf<String?>(null)
        while (true) {
            val after = sensors.last()
            val next = database.rawQuery("SELECT MIN(ruuviTagId) FROM TagSensorReading" +
                if (after == null) "" else " WHERE ruuviTagId > ?", after?.let { arrayOf(it) }).use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            } ?: break
            sensors += next
        }
        return sensors
    }
    private fun pruneBatch(database: DatabaseWrapper, sensor: String?, deviceMillis: Long?, serverMillis: Long?): Long {
        database.beginTransaction()
        try {
            // Resolve in this batch's transaction: a concurrent plan upgrade keeps its history.
            val cutoff = retentionCutoff(database, sensor, deviceMillis, serverMillis)
            val deleted = if (cutoff == null) 0L else deleteExpired(database, sensor, cutoff)
            database.setTransactionSuccessful()
            return deleted
        } finally { database.endTransaction() }
    }
    private fun deleteExpired(database: DatabaseWrapper, sensor: String?, cutoff: Long): Long {
        val statement = database.compileStatement("DELETE FROM TagSensorReading WHERE id IN (" + expiredReadingsQuery(sensor == null) + ")")
        try {
            if (sensor != null) statement.bindString(1, sensor)
            statement.bindLong(if (sensor != null) 2 else 1, cutoff)
            return statement.executeUpdateDelete()
        } finally { statement.close() }
    }

    fun getCompositeHistory(sensorId: String, hoursPeriod: Int, interval: Int): List<TagSensorReading> {
        val fromDate = Calendar.getInstance()
        fromDate.time = Date()
        fromDate.add(Calendar.HOUR, -hoursPeriod)
        return getCompositeHistory(sensorId, fromDate.time, interval)
    }

    fun getCompositeHistory(sensorId: String, fromDate: Date, interval: Int): List<TagSensorReading> {
        val count = getCount(sensorId, fromDate)
        return if (count < POINT_THRESHOLD) {
            getHistory(sensorId, fromDate)
        } else {
            getPrunedHistory(sensorId, fromDate, interval)
        }
    }

    /** Indexed, descending keyset pages; never materialize all local history for graph/export. */
    fun readHistoryPage(sensorId: String, window: com.ruuvi.station.history.HistoryWindow, cursor: String?): com.ruuvi.station.history.HistoryLocalPage<TagSensorReading> {
        val before = cursor?.split(":")?.let {
            require(it.size == 2)
            it[0].toLong() to it[1].toInt()
        }
        var query = SQLite.select().from(TagSensorReading::class.java)
            .where(TagSensorReading_Table.ruuviTagId.eq(sensorId))
            .and(TagSensorReading_Table.createdAt.greaterThanOrEq(Date(window.since * 1000)))
            .and(TagSensorReading_Table.createdAt.lessThan(Date((window.until + 1) * 1000)))
        if (before != null) {
            query = query.and(com.raizlabs.android.dbflow.sql.language.OperatorGroup.clause()
                .and(TagSensorReading_Table.createdAt.lessThan(Date(before.first)))
                .or(com.raizlabs.android.dbflow.sql.language.OperatorGroup.clause()
                    .and(TagSensorReading_Table.createdAt.eq(Date(before.first)))
                    .and(TagSensorReading_Table.id.lessThan(before.second))))
        }
        val rows: List<TagSensorReading> = query.orderBy(TagSensorReading_Table.createdAt, false).orderBy(TagSensorReading_Table.id, false)
            .limit(com.ruuvi.station.history.HistoryQuery.PAGE_SIZE).queryList()
        val next = rows.lastOrNull()?.takeIf { rows.size == com.ruuvi.station.history.HistoryQuery.PAGE_SIZE }
            ?.let { "${it.createdAt.time}:${it.id}" }
        return com.ruuvi.station.history.HistoryLocalPage(rows, next)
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

    fun getPrunedHistory(sensorId: String, fromDate: Date, interval: Int): List<TagSensorReading> {
        val highDensityDate = Calendar.getInstance()
        highDensityDate.time = Date()
        highDensityDate.add(Calendar.MINUTE, -HIGH_DENSITY_INTERVAL_MINUTES)

        //val pruningInterval = 1000 * 60 * interval
        val pruningInterval = (highDensityDate.time.time - fromDate.time) / MAXIMUM_POINTS_COUNT

        val sqlString = "Select tr.* from " +
            "(select min(id) as id from TagSensorReading where RuuviTagId = '$sensorId' and createdAt > ${fromDate.time} and createdAt < ${highDensityDate.time.time} group by createdAt / $pruningInterval) gr " +
            "join TagSensorReading tr on gr.id = tr.id " +
            "UNION ALL Select * from TagSensorReading where RuuviTagId = '$sensorId' and createdAt >= ${highDensityDate.time.time} order by createdAt asc"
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

    /** Whether any stored reading of the sensor has the value. Read through the sensor index
     * and stopped at the first hit: only a sensor that never had it is read through once. */
    fun hasHumidity(sensorId: String) = hasValue(sensorId, "humidity")
    fun hasPressure(sensorId: String) = hasValue(sensorId, "pressure")
    private fun hasValue(sensorId: String, column: String) = FlowManager.getDatabase(LocalDatabase::class.java).writableDatabase
        .rawQuery("SELECT 1 FROM TagSensorReading WHERE ruuviTagId = ? AND $column IS NOT NULL LIMIT 1", arrayOf(sensorId))
        .use { it.moveToFirst() }

    /** Returns after the readings are gone; [removeForSensor] only queues the delete. */
    fun deleteForSensor(sensorId: String) {
        SQLite.delete()
            .from(TagSensorReading::class.java)
            .where(TagSensorReading_Table.ruuviTagId.eq(sensorId))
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

    companion object {
        private const val PRUNE_BATCH = 5000
        /** One batch of a sensor's readings older than its cutoff, found through the index. */
        internal fun expiredReadingsQuery(withoutSensor: Boolean) = "SELECT id FROM TagSensorReading WHERE ruuviTagId " +
            (if (withoutSensor) "IS NULL" else "= ?") + " AND createdAt < ? LIMIT $PRUNE_BATCH"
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
