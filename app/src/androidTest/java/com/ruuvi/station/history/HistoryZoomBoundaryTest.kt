package com.ruuvi.station.history

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import com.github.mikephil.charting.listener.ChartTouchListener
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.ruuvi.station.app.preferences.Preferences
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.graph.*
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.UnitType
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Real Android chart, gestures, pagination and disk cache; no account or cloud services. */
class HistoryZoomBoundaryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun tenDaysMaximumZoomPanAndRepeatedZoomOutKeepFillAndUseCachedHistory() = journey(10, 60)

    @Test fun threeYearsMaximumZoomPanAndRepeatedZoomOutKeepFillAndUseCachedHistory() = journey(1096, 3600)

    private fun journey(days: Int, spacing: Long) {
        val maximumScale = days * 1440f
        val now = 1_900_000_000L
        val window = HistoryWindow(now - days * 86400L, now)
        val sensor = "FA:00:00:00:00:01"
        val directory = File(compose.activity.cacheDir, "ten-day-zoom-synthetic").apply { deleteRecursively(); mkdirs() }
        val requests = AtomicInteger()
        val downloads = AtomicInteger()
        val frames = java.util.concurrent.CopyOnWriteArrayList<Double>()
        val frameListener = android.view.Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            if (metrics.getMetric(android.view.FrameMetrics.FIRST_DRAW_FRAME) == 0L && frames.size < 4000)
                frames += metrics.getMetric(android.view.FrameMetrics.TOTAL_DURATION) / 1_000_000.0
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = HistoryController(scope, clock = { now * 1000 })
        val stream = HistoryStream(HistoryPageCache(directory), { query ->
            requests.incrementAndGet()
            val last = ((query.window.until - window.since) / spacing).coerceAtMost(days * 86400 / spacing)
            val rows = (last downTo maxOf(0, last - 1499)).map { index ->
                HistoryReading(window.since + index * spacing, "14", null)
            }.filter { it.timestamp in query.window }
            HistoryPage(sensor, rows)
        }, clock = { now * 1000 })
        val charts = mutableListOf<LineChart>()
        val models = mutableMapOf<LineChart, HistoryChartData>()
        compose.setContent {
            RuuviTheme(darkTheme = true) {
                val state by controller.state.collectAsState()
                val units = remember { UnitsConverter(compose.activity, PreferencesRepository(Preferences(compose.activity))) }
                val views = remember { List(3) { LineChart(compose.activity).also { applyChartStyle(compose.activity, it) } }.also { charts.addAll(it) } }
                LaunchedEffect(views) { synchronizeChartGestures(views.toSet()) { models[it] } }
                Column(Modifier.fillMaxSize().padding(top = 24.dp)) {
                    Row(Modifier.fillMaxWidth().height(36.dp)) {
                        HistorySyncControl(false, "", state.progress, {}, {}, Modifier.weight(1f))
                    }
                    for (chart in views) {
                        val model = HistoryChartData(state, "t", state.groups("t").map { group -> group.map {
                            Entry(((it.timestamp - window.since) * 1000).toFloat(), it.value.toFloat(), it)
                        } }, controller::interaction, { from, to -> controller.move(from / 1000, to / 1000) })
                        SideEffect { models[chart] = model }
                        ChartViewPrototype(chart, Modifier.fillMaxWidth().weight(1f), model.groups.flatten().toMutableList(), units,
                            UnitType.TemperatureUnit.Celsius, false, false, true, null, window.since * 1000, window.until * 1000,
                            remember { mutableStateOf<Float?>(null) }, model)
                    }
                }
            }
        }
        val progressJob = scope.launch { controller.state.collect { if (it.progress != null) downloads.incrementAndGet() } }
        try {
            compose.runOnIdle {
                controller.start(sensor, "ten-day-zoom", window) { range, refresh ->
                    stream.snapshots(HistoryRequest(sensor, range, listOf("t"), HistoryPageCache.hash("synthetic-zoom"), "v1"), refresh,
                        { _, _ -> HistoryLocalPage(emptyList(), null) }, { mapOf("t" to 20.0) })
                }
            }
            compose.waitUntil(30000) { controller.state.value.overview?.complete == true }
            compose.waitForIdle()
            val chart = charts.first()
            val overviewRequests = requests.get()
            val overviewDownloads = downloads.get()
            compose.runOnIdle { compose.activity.window.addOnFrameMetricsAvailableListener(frameListener,android.os.Handler(android.os.Looper.getMainLooper())) }
            assertEquals(days * 86400 / spacing + 1, controller.state.value.overview!!.readings)
            for (attempt in 0 until 30) {
                if (chart.viewPortHandler.scaleX >= maximumScale * .90f) break
                // Near the cap use small real pinch steps: the fork rejects an
                // oversized step entirely instead of clamping it to the limit.
                pinch(chart, if (chart.viewPortHandler.scaleX > maximumScale * .5f) .35f else .08f, .42f)
            }
            compose.waitUntil(10000) {
                val state = controller.state.value
                state.detail?.complete == true && state.detail.window == state.visible
            }
            compose.runOnIdle {
                // The shipped fork refuses pinch steps that overshoot its cap rather than
                // clamping them, so a real gesture stops just short of the exact matrix limit.
                assertTrue("Pinch scale=${chart.viewPortHandler.scaleX}, cap=$maximumScale, rangeMs=${chart.visibleXRange}",
                    chart.viewPortHandler.scaleX in (maximumScale * .90f)..maximumScale)
                assertTrue("Maximum pinch must show roughly one minute", chart.visibleXRange in 45000f..80000f)
                assertTrue("One or two real readings remain in the minute", controller.state.value.detail!!.readings in 0L..2L)
                assertContinuous(charts, controller)
                assertEquals(overviewRequests, requests.get())
                assertEquals(overviewDownloads, downloads.get())
            }
            // Also exercise the exact 60-second matrix boundary, beyond the fork's last
            // accepted pinch step, using the same gesture-end synchronization callback.
            compose.runOnIdle {
                controller.interaction(true)
                val values = FloatArray(9)
                chart.viewPortHandler.matrixTouch.getValues(values)
                val factor = maximumScale / values[Matrix.MSCALE_X]
                values[Matrix.MSCALE_X] = maximumScale
                values[Matrix.MTRANS_X] = (values[Matrix.MTRANS_X] - chart.viewPortHandler.contentWidth() / 2) * factor + chart.viewPortHandler.contentWidth() / 2
                chart.viewPortHandler.refresh(Matrix().apply { setValues(values) }, chart, true)
                chart.onChartGestureListener.onChartGestureEnd(null, ChartTouchListener.ChartGesture.X_ZOOM)
            }
            compose.waitUntil(10000) {
                val state = controller.state.value
                state.detail?.complete == true && state.detail.window == state.visible
            }
            compose.runOnIdle {
                assertEquals(maximumScale, chart.viewPortHandler.scaleX, 1f)
                assertTrue(chart.visibleXRange in 45000f..80000f)
                assertContinuous(charts, controller)
            }
            repeat(3) {
                val previous = controller.state.value.visible
                drag(chart)
                compose.waitUntil(10000) {
                    val state = controller.state.value
                    state.visible != previous && state.detail?.complete == true && state.detail.window == state.visible
                }
                compose.runOnIdle { assertContinuous(charts, controller) }
            }
            repeat(if (days > 10) 14 else 8) { pinch(chart, .42f, .04f) }
            compose.waitUntil(10000) { !controller.state.value.zoomed }
            repeat(3) { pinch(chart, .42f, .04f) }
            compose.runOnIdle {
                assertEquals(window, controller.state.value.visible)
                assertNull(controller.state.value.detail)
                assertNull(controller.state.value.progress)
                assertEquals("Cached gestures must not issue another cloud page", overviewRequests, requests.get())
                assertEquals("No false Downloading cycle on zoom-out", overviewDownloads, downloads.get())
                assertTrue(charts.all { it.viewPortHandler.scaleX == 1f })
            }
            val durations = frames.filter { it > 0 }.sorted()
            if (durations.isNotEmpty()) report("Synthetic $days-day frames=${durations.size} medianMs=${durations[durations.size/2]} p95Ms=${durations[((durations.size-1)*.95).toInt()]} maxMs=${durations.last()}")
            report("Synthetic $days-day history: maximum minute zoom, three pans and repeated full zoom-out; extra cloud pages=0")
        } finally {
            compose.runOnIdle { compose.activity.window.removeOnFrameMetricsAvailableListener(frameListener); controller.stop(true); progressJob.cancel(); scope.cancel() }
            directory.deleteRecursively()
        }
    }

    private fun report(message: String) {
        instrumentation.sendStatus(2, android.os.Bundle().apply { putString("stream", message + "\n") })
    }

    private fun assertContinuous(charts: List<LineChart>, controller: HistoryController) {
        assertEquals("Overview/detail boundary must not split a continuous line", 1, controller.state.value.groups("t").size)
        charts.forEach { chart ->
            assertEquals(1, chart.data.dataSetCount)
            val bitmap = Bitmap.createBitmap(chart.width, chart.height, Bitmap.Config.ARGB_8888)
            chart.draw(Canvas(bitmap))
            // A flat 20-degree fixture fills the lower half. Sample well inside the plot,
            // away from its grid/labels, to detect a vanished fill on either side of the reading.
            val rect = chart.viewPortHandler.contentRect
            val y = (rect.top + rect.height() * .73f).toInt()
            val empty = Bitmap.createBitmap(chart.width, chart.height, Bitmap.Config.ARGB_8888)
            chart.data.dataSets.forEach { it.isVisible = false }
            try { chart.draw(Canvas(empty)) } finally { chart.data.dataSets.forEach { it.isVisible = true } }
            for (fraction in listOf(.27f, .73f)) {
                val x = (rect.left + rect.width() * fraction).toInt()
                assertNotEquals("Fill must remain visible on both sides of the detailed reading", empty.getPixel(x, y), bitmap.getPixel(x, y))
            }
            bitmap.recycle(); empty.recycle()
        }
    }

    private fun pinch(chart: LineChart, start: Float, end: Float) {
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
            instrumentation.sendPointerSync(event); event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, start, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), start, 2)
        repeat(12) { send(MotionEvent.ACTION_MOVE, start + (end - start) * (it + 1) / 12, 2); SystemClock.sleep(16) }
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), end, 2)
        send(MotionEvent.ACTION_UP, end, 1)
        compose.waitForIdle()
    }

    private fun drag(chart: LineChart) {
        val position = IntArray(2)
        instrumentation.runOnMainSync { chart.getLocationOnScreen(position) }
        val down = SystemClock.uptimeMillis()
        for (step in 0..14) {
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 14 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                position[0] + chart.width * (.65f - step * .025f), position[1] + chart.height * .5f, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.sendPointerSync(event); event.recycle(); SystemClock.sleep(16)
        }
        compose.waitForIdle()
    }
}
