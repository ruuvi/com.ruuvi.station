package com.ruuvi.station.tagdetails.ui

import androidx.lifecycle.viewModelScope
import com.ruuvi.station.app.preferences.GlobalSettings
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.bluetooth.domain.BluetoothGattInteractor
import com.ruuvi.station.bluetooth.model.GattSyncStatus
import com.ruuvi.station.bluetooth.model.SyncProgress
import com.ruuvi.station.database.domain.AlarmRepository
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.export.CsvExporter
import com.ruuvi.station.export.XlsxExporter
import com.ruuvi.station.network.domain.NetworkDataSyncInteractor
import com.ruuvi.station.nfc.domain.NfcResultInteractor
import com.ruuvi.station.settings.domain.AppSettingsInteractor
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tag.domain.TagInteractor
import com.ruuvi.station.tag.domain.ruuviTagPreview
import com.ruuvi.station.tag.domain.sensorMeasurementsPreview
import com.ruuvi.station.tagdetails.domain.TagDetailsInteractor
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.units.model.UnitType.TemperatureUnit
import com.ruuvi.station.vico.model.SegmentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class SensorCardViewModelTest {
    private val mainDispatcher = StandardTestDispatcher()
    private val createdViewModels = mutableListOf<SensorCardViewModel>()
    private val tagInteractor = mock<TagInteractor>()
    private val tagDetailsInteractor = mock<TagDetailsInteractor>()
    private val networkDataSyncInteractor = mock<NetworkDataSyncInteractor>()
    private val appSettingsInteractor = mock<AppSettingsInteractor>()
    private val preferencesRepository = mock<PreferencesRepository>()
    private val gattInteractor = mock<BluetoothGattInteractor>()
    private val unitsConverter = mock<UnitsConverter>()
    private val syncStatus = MutableStateFlow<GattSyncStatus?>(null)
    private val successfulSyncs = MutableStateFlow(0L)
    private var lastAutomaticGattSyncAttempt = 0L
    private val viewModel by lazy { createViewModel() }

    private fun createViewModel(sensorId: String? = null) =
        SensorCardViewModel(
            arguments = SensorCardViewModelArguments(sensorId),
            tagInteractor = tagInteractor,
            tagDetailsInteractor = tagDetailsInteractor,
            networkDataSyncInteractor = networkDataSyncInteractor,
            appSettingsInteractor = appSettingsInteractor,
            preferencesRepository = preferencesRepository,
            gattInteractor = gattInteractor,
            sensorHistoryRepository = mock<SensorHistoryRepository>(),
            csvExporter = mock<CsvExporter>(),
            xlsxExporter = mock<XlsxExporter>(),
            nfcResultInteractor = mock<NfcResultInteractor>(),
            alarmRepository = mock<AlarmRepository>(),
            unitsConverter = unitsConverter,
        ).also(createdViewModels::add)

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val automaticAttempt = argumentCaptor<Long>()

        lastAutomaticGattSyncAttempt = 0L
        whenever(networkDataSyncInteractor.syncInProgressFlow).thenReturn(MutableStateFlow(false))
        whenever { networkDataSyncInteractor.syncSensorHistory(any()) }.thenReturn(false)
        whenever(networkDataSyncInteractor.successfulSyncCount).thenReturn(successfulSyncs)
        whenever(networkDataSyncInteractor.historySyncSensorIds).thenReturn(MutableStateFlow(emptySet()))
        whenever(tagInteractor.getCachedTags()).thenReturn(emptyList())
        whenever(gattInteractor.syncStatusFlow).thenReturn(syncStatus)
        whenever(gattInteractor.getSyncStatusFlow(AIR_SENSOR.id)).thenReturn(syncStatus)
        whenever(gattInteractor.readLogs(any(), any(), any())).thenReturn(true)
        whenever(preferencesRepository.getLastAutomaticGattSyncAttempt(any())) doAnswer {
            lastAutomaticGattSyncAttempt
        }
        whenever(preferencesRepository.setLastAutomaticGattSyncAttempt(any(), automaticAttempt.capture())) doAnswer {
            lastAutomaticGattSyncAttempt = automaticAttempt.lastValue
        }
        whenever(preferencesRepository.clearLastAutomaticGattSyncAttempt(any())) doAnswer {
            lastAutomaticGattSyncAttempt = 0L
        }
        whenever(tagDetailsInteractor.getTagById(AIR_SENSOR.id)).thenReturn(AIR_SENSOR)
    }

    @After
    fun tearDown() {
        createdViewModels.forEach { it.viewModelScope.cancel() }
        mainDispatcher.scheduler.runCurrent()
        Dispatchers.resetMain()
    }

    @Test
    fun `opening a sensor reuses the snapshot without loading any sensors`() {
        for (sensorCount in listOf(4, 8, 12)) {
            val sensors = List(sensorCount) { index ->
                ruuviTagPreview.copy(id = "sensor-$index")
            }
            whenever(tagInteractor.getCachedTags()).thenReturn(sensors)
            val selectedId = sensors.last().id

            val model = createViewModel(selectedId)

            assertEquals(sensors, model.sensorsFlow.value)
            assertEquals(selectedId, model.selectedSensor.value)
            verify(tagInteractor, never()).getTags()
        }
    }

    @Test
    fun `cold opening preserves the requested sensor without synchronous loading`() {
        val model = createViewModel(AIR_SENSOR.id)

        assertTrue(model.sensorsFlow.value.isEmpty())
        assertEquals(AIR_SENSOR.id, model.selectedSensor.value)
        verify(tagInteractor, never()).getTags()
    }

    @Test
    fun `opening without a sensor id waits for the fresh list before selecting a page`() {
        whenever(tagInteractor.getCachedTags()).thenReturn(listOf(AIR_SENSOR))

        val model = createViewModel()

        assertTrue(model.sensorsFlow.value.isEmpty())
        assertNull(model.selectedSensor.value)
        verify(tagInteractor, never()).getTags()
    }

    @Test
    fun `snapshot without the requested sensor waits for fresh data`() = runTest {
        whenever(tagInteractor.getCachedTags()).thenReturn(listOf(
            ruuviTagPreview.copy(id = "another-sensor"),
        ))
        whenever(tagInteractor.getTags()).thenReturn(listOf(AIR_SENSOR))

        val model = createViewModel(AIR_SENSOR.id)

        assertTrue(model.sensorsFlow.value.isEmpty())
        assertEquals(AIR_SENSOR.id, model.selectedSensor.value)
        verify(tagInteractor, never()).getTags()
        assertEquals(listOf(AIR_SENSOR), model.sensorsFlow.first { it.isNotEmpty() })
        assertEquals(AIR_SENSOR.id, model.selectedSensor.value)
    }

    @Test
    fun `cached sensors are refreshed off the calling thread`() = runTest {
        val callingThread = Thread.currentThread()
        val cachedSensors = listOf(AIR_SENSOR)
        val refreshedSensors = listOf(AIR_SENSOR.copy(displayName = "Updated sensor"))
        whenever(tagInteractor.getCachedTags()).thenReturn(cachedSensors)
        whenever(tagInteractor.getTags()) doAnswer {
            assertFalse(Thread.currentThread() == callingThread)
            refreshedSensors
        }

        val model = createViewModel(AIR_SENSOR.id)

        assertEquals(cachedSensors, model.sensorsFlow.value)
        verify(tagInteractor, never()).getTags()
        assertEquals(refreshedSensors, model.sensorsFlow.first { it != cachedSensors })
        verify(tagInteractor, times(1)).getTags()
    }

    @Test
    fun `recreated collection retains a newly added selected sensor before the next refresh`() = runTest {
        val cachedSensors = listOf(
            ruuviTagPreview.copy(id = "sensor-a"),
            ruuviTagPreview.copy(id = "sensor-b"),
        )
        val addedSensor = ruuviTagPreview.copy(id = "sensor-c")
        val refreshedSensors = listOf(addedSensor) + cachedSensors
        val nextRefreshedSensors = listOf(
            addedSensor.copy(displayName = "Updated sensor"),
        ) + cachedSensors
        val nextRefreshStarted = CountDownLatch(1)
        val allowNextRefresh = CountDownLatch(1)
        whenever(tagInteractor.getCachedTags()).thenReturn(cachedSensors)
        whenever(tagInteractor.getTags()).thenReturn(refreshedSensors).thenAnswer {
            nextRefreshStarted.countDown()
            check(allowNextRefresh.await(5, TimeUnit.SECONDS)) {
                "Timed out waiting to release the next sensor refresh"
            }
            nextRefreshedSensors
        }
        val model = createViewModel(cachedSensors.first().id)

        try {
            val collection = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                model.sensorsFlow.collect()
            }
            assertEquals(refreshedSensors, model.sensorsFlow.first { it == refreshedSensors })
            model.saveSelected(addedSensor.id)

            collection.cancelAndJoin()
            advanceTimeBy(1000)
            runCurrent()

            val recreatedSensorLists = mutableListOf<List<RuuviTag>>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                model.sensorsFlow.collect { recreatedSensorLists.add(it) }
            }
            runCurrent()
            assertTrue(
                "The next refresh should be pending while the recreated collector reads state",
                withContext(Dispatchers.IO) {
                    nextRefreshStarted.await(5, TimeUnit.SECONDS)
                },
            )

            assertEquals(refreshedSensors, recreatedSensorLists.first())
            assertEquals(addedSensor.id, recreatedSensorLists.first()[0].id)
            assertEquals(addedSensor.id, model.selectedSensor.value)
            verify(tagInteractor, times(1)).getCachedTags()

            allowNextRefresh.countDown()
            assertEquals(nextRefreshedSensors, model.sensorsFlow.first { it == nextRefreshedSensors })
            assertEquals(addedSensor.id, model.selectedSensor.value)
        } finally {
            allowNextRefresh.countDown()
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `selected Air sensor starts GATT history sync when no recent sync or attempt`() {
        val attemptTime = argumentCaptor<Long>()

        viewModel.autoSyncGattHistory(AIR_SENSOR, selected = true)

        verify(gattInteractor).readLogs(AIR_SENSOR.id, OLD_LAST_SYNC, manualSync = false)
        verify(preferencesRepository).setLastAutomaticGattSyncAttempt(
            eq(AIR_SENSOR.id),
            attemptTime.capture()
            )
        assertTrue(attemptTime.lastValue <= System.currentTimeMillis())
    }

    @Test
    fun `selected Air sensor skips GATT history sync if attempted within 5 minutes`() {
        viewModel.autoSyncGattHistory(AIR_SENSOR, selected = true)
        viewModel.autoSyncGattHistory(AIR_SENSOR, selected = true)

        verify(gattInteractor, times(1)).readLogs(eq(AIR_SENSOR.id), any(), manualSync = eq(false))
    }

    @Test
    fun `selected Air sensor skips GATT history sync if persisted attempt is within cooldown`() {
        lastAutomaticGattSyncAttempt = System.currentTimeMillis() - 4 * 60 * 1000L

        viewModel.autoSyncGattHistory(AIR_SENSOR, selected = true)

        verify(gattInteractor, never()).readLogs(eq(AIR_SENSOR.id), anyOrNull(), anyOrNull())
    }

    @Test
    fun `selected Air sensor starts GATT history sync after persisted attempt cooldown expires`() {
        lastAutomaticGattSyncAttempt = System.currentTimeMillis() - 6 * 60 * 1000L

        viewModel.autoSyncGattHistory(AIR_SENSOR, selected = true)

        verify(gattInteractor, times(1)).readLogs(eq(AIR_SENSOR.id), any(), manualSync = eq(false))
    }

    @Test
    fun `rejected automatic GATT sync does not persist an attempt`() {
        whenever(gattInteractor.readLogs(eq(AIR_SENSOR.id), any(), manualSync = eq(false))).thenReturn(false)

        viewModel.autoSyncGattHistory(AIR_SENSOR, selected = true)

        verify(preferencesRepository, never()).setLastAutomaticGattSyncAttempt(eq(AIR_SENSOR.id), anyOrNull())
    }

    @Test
    fun `selected Air sensor skips GATT history sync if synced within 5 minutes`() {
        val recentSync = Date(System.currentTimeMillis() - 1 * 60 * 1000L)
        val recentSyncSensor = AIR_SENSOR.copy(lastSync = recentSync)

        viewModel.autoSyncGattHistory(recentSyncSensor, selected = true)

        verify(gattInteractor, never()).readLogs(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `selected Air sensor skips GATT history sync if already downloading`() {
        whenever(gattInteractor.isSyncInProgress(AIR_SENSOR.id)).thenReturn(true)

        viewModel.autoSyncGattHistory(AIR_SENSOR, selected = true)

        verify(gattInteractor, never()).readLogs(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `GATT sync progress for another sensor does not hide this sensor active download`() {
        syncStatus.value = GattSyncStatus("other-sensor", SyncProgress.READING_DATA)
        whenever(gattInteractor.isSyncInProgress(AIR_SENSOR.id)).thenReturn(true)

        assertTrue(viewModel.isGattSyncInProgress(AIR_SENSOR.id))
    }

    @Test
    fun `unselected Air sensor does not start GATT history sync`() {
        viewModel.autoSyncGattHistory(AIR_SENSOR, selected = false)

        verify(gattInteractor, never()).readLogs(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `selected non-Air sensor does not start GATT history sync`() {
        viewModel.autoSyncGattHistory(ruuviTagPreview, selected = true)

        verify(gattInteractor, never()).readLogs(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `selected cloud Air sensor does not start GATT history sync`() {
        viewModel.autoSyncGattHistory(CLOUD_AIR_SENSOR, selected = true)

        verify(gattInteractor, never()).readLogs(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `manual GATT sync starts from the sensor last sync time`() {
        viewModel.syncGatt(AIR_SENSOR.id)

        verify(gattInteractor).readLogs(AIR_SENSOR.id, OLD_LAST_SYNC, manualSync = true)
        verify(preferencesRepository, never()).setLastAutomaticGattSyncAttempt(eq(AIR_SENSOR.id), anyOrNull())
    }

    @Test
    fun `manual GATT sync skips an active download`() {
        whenever(gattInteractor.isSyncInProgress(AIR_SENSOR.id)).thenReturn(true)

        viewModel.syncGatt(AIR_SENSOR.id)

        verify(gattInteractor, never()).readLogs(eq(AIR_SENSOR.id), anyOrNull(), anyOrNull())
    }

    @Test
    fun `GATT sync limits old sensor history to configured history length`() {
        val oldSensor = AIR_SENSOR.copy(id = "11:22:33:44:55:66", lastSync = Date(0))
        val syncFrom = argumentCaptor<Date>()
        whenever(tagDetailsInteractor.getTagById(oldSensor.id)).thenReturn(oldSensor)
        val earliestAllowed = System.currentTimeMillis() -
            1000L * 60 * 60 * 24 * GlobalSettings.historyLengthDays

        viewModel.syncGatt(oldSensor.id)

        verify(gattInteractor).readLogs(eq(oldSensor.id), syncFrom.capture(), manualSync = eq(true))
        assertTrue(syncFrom.lastValue.time >= earliestAllowed)
        assertTrue(syncFrom.lastValue.time <= System.currentTimeMillis())
    }

    @Test
    fun `GATT sync does not start when sensor is unavailable`() {
        whenever(tagDetailsInteractor.getTagById("missing-sensor")).thenReturn(null)

        viewModel.syncGatt("missing-sensor")

        verify(gattInteractor, never()).readLogs(eq("missing-sensor"), anyOrNull(), anyOrNull())
    }

    @Test
    fun `automatic GATT failure is marked as non-manual`() = runBlocking<Unit> {
        viewModel.autoSyncGattHistory(AIR_SENSOR, selected = true)
        syncStatus.value = GattSyncStatus(AIR_SENSOR.id, SyncProgress.ERROR)

        val event = viewModel.getGattEvents(AIR_SENSOR.id).first()

        assertFalse(event.manualSync)
    }

    @Test
    fun `manual GATT failure is marked as manual`() = runBlocking<Unit> {
        viewModel.syncGatt(AIR_SENSOR.id)
        syncStatus.value = GattSyncStatus(
            AIR_SENSOR.id,
            SyncProgress.NOT_FOUND,
            manualSync = true,
        )

        val event = viewModel.getGattEvents(AIR_SENSOR.id).first()

        assertTrue(event.manualSync)
        assertEquals(SyncProgress.NOT_FOUND, event.syncProgress)
    }

    @Test
    fun `GATT events use each session manual type`() = runBlocking<Unit> {
        syncStatus.value = GattSyncStatus(
            AIR_SENSOR.id,
            SyncProgress.ERROR,
            manualSync = true,
        )
        assertTrue(viewModel.getGattEvents(AIR_SENSOR.id).first().manualSync)

        syncStatus.value = GattSyncStatus(
            AIR_SENSOR.id,
            SyncProgress.ERROR,
            manualSync = false,
        )
        assertFalse(viewModel.getGattEvents(AIR_SENSOR.id).first().manualSync)
    }

    @Test
    fun `manual GATT events preserve progress for every sync state`() = runBlocking<Unit> {
        viewModel.syncGatt(AIR_SENSOR.id)

        SyncProgress.entries.forEach { progress ->
            syncStatus.value = GattSyncStatus(
                sensorId = AIR_SENSOR.id,
                syncProgress = progress,
                syncedDataPoints = if (progress == SyncProgress.READING_DATA) 10 else 0,
                readDataSize = if (progress == SyncProgress.SAVING_DATA) 2 else 0,
                manualSync = true,
            )

            val event = viewModel.getGattEvents(AIR_SENSOR.id).first()

            assertTrue(event.manualSync)
            assertEquals(progress, event.syncProgress)
        }
    }

    @Test
    fun `decreasing maximum chart size persists increased size`() {
        whenever(preferencesRepository.getChartSizeLevel()).thenReturn(PreferencesRepository.CHART_SIZE_LEVEL_MAX)

        viewModel.decreaseChartSize()

        verify(preferencesRepository).setChartSizeLevel(
            PreferencesRepository.CHART_SIZE_LEVEL_INCREASED
            )
        assertEquals(
            PreferencesRepository.CHART_SIZE_LEVEL_INCREASED,
            viewModel.chartSizeLevel.value
        )
    }

    @Test
    fun `decreasing increased chart size persists normal size`() {
        whenever(preferencesRepository.getChartSizeLevel()).thenReturn(PreferencesRepository.CHART_SIZE_LEVEL_INCREASED)

        viewModel.decreaseChartSize()

        verify(preferencesRepository).setChartSizeLevel(
            PreferencesRepository.CHART_SIZE_LEVEL_NORMAL
            )
        assertEquals(
            PreferencesRepository.CHART_SIZE_LEVEL_NORMAL,
            viewModel.chartSizeLevel.value
        )
    }

    @Test
    fun `decreasing normal chart size remains normal`() {
        whenever(preferencesRepository.getChartSizeLevel()).thenReturn(PreferencesRepository.CHART_SIZE_LEVEL_NORMAL)

        viewModel.decreaseChartSize()

        verify(preferencesRepository).setChartSizeLevel(
            PreferencesRepository.CHART_SIZE_LEVEL_NORMAL
            )
        assertEquals(
            PreferencesRepository.CHART_SIZE_LEVEL_NORMAL,
            viewModel.chartSizeLevel.value
        )
    }

    @Test
    fun `chart data creates solid dotted and final single segments around time gaps`() = runBlocking<Unit> {
        val start = Date(1_000_000L)
        val readings = listOf(
            TagSensorReading(createdAt = start, temperature = 1.0),
            TagSensorReading(createdAt = Date(start.time + 10 * 60 * 1000L), temperature = 2.0),
            TagSensorReading(createdAt = Date(start.time + 20 * 60 * 1000L)),
            TagSensorReading(createdAt = Date(start.time + 2 * 60 * 60 * 1000L), temperature = 3.0),
        )
        whenever(tagDetailsInteractor.getTagReadings(AIR_SENSOR.id, 24)).thenReturn(readings)
        whenever(unitsConverter.getTemperatureValue(any(), eq(TemperatureUnit.Celsius))) doAnswer { invocation ->
            invocation.getArgument<Double>(0)
        }

        val chartData = viewModel.getChartData(
            sensorId = AIR_SENSOR.id,
            unitType = TemperatureUnit.Celsius,
            hours = 24,
        ).first()

        assertEquals(1.0, chartData.minValue, 0.0)
        assertEquals(3.0, chartData.maxValue, 0.0)
        assertEquals(3, chartData.segments.size)
        assertEquals(SegmentType.Solid, chartData.segments[0].segmentType)
        assertEquals(listOf(1.0, 2.0), chartData.segments[0].values)
        assertEquals(SegmentType.Dotted, chartData.segments[1].segmentType)
        assertEquals(SegmentType.Single, chartData.segments[2].segmentType)
        assertEquals(listOf(3.0), chartData.segments[2].values)
    }

    @Test
    fun `chart data skips readings without the selected measurement`() = runBlocking<Unit> {
        whenever(tagDetailsInteractor.getTagReadings(AIR_SENSOR.id, 24)).thenReturn(listOf(
            TagSensorReading(createdAt = Date(1_000_000L)),
        ))

        val chartData = viewModel.getChartData(
            sensorId = AIR_SENSOR.id,
            unitType = TemperatureUnit.Celsius,
            hours = 24,
        ).first()

        assertTrue(chartData.segments.isEmpty())
    }

    @Test
    fun `chart data is shown again once the cloud history is downloaded`() = runBlocking<Unit> {
        val olderReading = TagSensorReading(createdAt = Date(1_000_000L), temperature = 1.0)
        val localReading = TagSensorReading(createdAt = Date(8_200_000L), temperature = 2.0)
        val recentReading = TagSensorReading(createdAt = Date(8_800_000L), temperature = 3.0)
        whenever(tagDetailsInteractor.getTagReadings(AIR_SENSOR.id, 48)).thenReturn(
            listOf(localReading),
            listOf(olderReading, localReading, recentReading),
        )
        whenever(unitsConverter.getTemperatureValue(any(), eq(TemperatureUnit.Celsius))) doAnswer { invocation ->
            invocation.getArgument<Double>(0)
        }
        whenever(networkDataSyncInteractor.syncSensorHistory(AIR_SENSOR.id)).thenReturn(true)

        val emissions = viewModel.getChartData(AIR_SENSOR.id, TemperatureUnit.Celsius, 48).toList()

        assertEquals(2, emissions.size)
        assertEquals(listOf(2.0), emissions[0].segments.single().values)
        val segments = emissions[1].segments
        assertEquals(listOf(SegmentType.Single, SegmentType.Dotted, SegmentType.Solid), segments.map { it.segmentType })
        assertEquals(listOf(listOf(1.0), listOf(1.0, 2.0), listOf(2.0, 3.0)), segments.map { it.values })
    }

    @Test
    fun `value sheets without a graph do not download cloud history`() = runBlocking<Unit> {
        whenever(tagDetailsInteractor.getTagReadings(AIR_SENSOR.id, 48)).thenReturn(emptyList())

        for (unit in listOf(UnitType.MovementUnit.MovementsCount, UnitType.MsnUnit.MsnCount)) {
            val emissions = viewModel.getChartData(AIR_SENSOR.id, unit, 48).toList()
            assertEquals(1, emissions.size)
        }

        verifyBlocking(networkDataSyncInteractor, never()) { syncSensorHistory(anyOrNull()) }
    }

    @Test
    fun `chart data of a sensor without cloud history is shown once`() = runBlocking<Unit> {
        whenever(tagDetailsInteractor.getTagReadings(AIR_SENSOR.id, 48)).thenReturn(emptyList())
        whenever(networkDataSyncInteractor.syncSensorHistory(AIR_SENSOR.id)).thenReturn(false)

        val emissions = viewModel.getChartData(AIR_SENSOR.id, TemperatureUnit.Celsius, 48).toList()

        assertEquals(1, emissions.size)
        verify(tagDetailsInteractor, times(1)).getTagReadings(AIR_SENSOR.id, 48)
    }

    @Test
    fun `graph shows stored history at once while cloud history downloads`() = runBlocking<Unit> {
        whenever(tagDetailsInteractor.getTagReadings(AIR_SENSOR.id)).thenReturn(listOf(
            TagSensorReading(createdAt = Date(1_000_000L), temperature = 1.0),
        ))
        whenever(tagDetailsInteractor.getTagById(AIR_SENSOR.id))
            .thenReturn(AIR_SENSOR.copy(displayOrder = listOf(TemperatureUnit.Celsius)))
        whenever(networkDataSyncInteractor.isHistorySyncInProgress(AIR_SENSOR.id)).thenReturn(true)

        val charts = withTimeout(2_000L) { viewModel.historyUpdater(AIR_SENSOR.id).first() }

        assertEquals(listOf(TemperatureUnit.Celsius), charts.map { it.unitType })
    }

    @Test
    fun `graph without stored history keeps loading while cloud history downloads`() = runBlocking<Unit> {
        whenever(tagDetailsInteractor.getTagReadings(AIR_SENSOR.id)).thenReturn(emptyList())
        whenever(networkDataSyncInteractor.isHistorySyncInProgress(AIR_SENSOR.id)).thenReturn(true)

        val charts = withTimeoutOrNull(1_500L) { viewModel.historyUpdater(AIR_SENSOR.id).first() }

        // No emission keeps the chart's loading animation up.
        assertNull(charts)
    }

    @Test
    fun `graph without stored history shows empty once no download runs`() = runBlocking<Unit> {
        whenever(tagDetailsInteractor.getTagReadings(AIR_SENSOR.id)).thenReturn(emptyList())
        whenever(networkDataSyncInteractor.isHistorySyncInProgress(AIR_SENSOR.id)).thenReturn(false)

        val charts = withTimeout(2_000L) { viewModel.historyUpdater(AIR_SENSOR.id).first() }

        assertTrue(charts.isEmpty())
    }

    @Test
    fun `syncCloudHistory delegates to networkDataSyncInteractor`() = runBlocking<Unit> {
        whenever(networkDataSyncInteractor.syncSensorHistory(AIR_SENSOR.id)).thenReturn(true)

        assertEquals(listOf(true), viewModel.syncCloudHistory(AIR_SENSOR.id).toList())

        verify(networkDataSyncInteractor, times(1)).syncSensorHistory(AIR_SENSOR.id)
    }

    @Test
    fun `failed cloud history is downloaded again after the next successful sync`() = runBlocking<Unit> {
        var failed = true
        whenever(networkDataSyncInteractor.isHistorySyncFailed(AIR_SENSOR.id)) doAnswer { failed }
        val attempts = MutableStateFlow(0)
        whenever { networkDataSyncInteractor.syncSensorHistory(AIR_SENSOR.id) } doAnswer {
            attempts.value++
            true
        }

        val sync = launch(Dispatchers.Default) { viewModel.syncCloudHistory(AIR_SENSOR.id).collect() }
        withTimeout(2_000L) { attempts.first { it == 1 } }
        // A failed attempt waits for a sync: it does not retry on its own.
        assertNull(withTimeoutOrNull(300L) { attempts.first { it > 1 } })

        failed = false
        successfulSyncs.value++
        withTimeout(2_000L) { sync.join() }

        assertEquals(2, attempts.value)
    }

    @Test
    fun `each successful sync retries a failing cloud history download once`() = runBlocking<Unit> {
        whenever(networkDataSyncInteractor.isHistorySyncFailed(AIR_SENSOR.id)).thenReturn(true)
        val attempts = MutableStateFlow(0)
        whenever { networkDataSyncInteractor.syncSensorHistory(AIR_SENSOR.id) } doAnswer {
            attempts.value++
            true
        }

        val sync = launch(Dispatchers.Default) { viewModel.syncCloudHistory(AIR_SENSOR.id).collect() }
        withTimeout(2_000L) { attempts.first { it == 1 } }
        successfulSyncs.value++
        withTimeout(2_000L) { attempts.first { it == 2 } }
        successfulSyncs.value++
        withTimeout(2_000L) { attempts.first { it == 3 } }
        assertNull(withTimeoutOrNull(300L) { attempts.first { it > 3 } })

        // Closing the graph cancels the caller, which ends the retries.
        sync.cancelAndJoin()
        successfulSyncs.value++
        assertNull(withTimeoutOrNull(300L) { attempts.first { it > 3 } })
    }

    @Test
    fun `cloud history that did not fail is not downloaded again after a sync`() = runBlocking<Unit> {
        whenever(networkDataSyncInteractor.isHistorySyncFailed(AIR_SENSOR.id)).thenReturn(false)

        withTimeout(2_000L) { viewModel.syncCloudHistory(AIR_SENSOR.id).collect() }

        verify(networkDataSyncInteractor, times(1)).syncSensorHistory(AIR_SENSOR.id)
    }

    private companion object {
        val OLD_LAST_SYNC = Date(System.currentTimeMillis() - 10 * 60 * 1000L)
        val AIR_SENSOR = ruuviTagPreview.copy(
            id = "AA:BB:CC:DD:EE:FF",
            lastSync = OLD_LAST_SYNC,
            networkSensor = false,
            latestMeasurement = sensorMeasurementsPreview.copy(dataFormat = 0xE0),
        )
        val CLOUD_AIR_SENSOR = AIR_SENSOR.copy(
            networkSensor = true
        )
    }
}
