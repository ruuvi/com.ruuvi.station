package com.ruuvi.station.graph

import android.app.Application
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.highlight.Highlight
import com.ruuvi.station.R
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.graph.model.MouldRiskChartPoint
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.UnitType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-mdpi")
class MouldRiskChartComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val mould = UnitType.MouldRisk.Index
    private val units: UnitsConverter = mock()

    @Test
    fun `mould chart preserves gaps and rounds headings and markers from the precise reading`() {
        val chart = compose.runOnUiThread { LineChart(compose.activity) }
        val latestAvailable = mutableStateOf(true)
        val highlight = mutableStateOf<Float?>(null)
        val finalPoint = Entry(90_000f, 49.5f, MouldRiskChartPoint(49.499999, startsSegment = true))
        val points = mutableListOf(
            Entry(0f, 10f, MouldRiskChartPoint(10.0, startsSegment = true)),
            Entry(30_000f, 30f, MouldRiskChartPoint(30.0, startsSegment = false)),
            finalPoint,
        )
        compose.setContent {
            RuuviTheme {
                ChartViewPrototype(
                    lineChart = chart,
                    modifier = Modifier.height(330.dp),
                    chartData = points,
                    unitsConverter = units,
                    unitType = mould,
                    alertTriggered = false,
                    graphDrawDots = false,
                    showChartStats = true,
                    limits = null,
                    from = 0L,
                    to = 120_000L,
                    sharedX = highlight,
                    latestValueAvailable = latestAvailable.value,
                )
            }
        }

        compose.onNodeWithText("49").assertExists()
        compose.onNodeWithText("/100").assertExists()
        compose.runOnIdle {
            assertEquals(0f, chart.axisLeft.axisMinimum, 0f)
            assertEquals(100f, chart.axisLeft.axisMaximum, 0f)
            assertEquals(2, chart.data.dataSetCount)
            assertFalse(chart.data.getDataSetByIndex(0).isDrawCirclesEnabled)
            assertTrue(chart.data.getDataSetByIndex(1).isDrawCirclesEnabled)
            assertEquals(
                compose.activity.getString(R.string.chart_min_max_avg, "10", "49", "20"),
                getChartDescription(compose.activity, chart, points, units, mould),
            )
            val marker = chart.marker as ChartMarkerView
            marker.refreshContent(finalPoint, Highlight(finalPoint.x, finalPoint.y, 1))
            assertEquals("49/100", marker.findViewById<TextView>(R.id.tvContent).text.lines().first())
            highlight.value = finalPoint.x
        }
        compose.runOnIdle {
            assertEquals(1, chart.highlighted.single().dataSetIndex)
            latestAvailable.value = false
        }
        compose.onNodeWithText("— ").assertExists()
    }

    @Test
    fun `ordinary measurement charts keep their own range and marker formatting`() {
        val chart = compose.runOnUiThread { LineChart(compose.activity) }
        val temperature = UnitType.TemperatureUnit.Celsius
        whenever(units.getTemperatureRawWithoutUnitString(22.0, null)).thenReturn("22")
        whenever(units.getUnitStringForUnitType(temperature)).thenReturn("°C")
        whenever(units.getValue(any(), any(), any())).thenReturn("22 °C")
        val point = Entry(30_000f, 22f)
        val points = mutableListOf(point)
        val highlight = mutableStateOf<Float?>(null)

        compose.setContent {
            RuuviTheme {
                ChartViewPrototype(
                    lineChart = chart,
                    modifier = Modifier.height(330.dp),
                    chartData = points,
                    unitsConverter = units,
                    unitType = temperature,
                    alertTriggered = true,
                    graphDrawDots = true,
                    showChartStats = false,
                    limits = 18.0 to 26.0,
                    from = 0L,
                    to = 120_000L,
                    sharedX = highlight,
                )
            }
        }

        compose.onNodeWithText("22").assertExists()
        compose.onNodeWithText("/100").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(21f, chart.axisLeft.axisMinimum, 0f)
            assertEquals(23f, chart.axisLeft.axisMaximum, 0f)
            assertEquals(2, chart.axisLeft.limitLines.size)
            assertTrue(chart.data.getDataSetByIndex(0).isDrawCirclesEnabled)
            val marker = chart.marker as ChartMarkerView
            marker.refreshContent(point, Highlight(point.x, point.y, 0))
            assertEquals("22 °C", marker.findViewById<TextView>(R.id.tvContent).text.lines().first())
        }
    }
}
