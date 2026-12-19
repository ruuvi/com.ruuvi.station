package com.ruuvi.station.tagdetails.ui

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.bluetooth.domain.BluetoothGattInteractor
import com.ruuvi.station.bluetooth.model.GattSyncStatus
import com.ruuvi.station.bluetooth.model.SyncProgress
import com.ruuvi.station.database.domain.AlarmRepository
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.export.CsvExporter
import com.ruuvi.station.export.HistoryRecordExporter
import com.ruuvi.station.export.XlsxExporter
import com.ruuvi.station.graph.model.ChartContainer
import com.ruuvi.station.history.HistoryFailure
import com.ruuvi.station.history.HistoryPlot
import com.ruuvi.station.history.HistoryProgress
import com.ruuvi.station.history.HistorySample
import com.ruuvi.station.history.HistoryStatistics
import com.ruuvi.station.history.HistoryWindow
import com.ruuvi.station.history.ProgressiveHistoryRepository
import com.ruuvi.station.network.domain.NetworkDataSyncInteractor
import com.ruuvi.station.nfc.domain.NfcResultInteractor
import com.ruuvi.station.settings.domain.AppSettingsInteractor
import com.ruuvi.station.tag.domain.TagInteractor
import com.ruuvi.station.tag.domain.ruuviTagPreview
import com.ruuvi.station.tagdetails.domain.TagDetailsInteractor
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.UnitType.TemperatureUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The cloud graph's polling loop with a real main thread and real time: its page
 * producers and allowance checks hop between the main and IO dispatchers. */
@OptIn(ExperimentalCoroutinesApi::class)
class SensorCardHistoryViewModelTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val sensor = ruuviTagPreview.copy(id = "FA:00:00:00:00:01", networkSensor = true,
        displayOrder = listOf(TemperatureUnit.Celsius))
    private val metric = TemperatureUnit.Celsius.javaClass.name
    private val now = 1_800_000_000L
    private val access = ProgressiveHistoryRepository.Access(sensor.id, "synthetic-scope", "https://synthetic.invalid/", 90, 0.0, 0.0, 0.0)
    private val appSettings = mock<AppSettingsInteractor>()
    private val gattInteractor = mock<BluetoothGattInteractor>()
    private val repository = mock<ProgressiveHistoryRepository>()
    private val exporter = mock<HistoryRecordExporter>()
    private val details = mock<TagDetailsInteractor>()
    private val localHistory = mock<SensorHistoryRepository>()
    private val gatt = MutableStateFlow<GattSyncStatus?>(null)
    private val viewModels = mutableListOf<SensorCardViewModel>()
    private val requests = AtomicInteger()
    private val windows = CopyOnWriteArrayList<HistoryWindow>()
    @Volatile private var page: (Int, HistoryWindow) -> Flow<HistoryProgress> = { _, window -> flow { emit(complete(window)) } }

    private fun complete(window: HistoryWindow) = HistoryProgress(HistoryPlot(window,
        samples = mapOf(metric to listOf(HistorySample(window.until - 10, 20.0, 0))),
        statistics = mapOf(metric to HistoryStatistics(20.0, 20.0, 20.0)),
        coverage = listOf(window), complete = true, readings = 1), 1f, 1, 0)

    private suspend fun await(condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(20) }

    @Before fun setUp() {
        Dispatchers.setMain(main)
        runBlocking {
            whenever(repository.access(any(), any(), any())).thenReturn(access)
            whenever(repository.exportWindow(any(), any(), any())) doAnswer { it.getArgument(1) }
        }
        whenever(repository.enabled()).thenReturn(true)
        whenever(repository.presets()).thenReturn(true)
        whenever(repository.hasServerTime()).thenReturn(true)
        whenever(repository.nowMillis()).thenReturn(now * 1000)
        whenever(repository.snapshots(any(), any(), any(), any(), anyOrNull(), any(), any())) doAnswer {
            val window = it.getArgument<HistoryWindow>(1)
            windows += window
            page(requests.incrementAndGet(), window)
        }
        whenever(gattInteractor.getSyncStatusFlow(sensor.id)).thenReturn(gatt)
    }

    @After fun tearDown() {
        viewModels.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
        main.close()
    }

    private fun viewModel(savedHours: Int = 24): SensorCardViewModel {
        whenever(appSettings.getGraphViewPeriod()).thenReturn(savedHours)
        whenever(details.getTagById(sensor.id)).thenReturn(sensor)
        val sync = mock<NetworkDataSyncInteractor>()
        whenever(sync.syncInProgressFlow).thenReturn(MutableStateFlow(false))
        whenever(sync.historySyncSensorIds).thenReturn(MutableStateFlow(emptySet()))
        val tags = mock<TagInteractor>()
        whenever(tags.getCachedTags()).thenReturn(emptyList())
        val alarms = mock<AlarmRepository>()
        whenever(alarms.getActiveAlarms(any())).thenReturn(emptyList())
        return SensorCardViewModel(SensorCardViewModelArguments(sensor.id), tags, details, sync, appSettings,
            mock<PreferencesRepository>(), gattInteractor, localHistory, mock<CsvExporter>(),
            mock<XlsxExporter>(), mock<NfcResultInteractor>(), alarms, mock<UnitsConverter>(), repository, exporter)
            .also(viewModels::add)
    }

    @Test fun `refused page checks the allowance at once, empties the graph and retries slowly`() = runBlocking {
        page = { request, window -> flow { if (request == 1) emit(complete(window)) else throw HistoryFailure.Http(403) } }
        val viewModel = viewModel()
        val observer = launch(main) { viewModel.observeLongerHistory(sensor.id) }
        await { (viewModel.historyAllowances.value[sensor.id] ?: 0) > 0 && viewModel.historyState.value.overview?.complete == true }
        val charts = CopyOnWriteArrayList<List<ChartContainer>>()
        val collector = launch(main) { viewModel.historyUpdater(sensor.id).collect { charts += it.toList() } }
        await { charts.any { drawn -> drawn.any { !it.data.isNullOrEmpty() } } }
        val drawn = charts.size
        withContext(main) { viewModel.retryLongerHistory() }
        // The readings leave the screen with the right to see them; the chart frames stay.
        await { charts.drop(drawn).any { frames -> frames.isNotEmpty() &&
            frames.all { it.data.isNullOrEmpty() && it.history?.state?.lostAccess == true } } }
        verifyBlocking(repository, timeout(5000)) { access(sensor.id, false, true) }
        delay(2500)
        // First load, the refused retry and one reopening after the fresh allowance: not one a second.
        assertEquals(3, requests.get())
        verifyBlocking(repository, times(1)) { access(sensor.id, false, true) }
        assertTrue(charts.last().all { it.data.isNullOrEmpty() })
        observer.cancelAndJoin(); collector.cancelAndJoin()
    }

    @Test fun `refused first check after a swipe deletes that sensor's archive, never the previous sensor's`() = runBlocking {
        val other = sensor.copy(id = "FA:00:00:00:00:02")
        whenever(details.getTagById(other.id)).thenReturn(other)
        whenever(gattInteractor.getSyncStatusFlow(other.id)).thenReturn(MutableStateFlow(null))
        whenever(repository.access(eq(other.id), any(), any())) doAnswer { throw HistoryFailure.Access() }
        val viewModel = viewModel()
        val first = launch(main) { viewModel.observeLongerHistory(sensor.id) }
        await { viewModel.historyState.value.overview?.complete == true }
        first.cancelAndJoin()
        val second = launch(main) { viewModel.observeLongerHistory(other.id) }
        verifyBlocking(repository, timeout(5000)) { remove(other.id) }
        verifyBlocking(repository, never()) { remove(any<ProgressiveHistoryRepository.Access>()) }
        second.cancelAndJoin()
    }

    @Test fun `local readings are drawn only for a sensor whose own plan is confirmed to have no cloud history`() = runBlocking {
        val free = sensor.copy(id = "FA:00:00:00:00:02")
        whenever(details.getTagById(free.id)).thenReturn(free)
        whenever(gattInteractor.getSyncStatusFlow(free.id)).thenReturn(MutableStateFlow(null))
        val stored = listOf(TagSensorReading(createdAt = Date(now * 1000 - 60_000), temperature = 1.0))
        whenever(details.getTagReadings(any())).thenReturn(stored)
        val answered = CompletableDeferred<Unit>()
        whenever(repository.access(eq(sensor.id), any(), any())) doSuspendableAnswer { answered.await(); access }
        whenever(repository.access(eq(free.id), any(), any())).thenReturn(access.copy(sensor = free.id, days = 0))
        val viewModel = viewModel()
        val charts = CopyOnWriteArrayList<List<ChartContainer>>()
        val collector = launch(main) { viewModel.historyUpdater(sensor.id).collect { charts += it.toList() } }
        val observer = launch(main) { viewModel.observeLongerHistory(sensor.id) }
        delay(800)
        // The plan has not answered: neither the stored readings nor an empty graph, still loading.
        assertTrue(charts.isEmpty()); assertTrue(viewModel.historyAllowances.value.isEmpty())
        answered.complete(Unit)
        await { charts.any { drawn -> drawn.any { !it.data.isNullOrEmpty() } } }
        assertTrue(charts.flatten().all { it.history != null })
        assertFalse(com.ruuvi.station.graph.isEmptyHistoryWindow(charts.last()))
        observer.cancelAndJoin(); collector.cancelAndJoin()
        // Swiped to a sensor without cloud history: its answer is not the previous sensor's.
        val next = CopyOnWriteArrayList<List<ChartContainer>>()
        val nextCollector = launch(main) { viewModel.historyUpdater(free.id).collect { next += it.toList() } }
        val nextObserver = launch(main) { viewModel.observeLongerHistory(free.id) }
        await { next.any { drawn -> drawn.any { !it.data.isNullOrEmpty() } } }
        assertTrue(next.flatten().all { it.history == null })
        assertEquals(mapOf(sensor.id to 90, free.id to 0), viewModel.historyAllowances.value)
        nextObserver.cancelAndJoin(); nextCollector.cancelAndJoin()
    }

    @Test fun `revoked access clears the graph even when archive cleanup fails`() = runBlocking {
        val refused = AtomicBoolean()
        whenever(repository.access(any(), any(), any())) doAnswer { if (refused.get()) throw HistoryFailure.Access() else access }
        whenever(repository.remove(any<ProgressiveHistoryRepository.Access>())) doAnswer { throw java.io.IOException("Synthetic storage failure") }
        val viewModel = viewModel()
        val observer = launch(main) { viewModel.observeLongerHistory(sensor.id) }
        await { viewModel.historyState.value.overview?.complete == true }
        refused.set(true)
        await { viewModel.historySetupError.value == sensor.id && viewModel.historyState.value.overview == null }
        assertTrue(viewModel.historyAllowances.value.isEmpty())
        assertTrue(observer.isActive)
        observer.cancelAndJoin()
    }

    @Test fun `a refused allowance empties the graph instead of drawing stored readings`() = runBlocking {
        whenever(details.getTagReadings(any())).thenReturn(listOf(TagSensorReading(createdAt = Date(now * 1000 - 60_000), temperature = 1.0)))
        val refused = AtomicBoolean()
        whenever(repository.access(any(), any(), any())) doAnswer { if (refused.get()) throw HistoryFailure.Access() else access }
        val viewModel = viewModel()
        val charts = CopyOnWriteArrayList<List<ChartContainer>>()
        val collector = launch(main) { viewModel.historyUpdater(sensor.id).collect { charts += it.toList() } }
        val observer = launch(main) { viewModel.observeLongerHistory(sensor.id) }
        await { charts.any { drawn -> drawn.any { !it.data.isNullOrEmpty() } } }
        refused.set(true)
        await { viewModel.historySetupError.value == sensor.id && charts.last().isNotEmpty() && charts.last().all { it.data.isNullOrEmpty() } }
        assertTrue(viewModel.historyAllowances.value.isEmpty())
        delay(800) // Long enough for the local graph's first emission.
        assertTrue(charts.last().isNotEmpty() && charts.last().all { it.data.isNullOrEmpty() }); assertTrue(charts.flatten().all { it.history != null })
        assertFalse(com.ruuvi.station.graph.isEmptyHistoryWindow(charts.last()))
        observer.cancelAndJoin(); collector.cancelAndJoin()
    }

    @Test fun `clear without an allowance deletes saved pages by sensor and waits for the local delete`() = runBlocking {
        val viewModel = viewModel()
        val cleared = launch(main) { viewModel.getChartCleared(sensor.id).collect { } }
        withContext(main) { viewModel.removeTagData(sensor.id) }
        verifyBlocking(repository, timeout(5000)) { remove(sensor.id) }
        verify(localHistory, timeout(5000)).deleteForSensor(sensor.id)
        verify(localHistory, never()).removeForSensor(any())
        cleared.cancelAndJoin()
    }

    @Test fun `shorter plan limits the requested window without replacing the saved duration`() = runBlocking {
        val viewModel = viewModel(savedHours = 26304)
        val observer = launch(main) { viewModel.observeLongerHistory(sensor.id) }
        await { windows.isNotEmpty() }
        assertEquals(90 * 86400L, windows.first().until - windows.first().since)
        delay(1200) // A further polling round.
        verify(appSettings, never()).setGraphViewPeriod(any())
        assertEquals(26304, viewModel.chartViewPeriod.value.value)
        observer.cancelAndJoin()
    }

    @Test fun `clear waits for a cancelled export and refuses new exports until history is deleted`() = runBlocking {
        val started = CompletableDeferred<Unit>(); val removing = CompletableDeferred<Unit>()
        val exportFinished = AtomicBoolean(); val removedAfterExport = AtomicBoolean()
        whenever(exporter.export(any(), any(), any())) doSuspendableAnswer {
            started.complete(Unit)
            try { awaitCancellation() } finally { withContext(NonCancellable) { delay(300); exportFinished.set(true) } }
        }
        whenever(repository.remove(any<ProgressiveHistoryRepository.Access>())) doSuspendableAnswer {
            removedAfterExport.set(exportFinished.get()); removing.complete(Unit); delay(400)
        }
        val viewModel = viewModel()
        val observer = launch(main) { viewModel.observeLongerHistory(sensor.id) }
        await { viewModel.historyState.value.overview?.complete == true }
        val export = launch(main) { viewModel.exportToCsv(sensor.id) }
        started.await()
        withContext(main) { viewModel.removeTagData(sensor.id) }
        removing.await()
        assertTrue("The archive was deleted while the export could still save a page", removedAfterExport.get())
        assertNull(withContext(main) { viewModel.exportToXlsx(sensor.id) })
        verifyBlocking(exporter, times(1)) { export(any(), any(), any()) }
        export.join(); observer.cancelAndJoin()
    }

    @Test fun `rolling export is anchored to server time and a selected range is exported as chosen`() = runBlocking {
        val day = 86400L
        whenever(repository.exportWindow(any(), any(), any())) doAnswer {
            it.getArgument<HistoryWindow>(1).let { drawn -> if (it.getArgument<Boolean>(2)) HistoryWindow(drawn.since + day, drawn.until + day) else drawn }
        }
        whenever(exporter.export(any(), any(), any())).thenReturn(mock<Uri>())
        val viewModel = viewModel()
        val observer = launch(main) { viewModel.observeLongerHistory(sensor.id) }
        await { viewModel.historyState.value.overview?.complete == true }
        val drawn = viewModel.historyState.value.timeline!!
        withContext(main) { viewModel.exportToCsv(sensor.id) }
        verifyBlocking(exporter) { export(access, HistoryWindow(drawn.since + day, drawn.until + day), false) }
        val chosen = HistoryWindow(now - 5 * day, now - 4 * day)
        withContext(main) { viewModel.selectCustomHistory(chosen) }
        await { viewModel.historyState.value.let { it.timeline == chosen && it.overview?.complete == true } }
        withContext(main) { viewModel.exportToXlsx(sensor.id) }
        verifyBlocking(exporter) { export(access, chosen, true) }
        verifyBlocking(repository, times(2)) { exportWindow(any(), any(), any()) }
        observer.cancelAndJoin()
    }

    @Test fun `finished bluetooth download redraws the graph and ends the empty graph left by clear`() = runBlocking {
        val viewModel = viewModel()
        val observer = launch(main) { viewModel.observeLongerHistory(sensor.id) }
        await { viewModel.historyState.value.overview?.complete == true }
        assertEquals(1, requests.get())
        gatt.value = GattSyncStatus(sensor.id, SyncProgress.SAVING_DATA)
        delay(500)
        gatt.value = GattSyncStatus(sensor.id, SyncProgress.DONE)
        await { requests.get() == 2 }
        withContext(main) { viewModel.removeTagData(sensor.id) }
        verifyBlocking(repository, timeout(5000)) { remove(eq(access)) }
        await { viewModel.historyState.value.groups(metric).isEmpty() }
        delay(1500) // Polling alone leaves the cleared graph empty.
        assertEquals(2, requests.get())
        assertTrue(viewModel.historyState.value.groups(metric).isEmpty())
        gatt.value = GattSyncStatus(sensor.id, SyncProgress.CONNECTING, sessionId = 2)
        delay(500) // Long enough for the collector to see the new session start.
        gatt.value = GattSyncStatus(sensor.id, SyncProgress.DONE, sessionId = 2)
        await { requests.get() == 3 && viewModel.historyState.value.groups(metric).isNotEmpty() }
        observer.cancelAndJoin()
    }
}
