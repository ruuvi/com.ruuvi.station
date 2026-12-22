package com.ruuvi.station.graph

import android.app.Application
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.core.view.descendants
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.ruuvi.station.alarm.domain.AlarmSensorStatus
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.graph.model.ChartContainer
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.Accuracy
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.util.Period
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [31])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryChartScrollTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val cleared = MutableSharedFlow<String>(extraBufferCapacity = 1)

    private fun showHistory(
        history: ((List<ChartContainer>) -> Flow<MutableList<ChartContainer>>)? = null,
    ): List<ChartContainer> {
        val sensor = mock<RuuviTag> {
            on { id } doReturn "air"
            on { alarmSensorStatus } doReturn AlarmSensorStatus.NoAlarms
        }
        val preferences = mock<PreferencesRepository> {
            on { getPressureUnit() } doReturn UnitType.PressureUnit.Pascal
            on { getPmAccuracy() } doReturn Accuracy.Accuracy1
        }
        val converter = UnitsConverter(compose.activity, preferences)
        val charts = listOf(
            UnitType.CO2.Ppm, UnitType.PM.PM10, UnitType.PM.PM25, UnitType.PM.PM40,
            UnitType.PM.PM100, UnitType.VOC.VocIndex, UnitType.NOX.NoxIndex,
            UnitType.Luminosity.Lux, UnitType.SignalStrengthUnit.SignalDbm,
        ).mapIndexedTo(mutableListOf()) { index, unit -> container(unit, index, from = 0L) }
        val updates = history?.invoke(charts) ?: flowOf(charts)
        compose.setContent {
            RuuviTheme {
                ChartsView(
                    modifier = Modifier,
                    sensor = sensor,
                    unitsConverter = converter,
                    selected = true,
                    graphDrawDots = false,
                    showChartStats = true,
                    chartCleared = cleared,
                    viewPeriod = Period.All,
                    size = Size(1080f, 1800f),
                    chartSizeLevel = 1,
                    scrollToChartEvent = emptyFlow(),
                    historyUpdater = { updates },
                )
            }
        }

        return charts
    }

    @Test
    @Config(qualifiers = "land")
    fun `clearing landscape history removes the mounted chart`() {
        val charts = showHistory()
        val title = compose.activity.getString(charts.first().unitType.measurementName).substringBefore(" (")
        compose.onNodeWithText(title).assertIsDisplayed()

        compose.runOnIdle { assertTrue(cleared.tryEmit("air")) }

        compose.onNodeWithText(title).assertDoesNotExist()
    }

    @Test
    fun `scrolling back to an offscreen Air chart restores its zoom in a new view`() {
        val charts = showHistory()
        val list = compose.onNode(hasScrollToIndexAction())
        val firstTitle = compose.activity.getString(charts.first().unitType.measurementName).substringBefore(" (")
        compose.onNodeWithText(firstTitle).assertIsDisplayed()
        val original = compose.runOnIdle {
            chartAt(0).also { chart ->
                val viewport = chart.viewPortHandler
                viewport.matrixTouch.setScale(2f, 3f)
                viewport.matrixTouch.postTranslate(-120f, 0f)
                viewport.refresh(viewport.matrixTouch, chart, true)
                chart.onChartGestureListener.onChartScale(null, 2f, 3f)
            }
        }
        list.performScrollToIndex(charts.lastIndex)
        compose.onNodeWithText(firstTitle).assertDoesNotExist()
        compose.runOnIdle {
            val viewport = chartAt(charts.lastIndex).viewPortHandler
            assertEquals(2f, viewport.scaleX, 0.001f)
            assertEquals(1f, viewport.scaleY, 0.001f)
            assertEquals(-120f, viewport.transX, 0.001f)
        }
        list.performScrollToIndex(0)
        compose.onNodeWithText(firstTitle).assertIsDisplayed()
        compose.runOnIdle {
            val restored = chartAt(0)
            assertNotSame(original, restored)
            assertEquals(2f, restored.viewPortHandler.scaleX, 0.001f)
            assertEquals(3f, restored.viewPortHandler.scaleY, 0.001f)
            assertEquals(-120f, restored.viewPortHandler.transX, 0.001f)
        }
    }

    @Test
    fun `reset clears the zoom of visible and offscreen charts`() {
        compose.runOnIdle {
            val group = HistoryChartGroup()
            fun mount(unit: UnitType) = LineChart(compose.activity).also {
                group.register(it, unit)
                it.layout(0, 0, 500, 300)
            }

            val first = mount(UnitType.CO2.Ppm)
            val second = mount(UnitType.Luminosity.Lux)
            first.onChartGestureListener.onChartGestureStart(null, null)
            first.viewPortHandler.matrixTouch.setScale(2f, 3f)
            first.onChartGestureListener.onChartGestureEnd(null, null)
            assertEquals(2f, second.viewPortHandler.scaleX, 0.001f)
            group.release(first, UnitType.CO2.Ppm)

            group.reset()

            assertEquals(1f, second.viewPortHandler.scaleX, 0.001f)
            val restored = mount(UnitType.CO2.Ppm)
            assertEquals(1f, restored.viewPortHandler.scaleX, 0.001f)
            assertEquals(1f, restored.viewPortHandler.scaleY, 0.001f)
        }
    }

    @Test
    fun `prefetch at zero size does not discard the shared pan offset`() {
        compose.runOnIdle {
            val group = HistoryChartGroup()
            val source = LineChart(compose.activity)
            group.register(source, UnitType.CO2.Ppm)
            source.layout(0, 0, 500, 300)
            source.viewPortHandler.matrixTouch.setScale(2f, 1f)
            source.viewPortHandler.matrixTouch.postTranslate(-120f, 0f)
            source.onChartGestureListener.onChartTranslate(null, -120f, 0f)

            val prefetched = LineChart(compose.activity)
            group.register(prefetched, UnitType.Luminosity.Lux)
            prefetched.measure(0, 0)
            prefetched.layout(0, 0, 0, 0)
            prefetched.layout(0, 0, 500, 300)

            assertEquals(-120f, prefetched.viewPortHandler.transX, 0.001f)
        }
    }

    @Test
    fun `a chart recreated after a history update shows the same time range as its panned neighbours`() {
        val history = MutableStateFlow<MutableList<ChartContainer>>(mutableListOf())
        val charts = showHistory { charts -> history.also { it.value = charts.toMutableList() } }
        val list = compose.onNode(hasScrollToIndexAction())
        val firstTitle = compose.activity.getString(charts.first().unitType.measurementName).substringBefore(" (")
        compose.onNodeWithText(firstTitle).assertIsDisplayed()
        compose.runOnIdle {
            val chart = chartAt(0)
            val viewport = chart.viewPortHandler
            viewport.matrixTouch.setScale(2f, 1f)
            viewport.matrixTouch.postTranslate(-120f, 0f)
            viewport.refresh(viewport.matrixTouch, chart, true)
            chart.onChartGestureListener.onChartTranslate(null, -120f, 0f)
        }
        list.performScrollToIndex(charts.lastIndex)
        compose.onNodeWithText(firstTitle).assertDoesNotExist()

        // A rolling period moves on 30 s while the first chart is off screen.
        compose.runOnIdle {
            history.value = charts.mapIndexedTo(mutableListOf()) { index, it ->
                container(it.unitType, index, from = 30_000L)
            }
        }
        // The panned chart on screen keeps the range it was panned in.
        val (lowestVisible, highestVisible) = compose.runOnIdle {
            val neighbour = chartAt(charts.lastIndex)
            assertEquals(0f, neighbour.data.xMin, 0.001f)
            neighbour.lowestVisibleX to neighbour.highestVisibleX
        }
        list.performScrollToIndex(0)
        compose.onNodeWithText(firstTitle).assertIsDisplayed()

        compose.runOnIdle {
            val restored = chartAt(0)
            assertEquals(60_000f, restored.xAxis.axisMaximum, 0.001f)
            // The new point at time 30 000 is drawn at that time; the one after the range is left out.
            assertEquals(30_000f, restored.data.xMin, 0.001f)
            assertEquals(30_000f, restored.data.xMax, 0.001f)
            assertEquals(lowestVisible, restored.lowestVisibleX, 0.001f)
            assertEquals(highestVisible, restored.highestVisibleX, 0.001f)
        }
    }

    // Points at times from and from + 60 s; the y values tell the charts apart.
    private fun container(unit: UnitType, index: Int, from: Long) = ChartContainer(
        unitType = unit,
        data = mutableListOf(Entry(0f, index.toFloat()), Entry(60_000f, index + 5f)),
        from = from,
        to = from + 60_000L,
    )

    private fun chartAt(index: Int): LineChart =
        (compose.activity.window.decorView as ViewGroup).descendants
            .filterIsInstance<LineChart>()
            .single { it.data.yMin == index.toFloat() }
}
