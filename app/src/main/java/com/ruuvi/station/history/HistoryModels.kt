package com.ruuvi.station.history

import com.google.gson.annotations.SerializedName
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

/** Whole-second, inclusive bounds throughout the transport, cache and export pipeline. */
data class HistoryWindow(@field:SerializedName("since") val since: Long, @field:SerializedName("until") val until: Long) {
    init { require(since >= 0 && until >= since && until <= 253402300799L && until - since <= MAX_SPAN) }
    val seconds get() = until - since + 1
    operator fun contains(time: Long) = time in since..until
    fun intersect(other: HistoryWindow): HistoryWindow? =
        if (max(since, other.since) <= min(until, other.until))
            HistoryWindow(max(since, other.since), min(until, other.until)) else null
    companion object {
        const val MAX_DAYS = 1096
        const val MAX_SPAN = MAX_DAYS * 86400L
    }
}

enum class HistoryMode {
    @SerializedName(value = "DENSE", alternate = ["q"]) DENSE,
    @SerializedName(value = "SPARSE", alternate = ["r"]) SPARSE
}
data class HistoryQuery(val sensor: String, val window: HistoryWindow, val mode: HistoryMode) {
    init { require(sensor.matches(Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}"))) }
    fun validate(page: HistoryPage) {
        if (page.sensor != sensor || page.readings.size > PAGE_SIZE) throw HistoryFailure.Invalid()
        var previous = window.until + 1
        for (row in page.readings) {
            if (row.timestamp !in window || row.timestamp >= previous || row.data.isEmpty() ||
                row.data.length > 2048 || row.data.length % 2 != 0 ||
                row.data.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' } ||
                row.rssi?.let { it !in -128..127 } == true) throw HistoryFailure.Invalid()
            previous = row.timestamp
        }
    }
    companion object { const val PAGE_SIZE = 1500 }
}
data class HistoryReading(
    @field:SerializedName(value = "timestamp", alternate = ["a"]) val timestamp: Long,
    @field:SerializedName(value = "data", alternate = ["b"]) val data: String,
    @field:SerializedName(value = "rssi", alternate = ["c"]) val rssi: Int?
)
data class HistoryPage(
    @field:SerializedName(value = "sensor", alternate = ["a"]) val sensor: String,
    @field:SerializedName(value = "readings", alternate = ["b"]) val readings: List<HistoryReading>,
    // Response-only bound. Persistent coverage belongs to the cache index.
    @Transient val checkedUntil: Long? = null,
    @Transient val observedAtMillis: Long? = null
)
data class HistoryValues(val timestamp: Long, val values: Map<String, Double>)
data class HistorySample(@field:SerializedName("timestamp") val timestamp: Long,
                         @field:SerializedName("value") val value: Double,
                         @field:SerializedName("segment") val segment: Int)
data class HistoryStatistics(@field:SerializedName("minimum") val minimum: Double,
                             @field:SerializedName("maximum") val maximum: Double,
                             @field:SerializedName("average") val average: Double)
data class HistoryPlot(
    @field:SerializedName("window") val window: HistoryWindow,
    @field:SerializedName("samples") val samples: Map<String, List<HistorySample>> = emptyMap(),
    @field:SerializedName("statistics") val statistics: Map<String, HistoryStatistics> = emptyMap(),
    @field:SerializedName("coverage") val coverage: List<HistoryWindow> = emptyList(),
    @field:SerializedName("complete") val complete: Boolean = false,
    @field:SerializedName("readings") val readings: Long = 0,
    @field:SerializedName("statisticsPartial") val statisticsPartial: Boolean = false,
)
data class HistoryProgress(val plot: HistoryPlot, val fraction: Float, val networkPages: Int, val cachedPages: Int, val downloading: Boolean = false, val preview: Boolean = false)
data class HistoryRefresh(val since: Long, val startedMillis: Long,
                          val networkSince: Long? = null, val cacheOnly: Boolean = false, val renderPoints: Int = 400) {
    companion object {
        /** The cloud stores a reading some time after its timestamp: gateways batch
         * uploads and ingestion is asynchronous. Seconds newer than this are shown
         * but never saved as checked, so every later load asks the server again. */
        const val SETTLE_SECONDS = 300L
        /** A gateway that was offline uploads its readings long after that margin, into
         * seconds already saved as checked. Opening a graph asks for this much of the newest
         * archive again; the minute timer does not. A reading stored even later is found only
         * after the archive is cleared. */
        const val RECHECK_SECONDS = 3600L
        fun opening(nowMillis: Long) = HistoryRefresh(Long.MAX_VALUE, nowMillis)
        /** As [opening], and archive saved before now is not trusted from [RECHECK_SECONDS] ago. */
        fun reopening(nowMillis: Long) = HistoryRefresh(maxOf(0, nowMillis / 1000 - RECHECK_SECONDS), nowMillis)
        /** Quick sensor navigation reuses the last minute's checked pages. Explicit exports still recheck. */
        fun browsing(nowMillis: Long) = reopening(nowMillis).copy(startedMillis = nowMillis - 60_000)
        fun live(nowMillis: Long) = HistoryRefresh.opening(nowMillis)
    }
}

class HistoryRanges {
    var ranges: List<HistoryWindow> = emptyList(); private set
    fun insert(window: HistoryWindow) {
        val merged = mutableListOf<HistoryWindow>()
        for (item in (ranges + window).sortedBy { it.since }) {
            val last = merged.lastOrNull()
            if (last != null && item.since <= last.until + 1)
                merged[merged.lastIndex] = HistoryWindow(last.since, max(last.until, item.until))
            else merged += item
        }
        ranges = merged
    }
    fun missing(window: HistoryWindow): List<HistoryWindow> {
        val gaps = mutableListOf<HistoryWindow>()
        var cursor = window.since
        for (item in ranges) {
            if (item.until < cursor || item.since > window.until) continue
            if (item.since > cursor) gaps += HistoryWindow(cursor, min(window.until, item.since - 1))
            cursor = max(cursor, item.until + 1)
            if (cursor > window.until) return gaps
        }
        if (cursor <= window.until) gaps += HistoryWindow(cursor, window.until)
        return gaps
    }
}

sealed class HistoryFailure(message: String) : Exception(message) {
    /** Internal restart signal after an offline preview obtains its first server clock. */
    /** Restart with a rebuilt window: server time became known, or the plan got shorter. */
    class ClockChanged : HistoryFailure("Cloud history clock became available.")
    class Invalid : HistoryFailure("Invalid cloud history response.")
    class Access : HistoryFailure("Cloud history access is no longer available.")
    class Http(val status: Int, val retryAfterMillis: Long? = null) : HistoryFailure("Cloud history request failed ($status).")
}

/** Values are reduced from actual readings, never the extrema-selected drawing points. */
enum class HistoryStatisticsPhase { READY, UPDATING, PARTIAL, FAILED }
data class HistoryStatisticsDisplay(val values: HistoryStatistics?, val phase: HistoryStatisticsPhase)
