package com.ruuvi.station.history

import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.listener.ChartTouchListener
import com.ruuvi.station.alarm.domain.AlarmSensorStatus
import com.ruuvi.station.app.preferences.Preferences
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.graph.*
import com.ruuvi.station.graph.model.ChartContainer
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.util.Period
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Exercises the production lazy chart list, including views never laid out and rows disposed on scroll. */
class HistoryOffscreenChartsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun tenGraphsKeepSharedZoomAndPanWhileScrollingAndLoadingDetail() = journey(10)
    @Test fun threeYearGraphsKeepSharedZoomAndPanWhileScrollingAndLoadingDetail() = journey(1096)

    @Test fun fullScreenKeepsZoomAcrossPreviouslyVisitedCharts() = journey(10, fullScreen = true, visitBeforeZoom = true)
    @Test fun threeYearFullScreenKeepsZoomAcrossPreviouslyVisitedCharts() = journey(1096, fullScreen = true, visitBeforeZoom = true)

    @Test fun phoneSwipesKeepTenDayZoomAcrossAllCharts() = journey(10, fullScreen = true, visitBeforeZoom = true, swipeScroll = true)
    @Test fun phoneSwipesKeepThreeYearZoomAcrossAllCharts() = journey(1096, fullScreen = true, visitBeforeZoom = true, swipeScroll = true)

    @Test fun phoneSwipesKeepMaximumZoomAcrossAllCharts() = journey(1096, fullScreen = true, visitBeforeZoom = true, swipeScroll = true, maximumZoom = true)

    private fun journey(days: Int, fullScreen: Boolean = false, visitBeforeZoom: Boolean = false, swipeScroll: Boolean = false, maximumZoom: Boolean = false) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = HistoryController(scope, clock = { 2_000_000_000_000 })
        val window = HistoryWindow(1_800_000_000, 1_800_000_000 + days * 86400L)
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val scrollRequests = MutableSharedFlow<UnitType>(extraBufferCapacity = 1)
        val types = listOf(UnitType.TemperatureUnit.Celsius, UnitType.HumidityUnit.Relative,
            UnitType.PressureUnit.HectoPascal, UnitType.HumidityUnit.Absolute, UnitType.HumidityUnit.DewPoint,
            UnitType.AirQuality.AqiIndex, UnitType.CO2.Ppm, UnitType.PM.PM25, UnitType.VOC.VocIndex, UnitType.NOX.NoxIndex)
        val charts = mutableListOf<LineChart>()
        val models = mutableMapOf<LineChart, HistoryChartData>()
        fun plot(range: HistoryWindow, complete: Boolean) = HistoryPlot(range,
            samples = mapOf("t" to (0..200).map { HistorySample(range.since + (range.until - range.since) * it / 200, 20.0 + it % 10, 0) }),
            coverage = listOf(range), complete = complete)
        compose.setContent {
            RuuviTheme(darkTheme = true) {
                val state by controller.state.collectAsState()
                val units = remember { UnitsConverter(compose.activity, PreferencesRepository(Preferences(compose.activity))) }
                if (fullScreen) {
                    val sensor = remember { RuuviTag("FA:00:00:00:00:01", "Synthetic", "Synthetic",
                        0.0, 0.0, 0.0, 0, null, null, lastSync = null, networkLastSync = null,
                        networkSensor = true, owner = null, subscriptionName = "Business", firmware = null,
                        defaultDisplayOrder = false, displayOrder = types, possibleDisplayOptions = types,
                        description = null, valuesToDisplay = emptyList(), latestMeasurement = null) }
                    val period = remember { Period.getInstance(days * 24) }
                    val updater = remember { { _: String -> flow {
                        val projection = HistoryChartProjection()
                        controller.state.collect { current ->
                            if (current.timeline == null) return@collect
                            val containers = projection.update(current) {
                                types.map { type ->
                                    val model = HistoryChartData(current, "t", current.groups("t").map { group -> group.map {
                                        Entry(((it.timestamp - window.since) * 1000).toFloat(), it.value.toFloat(), it)
                                    } }, controller::interaction, { a, b -> controller.move(a / 1000, b / 1000) })
                                    ChartContainer(type, null, model.groups.flatten().toMutableList(),
                                        from = window.since * 1000, to = window.until * 1000, history = model)
                                }.toMutableList()
                            }
                            emit(containers)
                            charts.clear(); charts.addAll(containers.mapNotNull { it.uiComponent })
                        }
                    } } }
                    ChartsView(Modifier.fillMaxSize(), sensor, units, true, false, true,
                        remember { MutableSharedFlow<String>() }, period, 1, scrollRequests, updater)
                } else {
                val views = remember { types.map { LineChart(compose.activity) }.also(charts::addAll) }
                val containers = types.mapIndexed { index, type ->
                    val model = HistoryChartData(state, "t", state.groups("t").map { group -> group.map {
                        Entry(((it.timestamp - window.since) * 1000).toFloat(), it.value.toFloat(), it)
                    } }, controller::interaction, { a, b -> controller.move(a / 1000, b / 1000) })
                    SideEffect { models[views[index]] = model }
                    ChartContainer(type, views[index], model.groups.flatten().toMutableList(),
                        from = window.since * 1000, to = window.until * 1000, history = model)
                }
                LaunchedEffect(views) {
                    chartsInitialSetup(compose.activity, units, types.zip(views)) { models[it] }
                }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    VerticalChartsPrototype(Modifier.fillMaxSize(), containers, AlarmSensorStatus.NoAlarms,
                        units, false, true, maxHeight / 3, scrollRequests,
                        remember { mutableStateOf<Float?>(null) }, needsScroll = true)
                }
                }
            }
        }
        fun scrollTo(index: Int) {
            if (swipeScroll) {
                val expected = controller.state.value.visible
                repeat(16) {
                    val bounds = Rect()
                    val target = charts[index]
                    if (target.isAttachedToWindow && target.getGlobalVisibleRect(bounds) && bounds.height() >= target.height * .85) {
                        assertEquals("Vertical page swipes must not change the selected time window", expected, controller.state.value.visible)
                        return
                    }
                    swipePage(up = index > 0)
                }
                fail("Page swipe did not reveal graph $index")
            }
            compose.runOnIdle { assertTrue(scrollRequests.tryEmit(types[index])) }
            compose.waitForIdle()
            compose.waitUntil(10000) { charts[index].isAttachedToWindow && charts[index].getGlobalVisibleRect(Rect()) }
            compose.waitForIdle()
        }
        fun assertWindow(index: Int, expected: HistoryWindow) {
            val chart = charts[index]
            assertEquals("Graph $index left edge", expected.since.toDouble(), window.since + chart.lowestVisibleX / 1000.0, maxOf(2.0, window.seconds / 8_000_000.0))
            assertEquals("Graph $index right edge", expected.until.toDouble(), window.since + chart.highestVisibleX / 1000.0, maxOf(2.0, window.seconds / 8_000_000.0))
        }
        try {
            compose.runOnIdle {
                controller.start("synthetic", "ten-graphs", window) { range, policy -> flow {
                    if (policy.renderPoints > 400) return@flow
                    calls.incrementAndGet()
                    if (range != window) {
                        emit(HistoryProgress(plot(range, false), .4f, 1, 0, downloading = true))
                        gate.await()
                    }
                    emit(HistoryProgress(plot(range, true), 1f, 2, 0))
                } }
            }
            compose.waitUntil(10000) { controller.state.value.overview?.complete == true }
            compose.waitForIdle()
            if (visitBeforeZoom) { scrollTo(9); scrollTo(0) }
            if (maximumZoom) compose.runOnIdle {
                val chart = charts.first()
                chart.zoom(chart.viewPortHandler.maxScaleX, 1f, chart.width / 2f, chart.height / 2f)
                chart.onChartGestureListener.onChartGestureEnd(null, ChartTouchListener.ChartGesture.X_ZOOM)
            } else pinch(charts.first())
            compose.waitUntil(10000) { calls.get() == 2 && controller.state.value.progress != null }
            compose.waitForIdle()
            val zoomed = controller.state.value.visible!!
            assertTrue(zoomed.seconds < window.seconds / 2)
            compose.runOnIdle { (0..2).forEach { assertWindow(it, zoomed) } }

            scrollTo(9)
            compose.runOnIdle {
                (7..9).forEach { assertWindow(it, zoomed) }
                assertEquals("Scrolling must not restart the pending download", 2, calls.get())
            }
            drag(charts[8])
            compose.waitUntil(10000) { controller.state.value.visible != zoomed && calls.get() == 3 }
            compose.waitForIdle()
            val panned = controller.state.value.visible!!
            compose.runOnIdle { charts[8].zoom(1f, 2f, 0f, 0f) }
            scrollTo(0)
            compose.runOnIdle {
                (0..2).forEach { assertWindow(it, panned) }
                assertEquals(3, calls.get())
                gate.complete(Unit)
            }
            compose.waitUntil(10000) { controller.state.value.detail?.complete == true }
            compose.waitForIdle()
            scrollTo(9)
            compose.runOnIdle {
                (7..9).forEach { assertWindow(it, panned) }
                assertEquals("Per-chart Y zoom must also survive disposal", 2f, charts[8].viewPortHandler.scaleY, .001f)
                assertEquals("Returning to a downloaded viewport must stay local", 3, calls.get())
            }
            scrollTo(0)
            compose.runOnIdle {
                charts[0].fitScreen()
                charts[0].onChartGestureListener.onChartGestureEnd(null, ChartTouchListener.ChartGesture.X_ZOOM)
            }
            compose.waitForIdle()
            scrollTo(9)
            compose.runOnIdle {
                assertEquals(window, controller.state.value.visible)
                (7..9).forEach { assertWindow(it, window) }
                assertEquals(3, calls.get())
            }
        } finally { compose.runOnIdle { controller.stop(true); scope.cancel() } }
    }

    private fun swipePage(up: Boolean) {
        val bounds = Rect()
        instrumentation.runOnMainSync {
            compose.activity.findViewById<android.view.View>(android.R.id.content).getGlobalVisibleRect(bounds)
        }
        val down = SystemClock.uptimeMillis()
        for (step in 0..20) {
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 20 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val fraction = if (up) .85f - .65f * step / 20 else .2f + .65f * step / 20
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.top + bounds.height() * fraction, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, false))
            event.recycle(); SystemClock.sleep(16)
        }
        compose.waitForIdle()
    }

    private fun pinch(chart: LineChart) {
        val position = IntArray(2)
        instrumentation.runOnMainSync { chart.getLocationOnScreen(position) }
        val center = position[0] + chart.width * .5f
        val y = position[1] + chart.height * .5f
        val down = SystemClock.uptimeMillis()
        val properties = Array(2) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun send(action: Int, distance: Float, count: Int) {
            val coordinates = Array(count) { index -> MotionEvent.PointerCoords().apply {
                x = center + (if (index == 0) -1 else 1) * chart.width * distance
                this.y = y; pressure = 1f; size = 1f
            } }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, count, properties, coordinates,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, false)); event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, .08f, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), .08f, 2)
        repeat(12) { send(MotionEvent.ACTION_MOVE, .08f + .34f * (it + 1) / 12, 2); SystemClock.sleep(16) }
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), .42f, 2)
        send(MotionEvent.ACTION_UP, .42f, 1)
        compose.waitForIdle()
    }

    private fun drag(chart: LineChart) {
        val position = IntArray(2)
        instrumentation.runOnMainSync { chart.getLocationOnScreen(position) }
        val visible = Rect()
        instrumentation.runOnMainSync {
            assertTrue("Pan target must be attached", chart.isAttachedToWindow)
            assertTrue("Pan target must be visible", chart.getGlobalVisibleRect(visible))
        }
        val down = SystemClock.uptimeMillis()
        for (step in 0..14) {
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 14 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                visible.left + visible.width() * (.65f - step * .025f), visible.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, false)); event.recycle(); SystemClock.sleep(16)
        }
        compose.waitForIdle()
    }
}
