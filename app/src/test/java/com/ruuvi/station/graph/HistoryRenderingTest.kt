package com.ruuvi.station.graph

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import com.ruuvi.station.history.HistoryWindow
import com.ruuvi.station.history.HistoryPlot
import com.ruuvi.station.history.HistoryController
import android.view.View
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.components.LimitLine
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.GapEntry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import com.github.mikephil.charting.renderer.LineChartRenderer
import com.ruuvi.station.history.HistorySample
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryRenderingTest {
    @Test fun `the end of a day with skipped midnight is midnight on the following date`() {
        val zone = java.util.TimeZone.getTimeZone("America/Santiago")
        val day = java.time.LocalDate.of(2019, 9, 8).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val end = calendarLocalDay(day, next = true, zone = zone)
        val expected = java.time.LocalDate.of(2019, 9, 9).atStartOfDay(zone.toZoneId()).toInstant().toEpochMilli()
        assertEquals(expected, end)
        assertEquals(23 * 3600000L, end - calendarLocalDay(day, zone = zone))
    }

    @Test fun `shared marker follows later coverage groups and clears over gaps`() {
        val chart = com.github.mikephil.charting.charts.LineChart(org.robolectric.RuntimeEnvironment.getApplication())
        chart.data = com.github.mikephil.charting.data.LineData(listOf(
            com.github.mikephil.charting.data.LineDataSet(listOf(Entry(0f, 1f), Entry(10f, 2f)), "first"),
            com.github.mikephil.charting.data.LineDataSet(listOf(Entry(20f, 3f), Entry(30f, 4f)), "second")))
        assertEquals(0, historyHighlightDataSet(chart, 5f)); assertEquals(1, historyHighlightDataSet(chart, 25f))
        assertNull(historyHighlightDataSet(chart, 15f)); assertNull(historyHighlightDataSet(chart, 31f))
    }

    private val fixtures = listOf(
        listOf(1000f to 2f),
        listOf(0f to 2f, 1000f to 4f, 2000f to 1f),
        listOf(0f to 2f, 1000f to 4f, 7_200_000f to 1f),
        listOf(0f to 2f, 7_200_000f to 4f, 14_400_000f to 1f),
        listOf(0f to 2f, 7_200_000f to 4f, 7_201_000f to 1f)
    )
    private fun entries(values: List<Pair<Float, Float>>): List<Entry> {
        var segment = 0
        return values.mapIndexed { index, (x,y) ->
            if (index > 0 && x - values[index - 1].first > 3_600_000) segment++
            Entry(x, y, HistorySample(x.toLong() / 1000, y.toDouble(), segment))
        }
    }
    @Test fun settledDetailUsesItsOwnExtremaWithoutFlatteningOrChangingTheOverview() {
        val timeline = com.ruuvi.station.history.HistoryWindow(0, 10000)
        val minute = com.ruuvi.station.history.HistoryWindow(1000, 1060)
        val overview = com.ruuvi.station.history.HistoryPlot(timeline, statistics = mapOf("t" to com.ruuvi.station.history.HistoryStatistics(-20.0, 100.0, 20.0)), complete = true)
        val detail = com.ruuvi.station.history.HistoryPlot(minute, statistics = mapOf("t" to com.ruuvi.station.history.HistoryStatistics(19.0, 21.0, 20.0)), complete = true)
        fun bounds(state: HistoryController.State) = com.ruuvi.station.graph.HistoryChartData(state, "t", emptyList(), {}, { _, _ -> }).bounds()
        val ready = HistoryController.State(overview = overview, detail = detail, visible = minute)
        assertEquals(19.0 to 21.0, bounds(ready))
        assertEquals(-20.0 to 100.0, bounds(ready.copy(moving = true)))
        assertEquals(-20.0 to 100.0, bounds(ready.copy(detail = detail.copy(complete = false))))
        assertEquals(-20.0 to 100.0, bounds(ready.copy(detail = null, visible = timeline)))
    }

    @Test fun `prepared geometry is reused and invalidates when alert limits change or renderer releases`() {
        val chart = LineChart(RuntimeEnvironment.getApplication())
        val renderer = HistoryLineChartRenderer(chart)
        val set = LineDataSet(entries(fixtures[2]), "")
        val first = renderer.buildLineDataSetWithIntersections(set, null, null, 3_600_000f)
        assertSame(first, renderer.buildLineDataSetWithIntersections(set, null, null, 3_600_000f))
        val alerts = renderer.buildLineDataSetWithIntersections(set, 3f, 1.5f, 3_600_000f)
        assertNotSame(first, alerts)
        assertSame(alerts, renderer.buildLineDataSetWithIntersections(set, 3f, 1.5f, 3_600_000f))
        val fresh = HistoryLineChartRenderer(chart).buildLineDataSetWithIntersections(set, 3f, 1.5f, 3_600_000f)
        assertEquals(fresh.entryCount, alerts.entryCount)
        for (i in 0 until fresh.entryCount) {
            val a = fresh.getEntryForIndex(i) as GapEntry; val b = alerts.getEntryForIndex(i) as GapEntry
            assertEquals(a.x, b.x, 0f); assertEquals(a.y, b.y, 0f)
            assertEquals(a.isGap, b.isGap); assertEquals(a.isSinglePoint, b.isSinglePoint)
        }
        renderer.releaseBitmap()
        assertNotSame(alerts, renderer.buildLineDataSetWithIntersections(set, 3f, 1.5f, 3_600_000f))
    }

    @Test fun `raw gap flags match the shipped renderer for unsampled readings`() {
        val chart = LineChart(RuntimeEnvironment.getApplication())
        val legacy = LineChartRenderer(chart, chart.animator, chart.viewPortHandler)
        val history = HistoryLineChartRenderer(chart)
        for (fixture in fixtures.filter { it.size > 1 }) for (limits in listOf(false, true)) {
            val set = LineDataSet(entries(fixture), "")
            val old = legacy.buildLineDataSetWithIntersections(set, if (limits) 3f else null, if (limits) 1.5f else null, 3_600_000f)
            val new = history.buildLineDataSetWithIntersections(set, if (limits) 3f else null, if (limits) 1.5f else null, 3_600_000f)
            assertEquals(old.entryCount, new.entryCount)
            for (i in 0 until old.entryCount) {
                val a = old.getEntryForIndex(i) as GapEntry; val b = new.getEntryForIndex(i) as GapEntry
                assertEquals("gap fixture=$fixture i=$i", a.isGap, b.isGap)
                assertEquals("single fixture=$fixture i=$i", a.isSinglePoint, b.isSinglePoint)
            }
        }
    }
    @Test fun `line fill dots alerts and isolated stems match pixel for pixel`() {
        for (fixture in fixtures.filter { it.size > 1 }) for (dots in listOf(false, true)) for (limits in listOf(false, true)) {
            fun render(history: Boolean): Bitmap {
                val chart = LineChart(RuntimeEnvironment.getApplication())
                chart.setViewPortOffsets(20f, 20f, 20f, 20f)
                chart.axisLeft.axisMinimum = 0f; chart.axisLeft.axisMaximum = 5f
                chart.axisRight.isEnabled = false; chart.axisLeft.isEnabled = false; chart.xAxis.isEnabled = false
                chart.legend.isEnabled = false; chart.description.isEnabled = false
                chart.xAxis.axisMinimum = -10000f; chart.xAxis.axisMaximum = maxOf(10000f, fixture.last().first + 10000)
                if (limits) { chart.axisLeft.addLimitLine(LimitLine(3f)); chart.axisLeft.addLimitLine(LimitLine(1.5f)) }
                val samples = entries(fixture).map { it.data as HistorySample }
                val window = HistoryWindow(samples.first().timestamp, samples.last().timestamp)
                val selected = samples[samples.size / 2]
                val minute = HistoryWindow(selected.timestamp, selected.timestamp)
                val overview = HistoryPlot(window, mapOf("t" to samples), coverage = listOf(window), complete = true)
                val detail = HistoryPlot(minute, mapOf("t" to listOf(selected.copy(segment = 0))), coverage = listOf(minute), complete = true)
                val groups = if (history) HistoryController.State(overview = overview, detail = detail).groups("t") else listOf(samples)
                val sets = groups.map { group -> object : LineDataSet(group.map { Entry(it.timestamp * 1000f, it.value.toFloat(), it) }, "") {
                    override fun getCircleColor(index: Int): Int = super.getCircleColor(0)
                }.apply {
                    maximumGapBetweenPoints = 3_600_000f; lineWidth = 1f; circleRadius = 1.5f
                    setDrawFilled(true); setDrawCircles(dots); setDrawCircleHole(false); setDrawValues(false)
                } }
                chart.data = LineData(sets)
                if (history) chart.renderer = HistoryLineChartRenderer(chart)
                chart.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
                chart.layout(0,0,600,300); chart.notifyDataSetChanged()
                return Bitmap.createBitmap(600,300,Bitmap.Config.ARGB_8888).also {
                    chart.draw(Canvas(it)); it.eraseColor(android.graphics.Color.TRANSPARENT); chart.draw(Canvas(it))
                }
            }
            val expected = render(false); val actual = render(true)
            assertTrue("fixture=$fixture dots=$dots limits=$limits", expected.sameAs(actual))
            expected.recycle(); actual.recycle()
        }
    }
    @Test fun `a single reading uses the existing small isolated point stem style`() {
        val chart = LineChart(RuntimeEnvironment.getApplication())
        val result = HistoryLineChartRenderer(chart).buildLineDataSetWithIntersections(LineDataSet(entries(fixtures.first()), ""), null, null, 3_600_000f)
        assertTrue((result.getEntryForIndex(0) as GapEntry).isSinglePoint)
    }
    @Test fun `sampling cannot invent gaps in continuous readings`() {
        val chart = LineChart(RuntimeEnvironment.getApplication())
        val set = LineDataSet(listOf(Entry(0f,1f, HistorySample(0,1.0,0)), Entry(20_000_000f,2f,HistorySample(20000,2.0,0))), "")
        val result = HistoryLineChartRenderer(chart).buildLineDataSetWithIntersections(set,null,null,3_600_000f)
        assertFalse((result.getEntryForIndex(1) as GapEntry).isGap)
        assertFalse((result.getEntryForIndex(0) as GapEntry).isSinglePoint)
    }
    @Test fun `maximum minute zoom retains the original continuous line and fill`() {
        val range = HistoryWindow(0, 10 * 86400)
        val middle = range.until / 2
        val samples = listOf(HistorySample(middle - 60, 2.0, 0), HistorySample(middle, 2.5, 0), HistorySample(middle + 60, 3.0, 0))
        val overview = HistoryPlot(range, mapOf("t" to samples), coverage = listOf(range), complete = true)
        val minute = HistoryWindow(middle - 30, middle + 30)
        val detail = HistoryPlot(minute, mapOf("t" to listOf(samples[1])), coverage = listOf(minute), complete = true)
        val state = HistoryController.State(overview = overview, detail = detail, visible = minute)
        for (dots in listOf(false, true)) for (alerts in listOf(false, true)) {
            fun render(history: Boolean): Bitmap {
                val chart = LineChart(RuntimeEnvironment.getApplication())
                chart.setViewPortOffsets(20f, 20f, 20f, 20f)
                chart.axisLeft.axisMinimum = 0f; chart.axisLeft.axisMaximum = 5f
                chart.axisRight.isEnabled = false; chart.axisLeft.isEnabled = false; chart.xAxis.isEnabled = false
                chart.legend.isEnabled = false; chart.description.isEnabled = false
                chart.xAxis.axisMinimum = 0f; chart.xAxis.axisMaximum = range.until * 1000f
                if (alerts) { chart.axisLeft.addLimitLine(LimitLine(2.6f)); chart.axisLeft.addLimitLine(LimitLine(2.4f)) }
                val groups = if (history) state.groups("t") else listOf(samples)
                val sets = groups.map { group -> object : LineDataSet(group.map { Entry(it.timestamp * 1000f, it.value.toFloat(), it) }, "") {
                    override fun getCircleColor(index: Int): Int = super.getCircleColor(0)
                }.apply {
                    maximumGapBetweenPoints = 3_600_000f; lineWidth = 1f; circleRadius = 1.5f
                    setDrawFilled(true); setDrawCircles(dots); setDrawCircleHole(false); setDrawValues(false)
                } }
                chart.data = LineData(sets)
                if (history) chart.renderer = HistoryLineChartRenderer(chart)
                chart.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
                chart.layout(0, 0, 600, 300); chart.notifyDataSetChanged()
                chart.viewPortHandler.setMaximumScaleX(14400f)
                val matrix = Matrix().apply { setValues(floatArrayOf(14400f, 0f, -7199.5f * chart.viewPortHandler.contentWidth(), 0f, 1f, 0f, 0f, 0f, 1f)) }
                chart.viewPortHandler.refresh(matrix, chart, false)
                return Bitmap.createBitmap(600, 300, Bitmap.Config.ARGB_8888).also { chart.draw(Canvas(it)) }
            }
            val expected = render(false); val actual = render(true)
            assertTrue("Minute zoom dots=$dots alerts=$alerts must match local rendering", expected.sameAs(actual))
            expected.recycle(); actual.recycle()
        }
    }

    @Test fun `long axis remains bounded and dates round trip across DST`() {
        val chart = LineChart(RuntimeEnvironment.getApplication())
        chart.viewPortHandler.setChartDimens(600f,300f)
        chart.xAxis.setLabelCount(5, false)
        val renderer = HistoryXAxisRenderer(0, chart.viewPortHandler, chart.xAxis, chart.getTransformer(com.github.mikephil.charting.components.YAxis.AxisDependency.LEFT))
        renderer.computeAxis(0f, 1096 * 86400_000f, false)
        assertTrue(chart.xAxis.mEntryCount <= 12)
        val zone = TimeZone.getTimeZone("Europe/Oslo")
        val day = 1743292800000L // March 30 2025, the DST transition
        val start = calendarLocalDay(day, zone = zone); val end = calendarLocalDay(day, next = true, zone = zone)
        assertEquals(day, calendarUtcDay(start, zone)); assertEquals(23 * 3600000L, end - start)
        assertEquals(1096 * 24, historyDurationHours(1096, true).last())
        assertEquals(0, historyDurationHours(0, true).single())
        assertEquals(1096 + 6, historyDurationHours(1096, false).size)
        assertTrue(historyDurationHours(30,true).all { it <= 30 * 24 })
    }
}
