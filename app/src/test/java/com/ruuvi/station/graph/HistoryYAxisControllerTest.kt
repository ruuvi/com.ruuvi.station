package com.ruuvi.station.graph

import android.app.Activity
import android.app.Application
import android.graphics.Matrix
import android.os.Looper
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class HistoryYAxisControllerTest {
    private lateinit var activity: org.robolectric.android.controller.ActivityController<Activity>
    private lateinit var chart: LineChart
    private lateinit var controller: HistoryYAxisController
    @Before fun setup() {
        activity = Robolectric.buildActivity(Activity::class.java).setup()
        chart = LineChart(activity.get())
        chart.data = LineData(LineDataSet(listOf(Entry(0f, 10f), Entry(100f, 20f)), "synthetic"))
        activity.get().setContentView(chart)
        chart.layout(0, 0, 400, 300)
        chart.axisLeft.axisMinimum = 0f; chart.axisLeft.axisMaximum = 30f
        chart.notifyDataSetChanged()
        controller = HistoryYAxisController(chart)
    }
    @After fun cleanup() { controller.cancel(); activity.pause().stop().destroy() }
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun bounds() = chart.axisLeft.axisMinimum to chart.axisLeft.axisMaximum
    private fun assertBounds(low: Float, high: Float) {
        assertEquals(low, chart.axisLeft.axisMinimum, .02f); assertEquals(high, chart.axisLeft.axisMaximum, .02f)
    }
    @Test fun `settled range waits then fits gradually while repeated updates keep its deadline`() {
        controller.update(10.0 to 20.0, null, false, false)
        advance(100); assertBounds(0f, 30f)
        controller.update(10.0 to 20.0, null, false, false)
        advance(100)
        assertTrue(chart.axisLeft.axisMinimum in 0f..9f)
        assertTrue(chart.axisLeft.axisMaximum in 21f..30f)
        advance(400); assertBounds(9f, 21f)
        controller.update(10.1 to 19.9, null, false, false)
        advance(500); assertBounds(9f, 21f) // Tiny changes do not wobble the axis.
    }
    @Test fun `partial readings only expand and invalid empty input preserves the current range`() {
        controller.update(null, 10.0 to 20.0, false, false)
        advance(500); assertBounds(0f, 30f)
        controller.update(null, -10.0 to 40.0, false, false)
        advance(500); assertBounds(-11f, 41f)
        for (invalid in listOf(null, Double.NaN to 20.0, 10.0 to Double.POSITIVE_INFINITY, 30.0 to 20.0)) {
            controller.update(invalid, null, false, false)
            advance(500); assertBounds(-11f, 41f)
        }
        controller.update(null, 10.0 to 20.0, false, true)
        assertBounds(9f, 21f)
    }
    @Test fun `gesture cancels a pending fit and manual Y zoom blocks automatic fitting`() {
        controller.update(10.0 to 20.0, null, false, false)
        controller.update(10.0 to 20.0, null, true, false)
        advance(500); assertBounds(0f, 30f)
        chart.viewPortHandler.refresh(Matrix().apply { postScale(1f, 2f) }, chart, false)
        controller.update(10.0 to 20.0, null, false, false)
        advance(500); assertBounds(0f, 30f)
    }
    @Test fun `clearing data before or during fitting cancels animation without resetting the axis`() {
        controller.update(10.0 to 20.0, null, false, false)
        chart.data = null
        advance(500); assertBounds(0f, 30f)
        chart.data = LineData(LineDataSet(listOf(Entry(0f, 10f), Entry(100f, 20f)), "synthetic"))
        controller.update(10.0 to 20.0, null, false, false)
        advance(200)
        val before = bounds()
        chart.data = null
        advance(500); assertEquals(before, bounds())
    }
}
