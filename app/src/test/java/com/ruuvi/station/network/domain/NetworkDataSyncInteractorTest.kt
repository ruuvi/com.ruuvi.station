package com.ruuvi.station.network.domain

import com.ruuvi.station.history.ProgressiveHistoryRepository
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.bluetooth.contract.FoundRuuviTag
import com.ruuvi.station.calibration.domain.CalibrationInteractor
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.firebase.domain.FirebaseInteractor
import com.ruuvi.station.firebase.domain.PushRegisterInteractor
import com.ruuvi.station.image.ImageInteractor
import com.ruuvi.station.network.data.NetworkSyncEvent
import com.ruuvi.station.network.data.request.GetSensorDataRequest
import com.ruuvi.station.network.data.request.SensorDataMode
import com.ruuvi.station.network.data.request.SensorDenseRequest
import com.ruuvi.station.network.data.request.SortMode
import com.ruuvi.station.network.data.response.GetSensorDataResponse
import com.ruuvi.station.network.data.response.GetSensorDataResponseBody
import com.ruuvi.station.network.data.response.RuuviNetworkResponse
import com.ruuvi.station.network.data.response.SensorDataMeasurementResponse
import com.ruuvi.station.network.data.response.SensorSettings as CloudSensorSettings
import com.ruuvi.station.network.data.response.SensorSettings_defaultDisplayOrder
import com.ruuvi.station.network.data.response.SensorSettings_description
import com.ruuvi.station.network.data.response.SensorSettings_displayOrder
import com.ruuvi.station.network.data.response.SensorsDenseInfo
import com.ruuvi.station.tagsettings.domain.TagSettingsInteractor
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doCallRealMethod
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.concurrent.TimeUnit

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class NetworkDataSyncInteractorTest {
    private val progressiveHistory = mock<ProgressiveHistoryRepository>()
    private val preferencesRepository = mock<PreferencesRepository>()
    // Avoid creating relaxed DBFlow model mocks for absent tags.
    private val tagRepository = mock<TagRepository>()
    private val networkInteractor = mock<RuuviNetworkInteractor>()
    private val imageInteractor = mock<ImageInteractor>()
    private val sensorSettingsRepository = mock<SensorSettingsRepository>()
    private val sensorHistoryRepository = mock<SensorHistoryRepository>()
    private val requestExecutor = mock<NetworkRequestExecutor>()
    private val applicationSettings = mock<NetworkApplicationSettings>()
    private val alertsSyncInteractor = mock<NetworkAlertsSyncInteractor>()
    private val firebaseInteractor = mock<FirebaseInteractor>()
    private val shareListInteractor = mock<NetworkShareListInteractor>()
    private val subscriptionSyncInteractor = mock<SubscriptionInfoSyncInteractor>()
    private val decodeMeasurement = mock<(String, String, Int) -> FoundRuuviTag>()
    // Like the Android stub of Uri.fromFile, fails unless a test replaces it.
    private var fileUriFor: (File) -> String = { throw IllegalStateException("Uri.fromFile is not available in unit tests") }
    private val interactor = NetworkDataSyncInteractor(
        preferencesRepository = preferencesRepository,
        tagRepository = tagRepository,
        networkInteractor = networkInteractor,
        imageInteractor = imageInteractor,
        sensorSettingsRepository = sensorSettingsRepository,
        sensorHistoryRepository = sensorHistoryRepository,
        networkRequestExecutor = requestExecutor,
        networkApplicationSettings = applicationSettings,
        networkAlertsSyncInteractor = alertsSyncInteractor,
        calibrationInteractor = mock<CalibrationInteractor>(),
        firebaseInteractor = firebaseInteractor,
        tagSettingsInteractor = mock<TagSettingsInteractor>(),
        pushRegisterInteractor = mock<PushRegisterInteractor>(),
        networkShareListInteractor = shareListInteractor,
        subscriptionInfoSyncInteractor = subscriptionSyncInteractor,
        decodeMeasurement = decodeMeasurement,
        fileUri = { fileUriFor(it) },
        progressiveHistory = progressiveHistory,
    )

    @Before
    fun setUp() {
        com.raizlabs.android.dbflow.config.FlowManager.init(org.robolectric.RuntimeEnvironment.getApplication())
        whenever(networkInteractor.signedIn).thenReturn(true)
        whenever(networkInteractor.getEmail()).thenReturn(SYNC_USER_EMAIL)
        whenever(sensorSettingsRepository.getSensorSettings()).thenReturn(emptyList())
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenReturn(denseResponse())
        // An empty page: the cloud has nothing newer. A null response is a failed download.
        whenever { networkInteractor.getSensorData(any()) }.thenReturn(historyResponse())
        whenever(imageInteractor.getFilename(any(), any())).thenReturn(CLOUD_IMAGE_FILENAME)
        whenever { imageInteractor.downloadImage(any(), any()) }.thenReturn(File(CLOUD_IMAGE_FILENAME))
        whenever(decodeMeasurement.invoke(any(), any(), any())) doAnswer { invocation ->
            FoundRuuviTag(
                id = invocation.getArgument(0),
                rssi = invocation.getArgument(2),
                temperature = 20.5,
                humidity = 45.0,
                pressure = 101_325.0,
                dataFormat = 5,
            )
        }
    }

    @org.junit.After
    fun tearDownDatabase() { com.raizlabs.android.dbflow.config.FlowManager.destroy() }

    @Test
    fun `signed out sync does not start work or mark sync in progress`() = runBlocking<Unit> {
        whenever(networkInteractor.signedIn).thenReturn(false)

        val job = interactor.syncNetworkData()

        assertTrue(job.isCompleted)
        assertFalse(interactor.syncInProgressFlow.value)
        assertNull(interactor.lastResult)
        verifyBlocking(requestExecutor, never()) { executeScheduledRequests() }
        verifyBlocking(networkInteractor, never()) { getSensorDenseLastData(anyOrNull()) }
    }

    @Test
    fun `missing or empty email prevents sync even with a signed in session`() = runBlocking<Unit> {
        listOf(null, "").forEach { email ->
            whenever(networkInteractor.getEmail()).thenReturn(email)

            assertTrue(interactor.syncNetworkData().isCompleted)
            assertFalse(interactor.syncInProgressFlow.value)
        }

        verifyBlocking(requestExecutor, never()) { executeScheduledRequests() }
        verifyBlocking(networkInteractor, never()) { getSensorDenseLastData(anyOrNull()) }
    }

    @Test
    fun `successful sync executes the pipeline and records completion`() = runBlocking<Unit> {
        val response = denseResponse()
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenReturn(response)
        val before = System.currentTimeMillis()

        syncAndJoin()

        inOrder(
            requestExecutor,
            subscriptionSyncInteractor,
            applicationSettings,
            networkInteractor,
            firebaseInteractor,
            alertsSyncInteractor,
            shareListInteractor,
        ) {
            verifyBlocking(requestExecutor) { executeScheduledRequests() }
            verifyBlocking(subscriptionSyncInteractor) { syncSubscriptionInfo() }
            verifyBlocking(requestExecutor) { anySettingsRequests() }
            verifyBlocking(applicationSettings) { updateSettingsFromNetwork() }
            verifyBlocking(networkInteractor) {
                getSensorDenseLastData(
                    SensorDenseRequest(
                        sensor = null,
                        measurements = true,
                        alerts = true,
                        settings = true,
                        sharedToOthers = true,
                        sharedToMe = true,
                    ),
                )
            }
            verifyBlocking(firebaseInteractor) { logSync(SYNC_USER_EMAIL, requireNotNull(response.data)) }
            verifyBlocking(alertsSyncInteractor) { updateAlertsFromNetwork(response) }
            verifyBlocking(shareListInteractor) { updateSharingInfo(response) }
            verifyBlocking(requestExecutor) { executeScheduledRequests() }
        }
        verifyBlocking(requestExecutor, times(2)) { executeScheduledRequests() }
        val timestamp = argumentCaptor<Long>()
        verify(preferencesRepository, times(1)).setLastSyncDate(timestamp.capture())
        assertTrue(timestamp.lastValue in before..System.currentTimeMillis())
        assertSame(NetworkSyncEvent.Success, interactor.lastResult)
        assertFalse(interactor.syncInProgressFlow.value)
    }

    @Test
    fun `pending settings uploads prevent cloud settings from overwriting local changes`() = runBlocking<Unit> {
        whenever(requestExecutor.anySettingsRequests()).thenReturn(true)

        syncAndJoin()

        verifyBlocking(applicationSettings, never()) { updateSettingsFromNetwork() }
        verifyBlocking(networkInteractor, times(1)) { getSensorDenseLastData(any()) }
        assertSame(NetworkSyncEvent.Success, interactor.lastResult)
    }

    @Test
    fun `concurrent sync call reuses the running job`() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        whenever { networkInteractor.getSensorDenseLastData(any()) } doSuspendableAnswer {
            started.complete(Unit)
            release.await()
            denseResponse()
        }
        val job = interactor.syncNetworkData()
        try {
            withTimeout(TIMEOUT.milliseconds) { started.await() }

            assertTrue(interactor.syncInProgressFlow.value)
            assertSame(job, interactor.syncNetworkData())
            verifyBlocking(networkInteractor, times(1)) { getSensorDenseLastData(any()) }

            release.complete(Unit)
            withTimeout(TIMEOUT.milliseconds) { job.join() }
            assertFalse(interactor.syncInProgressFlow.value)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `null sensor response fails without deleting local sensors or advancing sync date`() = runBlocking<Unit> {
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenReturn(null)

        syncAndJoin(expectSuccess = false)

        assertFailedSync("Unknown error")
        verify(tagRepository, never()).deleteSensorAndRelatives(any())
        verify(alertsSyncInteractor, never()).updateAlertsFromNetwork(anyOrNull())
        verify(shareListInteractor, never()).updateSharingInfo(anyOrNull())
    }

    @Test
    fun `error response is rejected even if it contains sensor data`() = runBlocking<Unit> {
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenReturn(denseResponse(denseSensor()).copy(
            result = RuuviNetworkResponse.errorResult,
            error = "Server unavailable",
        ))

        syncAndJoin(expectSuccess = false)

        assertFailedSync("Server unavailable")
        verify(sensorSettingsRepository, never()).getSensorSettingsOrCreate(anyOrNull())
        verify(tagRepository, never()).deleteSensorAndRelatives(any())
    }

    @Test
    fun `successful response without data is treated as a failed sync`() = runBlocking<Unit> {
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenReturn(denseResponse().copy(
            data = null,
            error = "Missing sensor data",
        ))

        syncAndJoin(expectSuccess = false)

        assertFailedSync("Missing sensor data")
        verify(sensorSettingsRepository, never()).getSensorSettings()
    }

    @Test
    fun `unauthorized response emits a sign in event and clears progress`() = runBlocking<Unit> {
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenReturn(denseResponse().copy(
            result = RuuviNetworkResponse.errorResult,
            error = "Session expired",
            code = NetworkResponseLocalizer.ER_UNAUTHORIZED,
        ))
        val event = async(context = Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            withTimeout(TIMEOUT.milliseconds) { interactor.syncEvents.first { it is NetworkSyncEvent.Unauthorised } }
        }

        syncAndJoin(expectSuccess = false)

        assertSame(NetworkSyncEvent.Unauthorised, event.await())
        assertFailedSync("Session expired")
    }

    @Test
    fun `exception during queued requests clears progress and preserves the sync date`() = runBlocking<Unit> {
        whenever { requestExecutor.executeScheduledRequests() }.thenAnswer { throw IOException("Offline") }

        syncAndJoin(expectSuccess = false)

        assertFailedSync("Offline")
        verifyBlocking(networkInteractor, never()) { getSensorDenseLastData(anyOrNull()) }
    }

    @Test
    fun `sensor request exception clears progress without applying partial sync data`() = runBlocking<Unit> {
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenAnswer { throw IOException("Connection lost") }

        syncAndJoin(expectSuccess = false)

        assertFailedSync("Connection lost")
        verify(sensorSettingsRepository, never()).getSensorSettingsOrCreate(anyOrNull())
        verify(alertsSyncInteractor, never()).updateAlertsFromNetwork(anyOrNull())
        verify(shareListInteractor, never()).updateSharingInfo(anyOrNull())
        verifyBlocking(requestExecutor, times(1)) { executeScheduledRequests() }
    }

    @Test
    fun `a failed sync can be retried successfully`() = runBlocking<Unit> {
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenReturn(null, denseResponse())

        syncAndJoin(expectSuccess = false)
        assertFailedSync("Unknown error")
        syncAndJoin()

        assertSame(NetworkSyncEvent.Success, interactor.lastResult)
        assertFalse(interactor.syncInProgressFlow.value)
        verifyBlocking(networkInteractor, times(2)) { getSensorDenseLastData(any()) }
        verify(preferencesRepository, times(1)).setLastSyncDate(any())
    }

    @Test
    fun `stopping sync cancels in flight work and queued requests`() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        whenever { networkInteractor.getSensorDenseLastData(any()) } doSuspendableAnswer {
            started.complete(Unit)
            awaitCancellation()
        }
        val job = interactor.syncNetworkData()
        try {
            withTimeout(TIMEOUT.milliseconds) { started.await() }

            val stopJob = interactor.stopSync()
            try {
                withTimeout(TIMEOUT.milliseconds) { stopJob.join() }
            } finally {
                stopJob.cancelAndJoin()
            }

            assertTrue(job.isCancelled)
            assertFalse(interactor.syncInProgressFlow.value)
            verifyBlocking(requestExecutor, times(1)) { cancelAndJoinExecutingRequests(any()) }
            verify(preferencesRepository, never()).setLastSyncDate(anyOrNull())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `only cloud sensors absent from the response are removed`() = runBlocking<Unit> {
        val retained = stubSensor(denseSensor())
        val removed = SensorSettings(id = "removed-cloud-sensor", networkSensor = true)
        val bluetoothOnly = SensorSettings(id = "bluetooth-only", networkSensor = false)
        whenever(sensorSettingsRepository.getSensorSettings()).thenReturn(listOf(retained, removed, bluetoothOnly))

        syncAndJoin()

        verify(tagRepository).deleteSensorAndRelatives(removed.id)
        verify(tagRepository).deleteSensorAndRelatives(any())
        assertSame(NetworkSyncEvent.Success, interactor.lastResult)
    }

    @Test
    fun `ownership is refreshed even when owned local metadata is newer`() = runBlocking<Unit> {
        val local = localSettings().copy(
            owner = "previous@example.com",
            networkSensor = false,
            canShare = false,
            subscriptionName = "old",
            name = "New local name",
            lastUpdated = 300L,
        )
        val sensor = denseSensor().copy(owner = "OWNER@EXAMPLE.COM")
        val saved = stubSensor(sensor, local)

        syncAndJoin()

        assertEquals(SYNC_USER_EMAIL, saved.owner)
        assertTrue(saved.networkSensor)
        assertEquals(true, saved.canShare)
        assertEquals("free", saved.subscriptionName)
        assertEquals("New local name", saved.name)
        verify(networkInteractor, times(1)).updateSensorToCloud(SYNC_SENSOR_ID)
    }

    @Test
    fun `newer cloud metadata replaces local name and calibration without uploading`() = runBlocking<Unit> {
        val sensor = denseSensor().copy(
            name = "Updated cloud name",
            lastUpdated = 200L,
            offsetTemperature = 1.25,
            offsetHumidity = -2.0,
            offsetPressure = 15.0,
        )
        val saved = stubSensor(sensor)

        syncAndJoin()

        assertEquals(sensor.name, saved.name)
        assertEquals(sensor.lastUpdated, saved.lastUpdated)
        assertEquals(sensor.offsetTemperature, requireNotNull(saved.temperatureOffset), 0.0)
        assertEquals(sensor.offsetHumidity, requireNotNull(saved.humidityOffset), 0.0)
        assertEquals(sensor.offsetPressure, requireNotNull(saved.pressureOffset), 0.0)
        verify(networkInteractor, never()).updateSensorToCloud(anyOrNull())
    }

    @Test
    fun `shared sensor does not upload newer local metadata as its owner`() = runBlocking<Unit> {
        stubSensor(
            denseSensor().copy(owner = "someone-else@example.com"),
            localSettings().copy(lastUpdated = 300L),
        )

        syncAndJoin()

        verify(networkInteractor, never()).updateSensorToCloud(anyOrNull())
        assertSame(NetworkSyncEvent.Success, interactor.lastResult)
    }

    @Test
    fun `newer local sensor settings are uploaded with their own timestamps`() = runBlocking<Unit> {
        stubSensor(
            denseSensor().copy(settings = cloudSensorSettings(timestamp = 100L)),
            localSettings().copy(
                displayOrder = "temperature,humidity",
                displayOrderTimestamp = 200L,
                defaultDisplayOrder = false,
                defaultDisplayOrderTimestamp = 300L,
                description = null,
                descriptionTimestamp = 400L,
            ),
        )

        syncAndJoin()

        verify(networkInteractor).updateSensorSetting(SYNC_SENSOR_ID, SensorSettings_displayOrder, "temperature,humidity", 200L)
        verify(networkInteractor).updateSensorSetting(SYNC_SENSOR_ID, SensorSettings_defaultDisplayOrder, "false", 300L)
        verify(networkInteractor).updateSensorSetting(SYNC_SENSOR_ID, SensorSettings_description, "", 400L)
        verify(sensorSettingsRepository, never()).newDisplayOrder(anyOrNull(), anyOrNull(), anyOrNull())
        verify(sensorSettingsRepository, never()).updateUseDefaultSensorOrder(anyOrNull(), anyOrNull(), anyOrNull())
        verify(sensorSettingsRepository, never()).newDescription(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `newer cloud sensor settings are applied with their original timestamps`() = runBlocking<Unit> {
        stubSensor(denseSensor().copy(settings = cloudSensorSettings(timestamp = 200L)))

        syncAndJoin()

        verify(sensorSettingsRepository).newDisplayOrder(SYNC_SENSOR_ID, "humidity,temperature", 200L)
        verify(sensorSettingsRepository).updateUseDefaultSensorOrder(SYNC_SENSOR_ID, false, 200L)
        verify(sensorSettingsRepository).newDescription(SYNC_SENSOR_ID, "Cloud description", 200L)
        verify(networkInteractor, never()).updateSensorSetting(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `only newest measurement activates the sensor and free plan history`() = runBlocking<Unit> {
        stubSensor(denseSensor().copy(measurements = listOf(
            measurement(2L),
            measurement(3L, rssi = -40),
            measurement(1L),
        )))

        syncAndJoin()

        val reading = argumentCaptor<TagSensorReading>()
        verify(tagRepository).activateSensor(reading.capture())
        assertEquals(SYNC_SENSOR_ID, reading.firstValue.ruuviTagId)
        assertEquals(Date(3_000L), reading.firstValue.createdAt)
        assertEquals(-40, reading.firstValue.rssi)
        assertEquals(20.5, requireNotNull(reading.firstValue.temperature), 0.0)
        verify(sensorHistoryRepository, times(1)).bulkInsert(SYNC_SENSOR_ID, listOf(reading.firstValue))
        verify(sensorSettingsRepository, times(1)).updateNetworkLastSync(SYNC_SENSOR_ID, Date(3_000L))
        verifyBlocking(networkInteractor, never()) { getSensorData(anyOrNull()) }
    }

    @Test
    fun `legacy air latest measurement updates the latest value but not history`() = runBlocking<Unit> {
        val sensor = denseSensor()
        stubSensor(sensor.copy(
            subscription = sensor.subscription.copy(maxHistoryDays = 7),
            measurements = listOf(measurement(3L, data = "legacy-6")),
        ))
        whenever(decodeMeasurement.invoke(eq(SYNC_SENSOR_ID), eq("legacy-6"), any())).thenReturn(FoundRuuviTag(dataFormat = 0x06))

        syncAndJoin()

        verify(tagRepository).activateSensor(any())
        verify(sensorSettingsRepository, times(1)).updateNetworkLastSync(SYNC_SENSOR_ID, Date(3_000L))
        verify(sensorHistoryRepository, never()).bulkInsert(anyOrNull(), anyOrNull())
    }

    @Test
    fun `already synced latest measurement is not inserted into history again`() = runBlocking<Unit> {
        stubSensor(
            denseSensor().copy(measurements = listOf(measurement(3L))),
            localSettings().copy(networkLastSync = Date(3_000L)),
        )

        syncAndJoin()

        verify(tagRepository).activateSensor(any())
        verify(sensorHistoryRepository, never()).bulkInsert(anyOrNull(), anyOrNull())
    }

    @Test
    fun `background sync does not download history of a subscribed sensor`() = runBlocking<Unit> {
        val sensor = denseSensor()
        stubSensor(sensor.copy(
            subscription = sensor.subscription.copy(maxHistoryDays = 7),
            measurements = listOf(measurement(3L)),
        ))

        syncAndJoin()

        verify(tagRepository).activateSensor(any())
        // As on iOS, its latest measurement still goes to history; the rest comes when its graph opens.
        verify(sensorHistoryRepository, times(1)).bulkInsert(eq(SYNC_SENSOR_ID), argThat { size == 1 })
        verifyBlocking(networkInteractor, never()) { getSensorData(anyOrNull()) }
    }

    @Test
    fun `graph of a subscribed sensor without a latest measurement does not request cloud history`() =
        runBlocking<Unit> {
            stubSensor(subscribedSensor().copy(measurements = emptyList()))
            syncAndJoin()

            assertFalse(syncHistory())

            verifyBlocking(networkInteractor, never()) { getSensorData(anyOrNull()) }
        }

    @Test
    fun `opening the graph of a subscribed sensor downloads its history`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        whenever { networkInteractor.getSensorData(any()) }.thenReturn(historyResponse(measurement(10L)), null)
        syncAndJoin()
        // The sync stores the latest measurement; only the history download's writes count here.
        clearInvocations(sensorHistoryRepository)

        assertTrue(syncHistory())

        verifyBlocking(networkInteractor, times(1)) {
            getSensorData(argThat<GetSensorDataRequest> { this.sensor == SYNC_SENSOR_ID })
        }
        verify(sensorHistoryRepository, times(1)).bulkInsert(eq(SYNC_SENSOR_ID), argThat { map { it.createdAt.time } == listOf(10_000L) })
        assertFalse(interactor.isHistorySyncInProgress(SYNC_SENSOR_ID))
    }

    @Test
    fun `graph of a free plan sensor does not request cloud history`() = runBlocking<Unit> {
        stubSensor(denseSensor())
        syncAndJoin()

        assertFalse(syncHistory())

        verifyBlocking(networkInteractor, never()) { getSensorData(anyOrNull()) }
    }

    @Test
    fun `graph opened while signed out does not request cloud history`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        syncAndJoin()
        whenever(networkInteractor.signedIn).thenReturn(false)

        assertFalse(syncHistory())

        verifyBlocking(networkInteractor, never()) { getSensorData(anyOrNull()) }
    }

    @Test
    fun `graph opened before the first sync runs the sync and then downloads history`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())

        assertTrue(syncHistory())

        verifyBlocking(networkInteractor, times(1)) { getSensorDenseLastData(any()) }
        verifyBlocking(networkInteractor, times(1)) { getSensorData(any()) }
    }

    @Test
    fun `history download counts as in progress while it waits for the first sync`() = runBlocking<Unit> {
        val sensor = subscribedSensor()
        stubSensor(sensor)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        whenever { networkInteractor.getSensorDenseLastData(any()) } doSuspendableAnswer {
            started.complete(Unit)
            release.await()
            denseResponse(sensor)
        }

        val download = async(Dispatchers.IO) { syncHistory() }
        withTimeout(TIMEOUT.milliseconds) { started.await() }
        // No download job exists yet, but the graph must keep its loading animation.
        assertTrue(interactor.isHistorySyncInProgress(SYNC_SENSOR_ID))

        release.complete(Unit)
        assertTrue(withTimeout(TIMEOUT.milliseconds) { download.await() })
        assertFalse(interactor.isHistorySyncInProgress(SYNC_SENSOR_ID))
    }

    @Test
    fun `history request of a sensor without cloud history is no longer in progress once it returns`() =
        runBlocking<Unit> {
            assertFalse(syncHistory())

            assertFalse(interactor.isHistorySyncInProgress(SYNC_SENSOR_ID))
        }

    @Test
    fun `repeated graph requests share one running download`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        syncAndJoin()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        whenever { networkInteractor.getSensorData(any()) } doSuspendableAnswer {
            started.complete(Unit)
            release.await()
            null
        }

        val first = async(Dispatchers.IO) { syncHistory() }
        withTimeout(TIMEOUT.milliseconds) { started.await() }
        assertTrue(interactor.isHistorySyncInProgress(SYNC_SENSOR_ID))
        // Undispatched: it joins the running download before that download is released.
        val second = async(start = CoroutineStart.UNDISPATCHED) { syncHistory() }
        release.complete(Unit)

        assertTrue(withTimeout(TIMEOUT.milliseconds) { first.await() })
        assertTrue(withTimeout(TIMEOUT.milliseconds) { second.await() })
        verifyBlocking(networkInteractor, times(1)) { getSensorData(any()) }
    }

    @Test
    fun `history download failure is contained and writes nothing`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        syncAndJoin()
        // The sync stores the latest measurement; only the history download's writes count here.
        clearInvocations(sensorHistoryRepository)
        whenever { networkInteractor.getSensorData(any()) }.thenAnswer { throw IOException("History unavailable") }

        assertTrue(syncHistory())

        verifyNoHistoryWrites()
        assertFalse(interactor.isHistorySyncInProgress(SYNC_SENSOR_ID))
        assertSame(NetworkSyncEvent.Success, interactor.lastResult)
    }

    @Test
    fun `history download that throws is marked failed until a download succeeds`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        syncAndJoin()
        whenever { networkInteractor.getSensorData(any()) }.thenAnswer { throw IOException("Offline") }

        assertTrue(syncHistory())
        assertTrue(interactor.isHistorySyncFailed(SYNC_SENSOR_ID))

        whenever { networkInteractor.getSensorData(any()) }.thenReturn(historyResponse(measurement(10L)))
        assertTrue(syncHistory())
        assertFalse(interactor.isHistorySyncFailed(SYNC_SENSOR_ID))
    }

    @Test
    fun `history error response is a failed download, not the end of history`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        syncAndJoin()
        clearInvocations(sensorHistoryRepository)
        whenever { networkInteractor.getSensorData(any()) }.thenReturn(
            RuuviNetworkResponse(result = RuuviNetworkResponse.errorResult, error = "Server error", data = null, code = null)
        )

        assertTrue(syncHistory())

        assertTrue(interactor.isHistorySyncFailed(SYNC_SENSOR_ID))
        verifyNoHistoryWrites()
    }

    @Test
    fun `graph opened while the first sync fails counts as a failed history download`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenAnswer { throw IOException("Offline") }

        assertFalse(syncHistory())

        assertTrue(interactor.isHistorySyncFailed(SYNC_SENSOR_ID))
        verifyBlocking(networkInteractor, never()) { getSensorData(anyOrNull()) }
    }

    @Test
    fun `history download stopped by sign out is not marked failed`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        syncAndJoin()
        val started = CompletableDeferred<Unit>()
        whenever { networkInteractor.getSensorData(any()) } doSuspendableAnswer {
            started.complete(Unit)
            awaitCancellation()
        }
        val download = async(Dispatchers.IO) { syncHistory() }
        withTimeout(TIMEOUT.milliseconds) { started.await() }

        withTimeout(TIMEOUT.milliseconds) { interactor.stopSync().join() }
        withTimeout(TIMEOUT.milliseconds) { download.await() }

        assertFalse(interactor.isHistorySyncFailed(SYNC_SENSOR_ID))
    }

    @Test
    fun `only successful syncs are counted`() = runBlocking<Unit> {
        stubSensor(denseSensor())
        syncAndJoin()
        assertEquals(1L, interactor.successfulSyncCount.value)

        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenAnswer { throw IOException("Offline") }
        syncAndJoin(expectSuccess = false)
        assertEquals(1L, interactor.successfulSyncCount.value)

        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenReturn(denseResponse(denseSensor()))
        syncAndJoin()
        assertEquals(2L, interactor.successfulSyncCount.value)
    }

    @Test
    fun `a sensor is listed as downloading history only while its download runs`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        syncAndJoin()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        whenever { networkInteractor.getSensorData(any()) } doSuspendableAnswer {
            started.complete(Unit)
            release.await()
            historyResponse()
        }
        assertEquals(emptySet<String>(), interactor.historySyncSensorIds.value)

        val download = async(Dispatchers.IO) { syncHistory() }
        withTimeout(TIMEOUT.milliseconds) { started.await() }
        assertEquals(setOf(SYNC_SENSOR_ID), interactor.historySyncSensorIds.value)

        release.complete(Unit)
        withTimeout(TIMEOUT.milliseconds) { download.await() }
        withTimeout(TIMEOUT.milliseconds) { interactor.historySyncSensorIds.first { it.isEmpty() } }
    }

    @Test
    fun `a failed history download is no longer listed as downloading`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        syncAndJoin()
        whenever { networkInteractor.getSensorData(any()) }.thenAnswer { throw IOException("Offline") }

        assertTrue(syncHistory())

        withTimeout(TIMEOUT.milliseconds) { interactor.historySyncSensorIds.first { it.isEmpty() } }
    }

    @Test
    fun `a history download stopped by sign out is no longer listed as downloading`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        syncAndJoin()
        val started = CompletableDeferred<Unit>()
        whenever { networkInteractor.getSensorData(any()) } doSuspendableAnswer {
            started.complete(Unit)
            awaitCancellation()
        }
        val download = async(Dispatchers.IO) { syncHistory() }
        withTimeout(TIMEOUT.milliseconds) { started.await() }

        withTimeout(TIMEOUT.milliseconds) { interactor.stopSync().join() }
        withTimeout(TIMEOUT.milliseconds) { download.await() }

        assertEquals(emptySet<String>(), interactor.historySyncSensorIds.value)
    }

    @Test
    fun `stopping sync cancels a running history download and forgets cloud sensors`() = runBlocking<Unit> {
        stubSensor(subscribedSensor())
        syncAndJoin()
        // The sync stores the latest measurement; only the history download's writes count here.
        clearInvocations(sensorHistoryRepository)
        val started = CompletableDeferred<Unit>()
        whenever { networkInteractor.getSensorData(any()) } doSuspendableAnswer {
            started.complete(Unit)
            awaitCancellation()
        }
        val download = async(Dispatchers.IO) { syncHistory() }
        withTimeout(TIMEOUT.milliseconds) { started.await() }

        val stopJob = interactor.stopSync()
        withTimeout(TIMEOUT.milliseconds) { stopJob.join() }

        withTimeout(TIMEOUT.milliseconds) { download.await() }
        assertFalse(interactor.isHistorySyncInProgress(SYNC_SENSOR_ID))
        verifyNoHistoryWrites()
    }

    @Test
    fun `removing a sensor stops its history download before deleting it`() = runBlocking<Unit> {
        val settings = stubSensor(subscribedSensor())
        syncAndJoin()
        // The sync stores the latest measurement; only the history download's writes count here.
        clearInvocations(sensorHistoryRepository)
        val requestJob = CompletableDeferred<Job>()
        val release = CompletableDeferred<Unit>()
        // The response comes back even though the download was cancelled while it waited.
        whenever { networkInteractor.getSensorData(any()) } doSuspendableAnswer {
            requestJob.complete(currentCoroutineContext().job)
            withContext(NonCancellable) { release.await() }
            historyResponse(measurement(1_000L), measurement(1_001L))
        }
        val download = async(Dispatchers.IO) { syncHistory() }
        val request = withTimeout(TIMEOUT.milliseconds) { requestJob.await() }

        // The cloud no longer lists the sensor.
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenReturn(denseResponse())
        whenever(sensorSettingsRepository.getSensorSettings()).thenReturn(listOf(settings))
        val sync = interactor.syncNetworkData()
        withTimeout(TIMEOUT.milliseconds) { while (!request.isCancelled) delay(10) }
        // The sync waits for the stopped download before it deletes.
        verify(tagRepository, never()).deleteSensorAndRelatives(any())
        release.complete(Unit)
        withTimeout(TIMEOUT.milliseconds) { sync.join() }
        withTimeout(TIMEOUT.milliseconds) { download.await() }

        verify(tagRepository).deleteSensorAndRelatives(SYNC_SENSOR_ID)
        verifyNoHistoryWrites()
        assertFalse(interactor.isHistorySyncInProgress(SYNC_SENSOR_ID))
    }

    @Test
    fun `graph of a removed sensor does not request cloud history`() = runBlocking<Unit> {
        val settings = stubSensor(subscribedSensor())
        syncAndJoin()
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenReturn(denseResponse())
        whenever(sensorSettingsRepository.getSensorSettings()).thenReturn(listOf(settings))
        syncAndJoin()

        assertFalse(syncHistory())

        verifyBlocking(networkInteractor, never()) { getSensorData(anyOrNull()) }
    }

    @Test
    fun `queued image upload prevents cloud image download`() = runBlocking<Unit> {
        stubSensor(denseSensor().copy(picture = "https://example.com/cloud-image.jpg"))
        whenever(requestExecutor.gotAnyImagesInSync(SYNC_SENSOR_ID)).thenReturn(true)

        syncAndJoin()

        verifyBlocking(imageInteractor, never()) { downloadImage(anyOrNull(), anyOrNull()) }
        verify(sensorSettingsRepository, never()).setDefaultSensorBackground(anyOrNull(), anyOrNull())
        assertSame(NetworkSyncEvent.Success, interactor.lastResult)
    }

    @Test
    fun `first sync of a newer local sensor uploads metadata and applies the cloud image`() = runBlocking<Unit> {
        val local = localSettings().copy(
            owner = null,
            networkSensor = false,
            name = "Local default name",
            lastUpdated = 300L,
        )
        val sensor = denseSensor().copy(picture = CLOUD_PICTURE)
        val saved = stubSensor(sensor, local)
        // Run the real repository mutation against the stubbed settings row.
        doCallRealMethod().whenever(sensorSettingsRepository)
            .updateSensorBackground(any(), anyOrNull(), anyOrNull(), anyOrNull(), any(), anyOrNull())
        fileUriFor = { CLOUD_FILE_URI }

        syncAndJoin()

        verify(networkInteractor, times(1)).updateSensorToCloud(SYNC_SENSOR_ID)
        verifyBlocking(imageInteractor, times(1)) { downloadImage(any(), eq(CLOUD_PICTURE)) }
        assertEquals("Local default name", saved.name)
        assertEquals(CLOUD_PICTURE, saved.imageUrl)
        assertEquals(CLOUD_FILE_URI, saved.userBackground)
        assertEquals("cloud-guid", saved.networkBackground)
        assertEquals(sensor.lastUpdated, saved.backgroundTimestamp)
        // The older cloud image timestamp must not roll back the pending local metadata.
        assertEquals(300L, saved.lastUpdated)
        verify(sensorSettingsRepository, never()).setDefaultSensorBackground(anyOrNull(), anyOrNull())
    }

    @Test
    fun `newer local metadata with an unchanged cloud image does not download it again`() = runBlocking<Unit> {
        val local = localSettings().copy(lastUpdated = 300L, imageUrl = CLOUD_PICTURE)
        stubSensor(denseSensor().copy(picture = CLOUD_PICTURE), local)

        syncAndJoin()

        verify(networkInteractor, times(1)).updateSensorToCloud(SYNC_SENSOR_ID)
        verifyBlocking(imageInteractor, never()) { downloadImage(anyOrNull(), anyOrNull()) }
        verify(sensorSettingsRepository, never()).setDefaultSensorBackground(anyOrNull(), anyOrNull())
    }

    @Test
    fun `newer cloud metadata and a new cloud image are both applied`() = runBlocking<Unit> {
        val sensor = denseSensor().copy(name = "Cloud name", lastUpdated = 200L, picture = CLOUD_PICTURE)
        val saved = stubSensor(sensor)

        syncAndJoin()

        verify(networkInteractor, never()).updateSensorToCloud(anyOrNull())
        assertEquals("Cloud name", saved.name)
        assertEquals(CLOUD_PICTURE, saved.imageUrl)
        verifyBlocking(imageInteractor, times(1)) { downloadImage(any(), eq(CLOUD_PICTURE)) }
    }

    // logSync runs after sensors are updated and before backgrounds are: an upload can finish then.
    @Test
    fun `image upload finishing during sync keeps the newer local background`() = runBlocking<Unit> {
        val sensor = denseSensor().copy(
            picture = CLOUD_PICTURE,
            subscription = denseSensor().subscription.copy(maxHistoryDays = 7),
        )
        val saved = stubSensor(sensor)
        whenever(requestExecutor.gotAnyImagesInSync(SYNC_SENSOR_ID)).thenReturn(false)
        whenever(firebaseInteractor.logSync(any(), any())) doAnswer {
            simulateCompletedUpload(saved)
            Unit
        }

        syncAndJoin()

        verify(firebaseInteractor, times(1)).logSync(any(), any())
        verifyBlocking(imageInteractor, never()) { downloadImage(anyOrNull(), anyOrNull()) }
        verify(sensorSettingsRepository, never())
            .updateSensorBackground(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        verify(sensorSettingsRepository, never()).setDefaultSensorBackground(anyOrNull(), anyOrNull())
        assertEquals(UPLOADED_FILE_URI, saved.userBackground)
        assertEquals(UPLOADED_GUID, saved.networkBackground)
        assertEquals(UPLOADED_TIMESTAMP, saved.backgroundTimestamp)
    }

    @Test
    fun `image upload finishing during sync is not reset by an empty cloud picture`() = runBlocking<Unit> {
        val sensor = denseSensor().copy(subscription = denseSensor().subscription.copy(maxHistoryDays = 7))
        val saved = stubSensor(sensor, localSettings().copy(imageUrl = "https://example.com/old.jpg"))
        whenever(firebaseInteractor.logSync(any(), any())) doAnswer {
            simulateCompletedUpload(saved)
            Unit
        }

        syncAndJoin()

        verify(sensorSettingsRepository, never())
            .updateSensorBackground(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        verify(sensorSettingsRepository, never()).setDefaultSensorBackground(anyOrNull(), anyOrNull())
        assertEquals(UPLOADED_FILE_URI, saved.userBackground)
        assertEquals(UPLOADED_GUID, saved.networkBackground)
    }

    @Test
    fun `image upload finishing during cloud image download keeps the newer local background`() = runBlocking<Unit> {
        val saved = stubSensor(denseSensor().copy(picture = CLOUD_PICTURE))
        whenever { imageInteractor.downloadImage(any(), eq(CLOUD_PICTURE)) } doAnswer {
            simulateCompletedUpload(saved)
            mock()
        }

        syncAndJoin()

        verifyBlocking(imageInteractor, times(1)) { downloadImage(any(), eq(CLOUD_PICTURE)) }
        verify(sensorSettingsRepository, never())
            .updateSensorBackground(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        assertEquals(UPLOADED_FILE_URI, saved.userBackground)
    }

    /** Mirrors the local state after a user photo is set and its cloud upload completes. */
    private fun simulateCompletedUpload(settings: SensorSettings) {
        settings.userBackground = UPLOADED_FILE_URI
        settings.networkBackground = UPLOADED_GUID
        settings.backgroundTimestamp = UPLOADED_TIMESTAMP
    }

    @Test
    fun `empty cloud picture preserves a local user background`() = runBlocking<Unit> {
        stubSensor(
            denseSensor(),
            localSettings().copy(userBackground = "file:///local-photo.jpg", imageUrl = "https://example.com/old.jpg"),
        )

        syncAndJoin()

        verify(sensorSettingsRepository).updateSensorBackground(
            sensorId = SYNC_SENSOR_ID,
            userBackground = "file:///local-photo.jpg",
            defaultBackground = 0,
            networkBackground = null,
            timestamp = 100L,
            imageUrl = "",
            )
        verify(sensorSettingsRepository, never()).setDefaultSensorBackground(anyOrNull(), anyOrNull())
    }

    @Test
    fun `image download failure restores a default and does not abort sync`() = runBlocking<Unit> {
        stubSensor(denseSensor().copy(picture = "https://example.com/cloud-image.jpg"))
        whenever { imageInteractor.downloadImage(any(), any()) }.thenAnswer { throw IOException("Image unavailable") }

        syncAndJoin()

        verifyBlocking(imageInteractor, times(1)) { downloadImage(any(), eq("https://example.com/cloud-image.jpg")) }
        verify(sensorSettingsRepository, times(1)).setDefaultSensorBackground(SYNC_SENSOR_ID, 0)
        assertSame(NetworkSyncEvent.Success, interactor.lastResult)
    }

    @Test
    fun `history is not requested without local sensor settings`() = runBlocking<Unit> {
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(null)

        interactor.syncSensorDataForPeriod(SYNC_SENSOR_ID, 24)

        verifyBlocking(networkInteractor, never()) { getSensorData(anyOrNull()) }
        verifyNoHistoryWrites()
    }

    @Test
    fun `recent history sync skips downloading the last minute again`() = runBlocking<Unit> {
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(localSettings().copy(
            networkHistoryLastSync = Date(),
        ))

        interactor.syncSensorDataForPeriod(SYNC_SENSOR_ID, 24)

        verifyBlocking(networkInteractor, never()) { getSensorData(anyOrNull()) }
        verifyNoHistoryWrites()
    }

    @Test
    fun `history request resumes one second after a newer local watermark`() = runBlocking<Unit> {
        val lastSync = Date(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(2))
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(localSettings().copy(
            networkHistoryLastSync = lastSync,
        ))

        interactor.syncSensorDataForPeriod(SYNC_SENSOR_ID, 24)

        verifyBlocking(networkInteractor, times(1)) { getSensorData(GetSensorDataRequest(
            sensor = SYNC_SENSOR_ID,
            since = Date(lastSync.time + 1_000L),
            sort = SortMode.ASCENDING,
            limit = 5_000,
            mode = SensorDataMode.MIXED,
            )) }
        verifyNoHistoryWrites()
    }

    @Test
    fun `old watermark does not extend the requested history window`() = runBlocking<Unit> {
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(localSettings().copy(
            networkHistoryLastSync = Date(0L),
        ))
        val before = System.currentTimeMillis()

        interactor.syncSensorDataForPeriod(SYNC_SENSOR_ID, 24)

        val request = argumentCaptor<GetSensorDataRequest>()
        verifyBlocking(networkInteractor, times(1)) { getSensorData(request.capture()) }
        val day = TimeUnit.HOURS.toMillis(24)
        assertTrue(requireNotNull(request.lastValue.since).time in (before - day)..(System.currentTimeMillis() - day))
        assertEquals(SortMode.ASCENDING, request.lastValue.sort)
        assertEquals(SensorDataMode.MIXED, request.lastValue.mode)
        assertEquals(5_000, request.lastValue.limit)
        assertNull(request.lastValue.until)
    }

    @Test
    fun `history pages advance from the maximum timestamp and are saved page by page`() = runBlocking<Unit> {
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(localSettings())
        whenever { networkInteractor.getSensorData(any()) }.thenReturn(historyResponse(measurement(30L), measurement(10L)),
            historyResponse(measurement(40L)),
            historyResponse())

        interactor.syncSensorDataForPeriod(SYNC_SENSOR_ID, 24)

        val requests = argumentCaptor<GetSensorDataRequest>()
        verifyBlocking(networkInteractor, times(2)) { getSensorData(requests.capture()) }
        assertEquals(Date(31_000L), requests.secondValue.since)
        val readings = argumentCaptor<List<TagSensorReading>>()
        verify(sensorHistoryRepository, times(2)).bulkInsert(eq(SYNC_SENSOR_ID), readings.capture())
        assertEquals(listOf(30_000L, 10_000L), readings.firstValue.map { it.createdAt.time })
        assertEquals(listOf(40_000L), readings.secondValue.map { it.createdAt.time })
        assertTrue(readings.allValues.flatten().all { it.ruuviTagId == SYNC_SENSOR_ID && it.rssi == -60 })
        val order = inOrder(sensorSettingsRepository)
        order.verify(sensorSettingsRepository).updateNetworkHistoryLastSync(SYNC_SENSOR_ID, Date(30_000L))
        order.verify(sensorSettingsRepository).updateNetworkHistoryLastSync(SYNC_SENSOR_ID, Date(40_000L))
    }

    @Test
    fun `a failed history page keeps the pages saved before it`() = runBlocking<Unit> {
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(localSettings())
        whenever { networkInteractor.getSensorData(any()) }
            .thenReturn(historyResponse(measurement(10L), measurement(20L)))
            .thenAnswer { throw IOException("Page unavailable") }

        val failure = runCatching { interactor.syncSensorDataForPeriod(SYNC_SENSOR_ID, 24) }

        assertTrue(failure.exceptionOrNull() is IOException)
        verify(sensorHistoryRepository, times(1)).bulkInsert(eq(SYNC_SENSOR_ID), argThat { size == 2 })
        verify(sensorSettingsRepository).updateNetworkHistoryLastSync(SYNC_SENSOR_ID, Date(20_000L))
    }

    @Test
    fun `history pagination stops once the newest point is within the last minute`() = runBlocking<Unit> {
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(localSettings())
        val now = System.currentTimeMillis() / 1000
        whenever { networkInteractor.getSensorData(any()) }.thenReturn(historyResponse(measurement(now - 10), measurement(now - 5)),
            historyResponse())

        interactor.syncSensorDataForPeriod(SYNC_SENSOR_ID, 24)

        verifyBlocking(networkInteractor, times(1)) { getSensorData(any()) }
        verify(sensorHistoryRepository, times(1)).bulkInsert(eq(SYNC_SENSOR_ID), argThat { size == 2 })
        verify(sensorSettingsRepository).updateNetworkHistoryLastSync(SYNC_SENSOR_ID, Date((now - 5) * 1000))
    }

    @Test
    fun `empty history page does not advance the watermark`() = runBlocking<Unit> {
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(localSettings())
        whenever { networkInteractor.getSensorData(any()) }.thenReturn(historyResponse())

        interactor.syncSensorDataForPeriod(SYNC_SENSOR_ID, 24)

        verifyBlocking(networkInteractor, times(1)) { getSensorData(any()) }
        verifyNoHistoryWrites()
    }

    @Test
    fun `malformed and legacy air measurements are excluded from history and its watermark`() = runBlocking<Unit> {
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(localSettings())
        whenever(decodeMeasurement.invoke(eq(SYNC_SENSOR_ID), eq("invalid"), any())).thenThrow(IllegalArgumentException("Invalid data"))
        whenever(decodeMeasurement.invoke(eq(SYNC_SENSOR_ID), eq("legacy-6"), any())).thenReturn(FoundRuuviTag(dataFormat = 0x06))
        whenever(decodeMeasurement.invoke(eq(SYNC_SENSOR_ID), eq("legacy-f0"), any())).thenReturn(FoundRuuviTag(dataFormat = 0xF0))
        whenever { networkInteractor.getSensorData(any()) }.thenReturn(historyResponse(
                measurement(10L),
                measurement(20L, data = ""),
                measurement(30L, data = "invalid"),
                measurement(40L, data = "legacy-6"),
                measurement(50L, data = "legacy-f0"),
            ),
            historyResponse())

        interactor.syncSensorDataForPeriod(SYNC_SENSOR_ID, 24)

        val readings = argumentCaptor<List<TagSensorReading>>()
        verify(sensorHistoryRepository, times(1)).bulkInsert(eq(SYNC_SENSOR_ID), readings.capture())
        assertEquals(listOf(Date(10_000L)), readings.lastValue.map { it.createdAt })
        verify(sensorSettingsRepository, times(1)).updateNetworkHistoryLastSync(SYNC_SENSOR_ID, Date(10_000L))
        verify(decodeMeasurement, never()).invoke(anyOrNull(), eq(""), anyOrNull())
    }

    @Test
    fun `undecodable history does not create an empty batch or update its watermark`() = runBlocking<Unit> {
        whenever(sensorSettingsRepository.getSensorSettings(SYNC_SENSOR_ID)).thenReturn(localSettings())
        whenever(decodeMeasurement.invoke(eq(SYNC_SENSOR_ID), eq("invalid"), any())).thenThrow(IllegalArgumentException("Invalid data"))
        whenever { networkInteractor.getSensorData(any()) }.thenReturn(historyResponse(measurement(10L, data = "invalid")),
            historyResponse())

        interactor.syncSensorDataForPeriod(SYNC_SENSOR_ID, 24)

        verifyNoHistoryWrites()
    }

    @Test
    fun `getSince preserves the requested sensor date and page size`() = runBlocking<Unit> {
        val since = Date(123_000L)
        val response = historyResponse()
        whenever { networkInteractor.getSensorData(any()) }.thenReturn(response)

        val result = interactor.getSince(SYNC_SENSOR_ID, since, 250)

        assertSame(response, result)
        verifyBlocking(networkInteractor, times(1)) { getSensorData(GetSensorDataRequest(
            sensor = SYNC_SENSOR_ID,
            since = since,
            sort = SortMode.ASCENDING,
            limit = 250,
            mode = SensorDataMode.MIXED,
            )) }
    }

    @Test
    fun `longer history login and account refresh retain latest values without a second history download`() = runBlocking<Unit> {
        whenever(progressiveHistory.enabled()).thenReturn(true)
        val sensor = subscribedSensor().copy(subscription = subscribedSensor().subscription.copy(maxHistoryDays = 1096),
            measurements = listOf(measurement(3L)))
        val settings = stubSensor(sensor)
        repeat(2) { syncAndJoin() }
        verifyBlocking(networkInteractor, never()) { getSensorData(any()) }
        verify(sensorSettingsRepository, never()).updateNetworkHistoryLastSync(any(), any())
        verify(tagRepository, times(2)).activateSensor(argThat { createdAt == Date(3_000L) })
        assertEquals(1096, settings.maxHistoryDays)
        verifyBlocking(subscriptionSyncInteractor, times(2)) { syncSubscriptionInfo() }
        verifyBlocking(applicationSettings, times(2)) { updateSettingsFromNetwork() }
    }

    @Test
    fun `disabling longer history keeps main on-demand loading without restoring login backfill`() = runBlocking<Unit> {
        whenever(progressiveHistory.enabled()).thenReturn(true)
        stubSensor(subscribedSensor())
        syncAndJoin()
        whenever(progressiveHistory.enabled()).thenReturn(false)
        syncAndJoin()
        verifyBlocking(networkInteractor, never()) { getSensorData(any()) }
        assertTrue(syncHistory())
        verifyBlocking(networkInteractor, times(1)) { getSensorData(any()) }
    }

    @Test
    fun `longer history free plan keeps latest readings locally without cloud backfill`() = runBlocking<Unit> {
        whenever(progressiveHistory.enabled()).thenReturn(true)
        stubSensor(denseSensor().copy(measurements = listOf(measurement(3L))))
        syncAndJoin()
        verify(sensorHistoryRepository, times(1)).bulkInsert(eq(SYNC_SENSOR_ID), argThat { single().createdAt == Date(3_000L) })
        verifyBlocking(networkInteractor, never()) { getSensorData(any()) }
        verify(sensorSettingsRepository, never()).updateNetworkHistoryLastSync(any(), any())
    }

    @Test
    fun `an allowance the server did not send is stored as unknown and only an explicit zero as the free plan`() = runBlocking<Unit> {
        // Parsed as the API client parses it: Gson leaves an omitted or null primitive at zero.
        fun parsed(allowance: String) = com.google.gson.Gson().fromJson("""{"sensor":"$SYNC_SENSOR_ID","owner":"$SYNC_USER_EMAIL",
            "name":"Cloud sensor","picture":"","public":false,"canShare":true,"offsetTemperature":0,"offsetHumidity":0,
            "offsetPressure":0,"measurements":[],"alerts":[],"lastUpdated":200,"sharedTo":[],"sharedToPending":[],
            "subscription":{"maxResolutionMinutes":1,"emailAlertAllowed":true,"pushAlertAllowed":true,"subscriptionName":"pro"$allowance}}""",
            SensorsDenseInfo::class.java)
        for ((allowance, expected) in listOf("" to null, ""","maxHistoryDays":null""" to null, ""","maxHistoryDays":-1""" to null,
            ""","maxHistoryDays":"0"""" to null, ""","maxHistoryDays":0.5""" to null,
            ""","maxHistoryDays":2147483648""" to null, ""","maxHistoryDays":true""" to null,
            ""","maxHistoryDays":{}""" to null, ""","maxHistoryDays":0""" to 0, ""","maxHistoryDays":731""" to 731)) {
            // Stored as a paid plan: retention would cut it to ten days on a zero.
            val settings = stubSensor(parsed(allowance), localSettings().copy(maxHistoryDays = 92))
            syncAndJoin()
            assertEquals(allowance, expected, settings.maxHistoryDays)
            // Metadata-only updates must preserve the allowance committed by its ordered writer.
            val newer = spy(localSettings().copy(maxHistoryDays = 92))
            doReturn(true).whenever(newer).update()
            newer.updateFromNetwork(parsed(allowance))
            assertEquals(allowance, 92, newer.maxHistoryDays)
        }
    }

    @Test fun `delayed account response preserves the plan already refreshed by the graph`() = runBlocking {
        val response = denseSensor().copy(lastUpdated = 500)
        val saved = stubSensor(response, localSettings().copy(maxHistoryDays = 92))
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        whenever(networkInteractor.getSensorDenseLastData(any())) doSuspendableAnswer {
            started.complete(Unit); release.await(); denseResponse(response)
        }
        val sync = interactor.syncNetworkData()
        withTimeout(5000) { started.await() }
        com.ruuvi.station.history.HistoryAllowanceUpdates.begin().use { newer ->
            newer.apply(SYNC_SENSOR_ID) { fresh -> assertTrue(fresh); saved.maxHistoryDays = 1096 }
        }
        release.complete(Unit); withTimeout(5000) { sync.join() }
        assertSame(NetworkSyncEvent.Success, interactor.lastResult)
        assertEquals(1096, saved.maxHistoryDays)
        assertEquals(500, saved.lastUpdated)
        verify(progressiveHistory).schedulePruning()
        verifyBlocking(progressiveHistory, never()) { pruneCache(any()) }
    }

    private suspend fun syncAndJoin(expectSuccess: Boolean = true) {
        val job = interactor.syncNetworkData()
        try {
            withTimeout(TIMEOUT.milliseconds) { job.join() }
        } finally {
            job.cancelAndJoin()
        }
        if (expectSuccess) {
            assertSame(
                (interactor.lastResult as? NetworkSyncEvent.Error)?.message,
                NetworkSyncEvent.Success,
                interactor.lastResult,
            )
            assertFalse(interactor.syncInProgressFlow.value)
        }
    }

    private suspend fun syncHistory(): Boolean =
        withTimeout(TIMEOUT.milliseconds) { interactor.syncSensorHistory(SYNC_SENSOR_ID) }

    private fun subscribedSensor() = denseSensor().copy(
        subscription = denseSensor().subscription.copy(maxHistoryDays = 7),
        measurements = listOf(measurement(1L)),
    )

    private fun assertFailedSync(message: String) {
        assertEquals(message, (interactor.lastResult as? NetworkSyncEvent.Error)?.message)
        assertFalse(interactor.syncInProgressFlow.value)
        verify(preferencesRepository, never()).setLastSyncDate(anyOrNull())
    }

    private fun verifyNoHistoryWrites() {
        verify(sensorHistoryRepository, never()).bulkInsert(anyOrNull(), anyOrNull())
        verify(sensorSettingsRepository, never()).updateNetworkHistoryLastSync(anyOrNull(), anyOrNull())
    }

    private fun stubSensor(sensor: SensorsDenseInfo, local: SensorSettings = localSettings()): SensorSettings {
        val saved = spy(local)
        // doReturn: stubbing a spy with whenever would run the real database update.
        doReturn(true).whenever(saved).update()
        whenever(sensorSettingsRepository.getSensorSettingsOrCreate(sensor.sensor)).thenReturn(saved)
        whenever(sensorSettingsRepository.getSensorSettings(sensor.sensor)).thenReturn(saved)
        whenever { networkInteractor.getSensorDenseLastData(any()) }.thenReturn(denseResponse(sensor))
        return saved
    }

    private fun localSettings() = SensorSettings(
        id = SYNC_SENSOR_ID,
        owner = SYNC_USER_EMAIL,
        networkSensor = true,
        canShare = true,
        subscriptionName = "free",
        name = "Local sensor",
        lastUpdated = 100L,
    )

    private fun cloudSensorSettings(timestamp: Long) = CloudSensorSettings(
        displayOrder = "humidity,temperature",
        defaultDisplayOrder = "false",
        displayOrder_lastUpdated = timestamp,
        defaultDisplayOrder_lastUpdated = timestamp,
        description = "Cloud description",
        description_lastUpdated = timestamp,
    )

    private fun measurement(timestamp: Long, data: String = "valid", rssi: Int = -60) = SensorDataMeasurementResponse(
        coordinates = "",
        gwmac = "",
        data = data,
        timestamp = timestamp,
        rssi = rssi,
    )

    private fun historyResponse(vararg measurements: SensorDataMeasurementResponse): GetSensorDataResponse =
        RuuviNetworkResponse(
            result = RuuviNetworkResponse.successResult,
            error = "",
            data = GetSensorDataResponseBody(
                sensor = SYNC_SENSOR_ID,
                offsetTemperature = 0.0,
                offsetHumidity = 0.0,
                offsetPressure = 0.0,
                total = measurements.size,
                measurements = measurements.toList(),
            ),
            code = null,
        )

    companion object {
        private const val TIMEOUT = 5_000L
        private const val CLOUD_PICTURE = "https://example.com/images/cloud-guid.jpg"
        private const val CLOUD_FILE_URI = "file:///cloud-guid.jpg"
        private const val CLOUD_IMAGE_FILENAME = "cloud-image.jpg"
        private const val UPLOADED_FILE_URI = "file:///uploaded-photo.jpg"
        private const val UPLOADED_GUID = "uploaded-guid"
        private const val UPLOADED_TIMESTAMP = 500L
    }
}
