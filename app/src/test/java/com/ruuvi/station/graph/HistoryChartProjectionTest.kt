package com.ruuvi.station.graph

import com.github.mikephil.charting.data.Entry
import com.ruuvi.station.graph.model.ChartContainer
import com.ruuvi.station.history.*
import com.ruuvi.station.units.model.UnitType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HistoryChartProjectionTest {
    @Test fun `panning and progress reuse entries but new context rebuilds drawing`() = runBlocking {
        val projection = HistoryChartProjection()
        val timeline = HistoryWindow(100, 10000)
        val overview = HistoryPlot(timeline)
        var state = HistoryController.State(sensor = "synthetic", overview = overview, visible = HistoryWindow(200, 500))
        var builds = 0
        suspend fun update() = projection.update(state) {
            builds++
            val entries = mutableListOf(Entry(100f, 20f))
            mutableListOf(ChartContainer(UnitType.TemperatureUnit.Celsius, null, entries, history =
                HistoryChartData(state, "t", listOf(entries), {}, { _, _ -> })))
        }
        val first = update().single()
        repeat(200) { offset ->
            state = state.copy(visible = HistoryWindow(200L + offset, 500L + offset), moving = true, progress = offset / 200f)
            val result = update().single()
            assertSame(first.data, result.data)
            assertSame(first.history!!.groups, result.history!!.groups)
            assertSame(state, result.history.state)
        }
        assertEquals(1, builds)
        state = state.copy(contexts = listOf(HistoryPlot(HistoryWindow(100, 1000))))
        assertNotSame(first.data, update().single().data)
        assertEquals(2, builds)
        state = state.copy(visible = timeline)
        update()
        assertEquals(3, builds)
    }
}
