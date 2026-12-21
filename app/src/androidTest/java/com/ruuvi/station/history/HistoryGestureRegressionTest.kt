package com.ruuvi.station.history

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.ruuvi.station.R
import com.ruuvi.station.app.preferences.Preferences
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.graph.*
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.UnitType
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class HistoryGestureRegressionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun verticalScrollDuringZoomedDownloadKeepsStateAndClearMenu() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = HistoryController(scope, clock = { 2_000_000_000_000 })
        val window = HistoryWindow(1_800_000_000, 1_800_000_000 + 730 * 86400L)
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        lateinit var chart: LineChart
        lateinit var scroll: androidx.compose.foundation.ScrollState
        var current: HistoryChartData? = null
        var cleared = false
        fun plot(range: HistoryWindow, complete: Boolean) = HistoryPlot(range,
            samples = mapOf("t" to (0..200).map { HistorySample(range.since + (range.until-range.since)*it/200, 20.0 + it%10, 0) }),
            coverage = listOf(range), complete = complete)
        compose.setContent {
            RuuviTheme(darkTheme = true) {
                val state by controller.state.collectAsState()
                scroll = rememberScrollState()
                val units = remember { UnitsConverter(compose.activity, PreferencesRepository(Preferences(compose.activity))) }
                chart = remember { GestureTraceChart(compose.activity).also { applyChartStyle(compose.activity, it) } }
                val model = HistoryChartData(state, "t", state.groups("t").map { group -> group.map {
                    Entry(((it.timestamp-window.since)*1000).toFloat(), it.value.toFloat(), it)
                } }, controller::interaction, { a, b -> controller.move(a/1000, b/1000) })
                SideEffect { current = model }
                LaunchedEffect(chart) { synchronizeChartGestures(setOf(chart)) { current } }
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(top=24.dp)) {
                    Row(Modifier.fillMaxWidth().height(48.dp)) {
                        HistorySyncControl(false, "", state.progress, {}, {}, Modifier.weight(1f))
                        Box(Modifier.testTag("menu")) {
                            ThreeDotsMenu("synthetic", true, 1, true, {}, {}, { null }, { null },
                                { scope.launch { controller.clear(); cleared = true } }, {})
                        }
                    }
                    ChartViewPrototype(chart, Modifier.fillMaxWidth().height(320.dp), model.groups.flatten().toMutableList(), units,
                        UnitType.TemperatureUnit.Celsius, false, false, true, null, window.since*1000, window.until*1000,
                        remember { mutableStateOf<Float?>(null) }, model)
                    Spacer(Modifier.height(1200.dp))
                }
            }
        }
        try {
            compose.runOnIdle {
                controller.start("synthetic", "window", window) { range, policy -> flow {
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
            compose.runOnIdle {
                chart.zoom(8f, 1f, 0f, 0f)
                controller.move(window.since + chart.lowestVisibleX/1000.0, window.since + chart.highestVisibleX/1000.0)
            }
            compose.waitUntil(10000) { calls.get() == 2 && controller.state.value.progress != null }
            // State arrives before Compose has applied the partial-detail dataset. Capture
            // the displayed baseline after that frame, not the previous overview frame.
            compose.waitForIdle()
            val before = controller.state.value.visible
            val oldScale = chart.viewPortHandler.scaleX
            val oldData = chart.data
            swipe(chart, vertical = true)
            assertTrue("Vertical scroll=${scroll.value}/${scroll.maxValue}; moving=${controller.state.value.moving}; scaleY=${chart.viewPortHandler.scaleY}; events=${(chart as GestureTraceChart).events}", scroll.value > 20)
            compose.runOnIdle {
                assertEquals("Vertical scrolling must keep the same horizontal window", before, controller.state.value.visible)
                assertEquals(2, calls.get())
                assertEquals(oldScale, chart.viewPortHandler.scaleX, .001f)
                assertSame("Gesture/progress state must not rebuild chart datasets", oldData, chart.data)
                assertFalse(controller.state.value.moving)
                gate.complete(Unit)
            }
            compose.waitUntil(10000) { controller.state.value.detail?.complete == true }
            compose.runOnIdle { scope.launch { scroll.scrollTo(0) } }
            compose.waitForIdle()
            swipe(chart, vertical = false)
            compose.waitUntil(10000) {
                val state = controller.state.value
                state.visible != before && state.detail?.window == state.visible && state.detail?.complete == true
            }
            assertEquals(3, calls.get())
            compose.onNodeWithTag("menu").performTouchInput { click() }
            compose.onNodeWithText(compose.activity.getString(R.string.clear_view)).performClick()
            compose.onNodeWithText(compose.activity.getString(R.string.clear)).performClick()
            compose.waitUntil(10000) { cleared }
            compose.waitUntil(10000) { controller.state.value.overview?.complete == true && (chart.data?.entryCount ?: 0) == 0 }
            compose.runOnIdle {
                assertEquals("synthetic", controller.state.value.sensor)
                assertEquals(window, controller.state.value.timeline)
                assertTrue(controller.state.value.groups("t").isEmpty())
            }
        } finally { compose.runOnIdle { controller.stop(true); scope.cancel() } }
    }

    @Test fun detailArrivalFitsYGraduallyAndKeepsManualZoom() {
        val window = HistoryWindow(1_800_000_000, 1_800_000_000 + 1096 * 86400L)
        val visible = HistoryWindow(window.until - 3600, window.until)
        fun plot(range: HistoryWindow, low: Double, high: Double, complete: Boolean) = HistoryPlot(range,
            samples = mapOf("t" to listOf(HistorySample(range.since, 19.0, 0), HistorySample(range.until, 21.0, 0))),
            statistics = mapOf("t" to HistoryStatistics(low, high, (low + high) / 2)),
            coverage = listOf(range), complete = complete, statisticsPartial = !complete)
        var state by mutableStateOf(HistoryController.State(sensor = "synthetic",
            overview = plot(window, -20.0, 100.0, true), visible = window))
        lateinit var chart: LineChart
        compose.setContent {
            RuuviTheme(darkTheme = true) {
                val units = remember { UnitsConverter(compose.activity, PreferencesRepository(Preferences(compose.activity))) }
                chart = remember { LineChart(compose.activity).also { applyChartStyle(compose.activity, it) } }
                val model = HistoryChartData(state, "t", state.groups("t").map { group -> group.map {
                    Entry(((it.timestamp - window.since) * 1000).toFloat(), it.value.toFloat(), it)
                } }, {}, { _, _ -> })
                ChartViewPrototype(chart, Modifier.fillMaxWidth().height(320.dp), model.groups.flatten().toMutableList(), units,
                    UnitType.TemperatureUnit.Celsius, false, false, true, null, window.since * 1000, window.until * 1000,
                    remember { mutableStateOf<Float?>(null) }, model)
            }
        }
        compose.waitForIdle()
        var originalX = 0f
        var originalTranslation = 0f
        compose.runOnIdle {
            chart.zoom(100f, 1f, 0f, 0f)
            originalX = chart.viewPortHandler.scaleX
            val values = FloatArray(9); chart.viewPortHandler.matrixTouch.getValues(values)
            originalTranslation = values[android.graphics.Matrix.MTRANS_X]
            state = state.copy(visible = visible, detail = plot(visible, 19.0, 21.0, false))
        }
        compose.waitForIdle()
        SystemClock.sleep(450)
        compose.runOnIdle {
            assertEquals(-21f, chart.axisLeft.axisMinimum, .001f)
            assertEquals(101f, chart.axisLeft.axisMaximum, .001f)
            state = state.copy(detail = plot(visible, 19.0, 21.0, true), moving = true)
        }
        compose.waitForIdle()
        SystemClock.sleep(450)
        compose.runOnIdle {
            assertEquals("No Y fitting during a gesture", -21f, chart.axisLeft.axisMinimum, .001f)
            state = state.copy(moving = false)
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals("No immediate rescale on release", -21f, chart.axisLeft.axisMinimum, .001f) }
        var intermediate = false
        compose.waitUntil(3000) {
            val min = chart.axisLeft.axisMinimum
            if (min > -20f && min < 17f) intermediate = true
            kotlin.math.abs(min - 18f) < .001f
        }
        compose.runOnIdle {
            assertTrue("Y limits must animate through intermediate values", intermediate)
            assertEquals(22f, chart.axisLeft.axisMaximum, .001f)
            assertEquals(originalX, chart.viewPortHandler.scaleX, .001f)
            val values = FloatArray(9); chart.viewPortHandler.matrixTouch.getValues(values)
            assertEquals(originalTranslation, values[android.graphics.Matrix.MTRANS_X], .001f)
            state = state.copy(detail = plot(visible, 19.1, 21.1, true))
        }
        compose.waitForIdle()
        SystemClock.sleep(450)
        compose.runOnIdle {
            assertEquals("Small changes must not cause Y wobble", 18f, chart.axisLeft.axisMinimum, .001f)
            chart.zoom(1f, 2f, 0f, 0f)
            state = state.copy(detail = plot(visible, -50.0, 120.0, true))
        }
        compose.waitForIdle()
        SystemClock.sleep(450)
        compose.runOnIdle {
            assertEquals("Explicit Y zoom must retain its value range", 18f, chart.axisLeft.axisMinimum, .001f)
            assertEquals(22f, chart.axisLeft.axisMaximum, .001f)
            assertEquals(2f, chart.viewPortHandler.scaleY, .001f)
        }
    }

    private fun swipe(chart: LineChart, vertical: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val position = IntArray(2)
        instrumentation.runOnMainSync { chart.getLocationOnScreen(position) }
        val down = SystemClock.uptimeMillis()
        for (i in 0..18) {
            val action = when(i) { 0 -> MotionEvent.ACTION_DOWN; 18 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val x = position[0] + chart.width * (if (vertical) .5f else .7f-i*.02f)
            val y = position[1] + chart.height * (if (vertical) .8f-i*.03f else .5f)
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0)
            event.source=InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.sendPointerSync(event); event.recycle(); SystemClock.sleep(20)
        }
        compose.waitForIdle()
    }
}

private class GestureTraceChart(context: android.content.Context) : LineChart(context) {
    val events = mutableListOf<String>()
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        events += "${event.actionMasked}:${event.x.toInt()},${event.y.toInt()}"
        return super.dispatchTouchEvent(event)
    }
}
