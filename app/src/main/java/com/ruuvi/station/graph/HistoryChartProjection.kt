package com.ruuvi.station.graph

import com.ruuvi.station.graph.model.ChartContainer
import com.ruuvi.station.history.HistoryController

/** One screen collector: gesture/progress changes reuse entries and sensor metadata. */
class HistoryChartProjection {
    private var previous: HistoryController.State? = null
    private var charts = mutableListOf<ChartContainer>()

    suspend fun update(state: HistoryController.State,
                       build: suspend () -> MutableList<ChartContainer>): MutableList<ChartContainer> {
        val old = previous
        val sameDrawing = old != null && old.sensor == state.sensor && old.zoomed == state.zoomed &&
            old.overview === state.overview && old.detail === state.detail && old.contexts === state.contexts
        charts = if (sameDrawing) charts.map { chart ->
            chart.copy(history = chart.history?.copy(state = state))
        }.toMutableList() else build()
        previous = state
        return charts
    }

    /** Refused access: the same chart frames with every reading gone. */
    fun withoutReadings(state: HistoryController.State): MutableList<ChartContainer> {
        charts = charts.map { chart ->
            chart.copy(data = mutableListOf(), history = chart.history?.copy(state = state, groups = emptyList()))
        }.toMutableList()
        previous = state
        return charts
    }
}
