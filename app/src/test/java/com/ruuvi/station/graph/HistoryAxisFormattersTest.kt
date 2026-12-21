package com.ruuvi.station.graph

import android.app.Application
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.components.YAxis
import com.ruuvi.station.util.extensions.localizedDate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HistoryAxisFormattersTest {
    @Test fun `cached labels preserve date time and number formatting across zoom locale and timezone changes`() {
        val locale = Locale.getDefault(); val zone = TimeZone.getDefault()
        val context = RuntimeEnvironment.getApplication()
        var span = 3600000.0
        val date = Date(1743294600000L)
        val formatter = HistoryDateAxisFormatter(context, 0) { span }
        val numbers = HistoryNumberAxisFormatter()
        try {
            for (language in listOf(Locale.US, Locale.GERMANY, Locale.forLanguageTag("en-FI"))) {
                Locale.setDefault(language)
                for (name in listOf("UTC", "Europe/Oslo", "Asia/Kathmandu")) {
                    TimeZone.setDefault(TimeZone.getTimeZone(name))
                    repeat(2) {
                        span = 730.0 * 86400000
                        assertEquals(SimpleDateFormat("MMM yyyy", language).format(date), formatter.getFormattedValue(date.time.toDouble(), null))
                        span = 10.0 * 86400000
                        assertEquals(date.localizedDate(context, false), formatter.getFormattedValue(date.time.toDouble(), null))
                        span = 3600000.0
                        assertEquals(DateFormat.getTimeInstance(DateFormat.SHORT).format(date).replace(" ", ""), formatter.getFormattedValue(date.time.toDouble(), null))
                        val midnight = java.util.Calendar.getInstance().apply {
                            time = date; set(java.util.Calendar.HOUR_OF_DAY,0); set(java.util.Calendar.MINUTE,0)
                            set(java.util.Calendar.SECOND,0); set(java.util.Calendar.MILLISECOND,0)
                        }.time
                        assertEquals(midnight.localizedDate(context, false), formatter.getFormattedValue(midnight.time.toDouble(), null))
                        val afterMidnight = Date(midnight.time + 1234)
                        assertEquals(DateFormat.getTimeInstance(DateFormat.SHORT).format(afterMidnight).replace(" ", ""), formatter.getFormattedValue(afterMidnight.time.toDouble(), null))
                        assertEquals(midnight.localizedDate(context, false), formatter.getFormattedValue(midnight.time.toDouble(), null))
                        for (value in listOf(-0.125, 0.0, 22.567, 1007.85, 100000.0))
                            assertEquals(formatDoubleToString(value), numbers.getFormattedValue(value, null))
                    }
                }
            }
        } finally { Locale.setDefault(locale); TimeZone.setDefault(zone) }
    }
    @Test fun `reused date grid matches a fresh renderer through panning scaling and timezone changes`() {
        val old = TimeZone.getDefault()
        fun chart() = LineChart(RuntimeEnvironment.getApplication()).apply {
            viewPortHandler.setChartDimens(600f,300f); xAxis.setLabelCount(5,false)
            xAxis.valueFormatter = com.github.mikephil.charting.formatter.IAxisValueFormatter { _, _ -> "00:00" }
        }
        fun renderer(c: LineChart) = HistoryXAxisRenderer(1743292800000L,c.viewPortHandler,c.xAxis,c.getTransformer(YAxis.AxisDependency.LEFT))
        val retained = chart(); val reused = renderer(retained)
        try {
            for (name in listOf("UTC", "Europe/Oslo", "Asia/Kathmandu")) {
                TimeZone.setDefault(TimeZone.getTimeZone(name))
                for (range in listOf(86400000f, 86401000f, 10*86400000f, 730*86400000f, 86400000f)) {
                    for (lower in listOf(0f, 1234f, 60000f)) {
                        reused.computeAxis(lower,lower+range,false)
                        val fresh=chart(); renderer(fresh).computeAxis(lower,lower+range,false)
                        assertArrayEquals(fresh.xAxis.mEntries,retained.xAxis.mEntries,0.0)
                    }
                }
            }
        } finally { TimeZone.setDefault(old) }
    }
    @Test fun `hour ticks cover panning viewports in positive negative fractional zones and DST`() {
        val old = TimeZone.getDefault()
        try {
            for (name in listOf("UTC", "Europe/Helsinki", "Asia/Dhaka", "Asia/Kathmandu", "America/New_York")) {
                TimeZone.setDefault(TimeZone.getTimeZone(name))
                val chart = LineChart(RuntimeEnvironment.getApplication())
                chart.viewPortHandler.setChartDimens(400f,300f); chart.xAxis.setLabelCount(4,false)
                chart.xAxis.valueFormatter = com.github.mikephil.charting.formatter.IAxisValueFormatter { _, _ -> "00:00" }
                val origin = 1743292800000L
                val renderer = HistoryXAxisRenderer(origin,chart.viewPortHandler,chart.xAxis,chart.getTransformer(YAxis.AxisDependency.LEFT))
                var interval: Double? = null
                // A constant-scale drag must not blink or switch density at clock boundaries.
                repeat(100) { step ->
                    val start = step * 30000f
                    renderer.computeAxis(start,start+9000000f,false)
                    val ticks = chart.xAxis.mEntries
                    assertTrue("No visible ticks in $name",ticks.size >= 2)
                    assertTrue(ticks.all { it >= start && it <= start+9000000 })
                    val spacing = ticks[1]-ticks[0]
                    if (interval != null) assertEquals(interval!!,spacing,0.0)
                    interval = spacing
                }
            }
        } finally { TimeZone.setDefault(old) }
    }

}
