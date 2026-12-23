package com.ruuvi.station.graph.model

import com.ruuvi.station.database.tables.TagSensorReading
import com.github.mikephil.charting.data.Entry
import com.ruuvi.station.units.domain.mould.MouldRiskCalculator
import com.ruuvi.station.vico.model.ChartData
import com.ruuvi.station.vico.model.Segment
import com.ruuvi.station.vico.model.SegmentType

/** Readings already have calibration offsets applied by TagDetailsInteractor. */
fun mouldRiskHistory(readings: List<TagSensorReading>): ChartData {
    val segments = mutableListOf<Segment>()
    val timestamps = mutableListOf<Long>()
    val scores = mutableListOf<Double>()
    fun finishSegment() {
        if (scores.isNotEmpty()) {
            segments += Segment(timestamps.toList(), scores.toList(),
                if (scores.size == 1) SegmentType.Single else SegmentType.Solid)
        }
        timestamps.clear()
        scores.clear()
    }
    for (reading in readings) {
        val score = MouldRiskCalculator.calculate(reading.temperature, reading.humidity).score
        if (score == null) {
            // No index here: a hard break, not bridged.
            finishSegment()
            continue
        }
        val timestamp = reading.createdAt.time
        val previousTimestamp = timestamps.lastOrNull()
        if (previousTimestamp != null && timestamp - previousTimestamp > MAX_GAP_MILLIS) {
            // Missing readings: bridged with a dotted line, as for the other measurements.
            val previousScore = scores.last()
            finishSegment()
            segments += Segment(listOf(previousTimestamp, timestamp), listOf(previousScore, score), SegmentType.Dotted)
        }
        timestamps += timestamp
        scores += score
    }
    finishSegment()
    return ChartData(segments, 0.0, 100.0)
}

/** Preserve the calculated value while MPAndroidChart uses floats for drawing. */
data class MouldRiskChartPoint(val score: Double, val startsSegment: Boolean)

val Entry.startsSegment: Boolean
    get() = (data as? MouldRiskChartPoint)?.startsSegment == true

val Entry.preciseValue: Double
    get() = (data as? MouldRiskChartPoint)?.score ?: y.toDouble()

/**
 * A segment after a dotted bridge continues the previous one: MPAndroidChart draws gaps longer
 * than the data set's maximumGapBetweenPoints dashed, but only inside one data set. Only a
 * segment after an unavailable index starts a new one.
 */
fun ChartData.toMouldRiskEntries(from: Long): List<Entry> = segments.flatMapIndexed { segmentIndex, segment ->
    if (segment.segmentType == SegmentType.Dotted) return@flatMapIndexed emptyList()
    val bridged = segments.getOrNull(segmentIndex - 1)?.segmentType == SegmentType.Dotted
    segment.timestamps.zip(segment.values).mapIndexed { index, (time, score) ->
        Entry((time - from).toFloat(), score.toFloat(), MouldRiskChartPoint(score, index == 0 && !bridged))
    }
}

private const val MAX_GAP_MILLIS = 3_600_000L
