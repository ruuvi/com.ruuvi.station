package com.ruuvi.station.graph

import android.graphics.Canvas
import com.github.mikephil.charting.utils.MPPointF
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.renderer.XAxisRenderer
import com.github.mikephil.charting.utils.Transformer
import com.github.mikephil.charting.utils.Utils
import com.github.mikephil.charting.utils.ViewPortHandler
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

class HistoryXAxisRenderer(
    private val from: Long,
    viewPortHandler: ViewPortHandler?,
    xAxis: XAxis?,
    trans: Transformer?
) : XAxisRenderer(viewPortHandler, xAxis, trans) {

    val origin get() = from

    private data class Grid(val first: Long, val last: Long, val interval: Long,
                            val zone: TimeZone, val locale: java.util.Locale)
    private var grid: Grid? = null
    private var gridEntries = doubleArrayOf()
    private var layoutRange = 0.0
    private var layoutWidth = 0f
    private var layoutInterval = 0L
    private var layoutEnvironment = ""

    override fun computeAxisValues(min: Float, max: Float) {
        val range = abs(max.toDouble() - min.toDouble())
        if (mAxis.labelCount == 0 || range <= 0 || !range.isFinite()) {
            mAxis.mEntries = doubleArrayOf()
            mAxis.mCenteredEntries = floatArrayOf()
            mAxis.mEntryCount = 0
            return
        }
        val interval = labelInterval(range)
        val first = floor(from + min.toDouble()).toLong()
        val last = ceil(from + max.toDouble()).toLong()
        val key = Grid(first, last, interval, TimeZone.getDefault(), java.util.Locale.getDefault(java.util.Locale.Category.FORMAT))
        if (grid == key) {
            mAxis.mEntries = gridEntries
            mAxis.mEntryCount = gridEntries.size
            return
        }
        val dates = calendarTicks(first, last, interval)
        val entries = dates.distinct().sorted().filter { it in first..last }.map { (it - from).toDouble() }
            .ifEmpty { listOf(min.toDouble()) }

        grid = key
        gridEntries = entries.toDoubleArray()
        mAxis.mEntries = gridEntries
        mAxis.mEntryCount = entries.size
    }

    private fun labelInterval(range: Double): Long {
        mAxisLabelPaint.typeface = mAxis.typeface
        mAxisLabelPaint.textSize = mAxis.textSize
        val mode = if (range >= 60L * 86400_000) 2 else if (range >= 2L * 86400_000) 1 else 0
        val environment = "$mode|${TimeZone.getDefault().id}|${java.util.Locale.getDefault()}|${mAxis.textSize}|${mAxis.labelCount}"
        // A pan changes the visible strings, not the scale. Do not change tick
        // density at 09:59/10:00 or when a midnight label enters the viewport.
        val sameScale = layoutInterval != 0L && abs(range - layoutRange) <= layoutRange * .02 &&
            layoutWidth == mViewPortHandler.contentWidth() && layoutEnvironment == environment
        return if (sameScale) layoutInterval else {
            // Measure a stable envelope, including the wider midnight/date label.
            // A new month or a two-digit hour entering the screen must still fit.
            val probe = Calendar.getInstance().apply { clear(); set(2026, 0, 28, 0, 0, 0) }
            val probes = (0..11).map { month -> probe.set(Calendar.MONTH, month); (probe.timeInMillis - from).toDouble() } +
                (0..23).map { hour -> probe.set(Calendar.HOUR_OF_DAY, hour); (probe.timeInMillis - from).toDouble() }
            val textWidth = probes.maxOf { mAxisLabelPaint.measureText(mAxis.valueFormatter.getFormattedValue(it, mAxis)) }
            val count = minOf(mAxis.labelCount, (mViewPortHandler.contentWidth() / (textWidth + Utils.convertDpToPixel(16f))).toInt().coerceAtLeast(1))
            (intervals.firstOrNull { it >= range / count * .98 } ?: intervals.last()).also {
                layoutInterval = it; layoutRange = range
                layoutWidth = mViewPortHandler.contentWidth(); layoutEnvironment = environment
            }
        }
    }

    private fun calendarTicks(first: Long, last: Long, interval: Long): List<Long> {
        // Generate in local calendar space. Shifting a padded UTC grid can move
        // every tick outside a short viewport in UTC+6 and fractional time zones.
        val dates = mutableListOf<Long>()
        val day = Calendar.getInstance().apply {
            timeInMillis = first
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (interval >= 86_400_000L) {
            val days = interval / 86_400_000L
            val calendarDate = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear(); set(day.get(Calendar.YEAR), day.get(Calendar.MONTH), day.get(Calendar.DAY_OF_MONTH))
            }
            val ordinal = Math.floorDiv(calendarDate.timeInMillis, 86_400_000L)
            day.add(Calendar.DAY_OF_MONTH, -Math.floorMod(ordinal, days).toInt())
            while (day.timeInMillis <= last) {
                dates += day.timeInMillis
                day.add(Calendar.DAY_OF_MONTH, days.toInt())
            }
        } else if (interval >= 3_600_000L) {
            while (day.timeInMillis <= last) {
                for (minute in 0 until 1440 step (interval / 60_000).toInt()) {
                    val tick = (day.clone() as Calendar).apply {
                        set(Calendar.HOUR_OF_DAY, minute / 60); set(Calendar.MINUTE, minute % 60)
                    }
                    dates += tick.timeInMillis
                }
                day.add(Calendar.DAY_OF_MONTH, 1)
            }
        } else {
            val anchor = day.timeInMillis
            var tick = anchor + ceil((first - anchor).toDouble() / interval).toLong() * interval
            while (tick <= last) { dates += tick; tick += interval }
        }
        return dates
    }

    override fun drawLabel(c: Canvas, formattedLabel: String, x: Float, y: Float, anchor: MPPointF, angleDegrees: Float) {
        val angle = Math.toRadians(angleDegrees.toDouble())
        val width = (abs(mAxisLabelPaint.measureText(formattedLabel) * kotlin.math.cos(angle)) +
            abs(mAxisLabelPaint.textSize * kotlin.math.sin(angle))).toFloat()
        val center = x.coerceIn(width / 2, maxOf(width / 2, mViewPortHandler.chartWidth - width / 2))
        super.drawLabel(c, formattedLabel, center, y, anchor, angleDegrees)
    }

    companion object {
        val intervals = longArrayOf(
            60_000, 120_000, 180_000, 300_000, 600_000, 900_000, 1_800_000,
            3_600_000, 7_200_000, 10_800_000, 21_600_000, 43_200_000,
            86_400_000, 172_800_000, 345_600_000, 691_200_000, 1_209_600_000,
            30 * 86_400_000L, 60 * 86_400_000L, 90 * 86_400_000L,
            180 * 86_400_000L, 365 * 86_400_000L, 730 * 86_400_000L, 1024 * 86_400_000L
        )
    }
}
