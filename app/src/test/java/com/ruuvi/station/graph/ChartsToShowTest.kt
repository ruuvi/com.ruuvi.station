package com.ruuvi.station.graph

import com.github.mikephil.charting.data.Entry
import com.ruuvi.station.graph.model.ChartContainer
import com.ruuvi.station.units.model.UnitType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartsToShowTest {
    @Test
    fun `an empty mould graph first in the order does not hide the other graphs`() {
        assertTrue(hasChartsToShow(listOf(
            container(UnitType.MouldRisk.Index),
            container(UnitType.TemperatureUnit.Celsius, Entry(0f, 21f)),
        )))
    }

    @Test
    fun `an empty mould graph alone is still drawn`() {
        assertTrue(hasChartsToShow(listOf(container(UnitType.MouldRisk.Index))))
    }

    @Test
    fun `graphs with points later in the order are drawn`() {
        assertTrue(hasChartsToShow(listOf(
            container(UnitType.TemperatureUnit.Celsius),
            container(UnitType.HumidityUnit.Relative, Entry(0f, 50f)),
        )))
    }

    @Test
    fun `no history shows the empty state`() {
        assertFalse(hasChartsToShow(emptyList()))
        assertFalse(hasChartsToShow(listOf(
            container(UnitType.TemperatureUnit.Celsius),
            ChartContainer(UnitType.MouldRisk.Index, uiComponent = null, data = null),
        )))
    }

    private fun container(unitType: UnitType, vararg entries: Entry) =
        ChartContainer(unitType, uiComponent = null, data = entries.toMutableList())
}
