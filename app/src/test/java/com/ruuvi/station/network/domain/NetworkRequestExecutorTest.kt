package com.ruuvi.station.network.domain

import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.ruuvi.station.app.ui.UiText
import com.ruuvi.station.database.domain.NetworkRequestRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.model.NetworkRequestStatus
import com.ruuvi.station.database.model.NetworkRequestType
import com.ruuvi.station.database.tables.NetworkRequest
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.network.data.NetworkTokenInfo
import com.ruuvi.station.network.data.request.SetAlertRequest
import com.ruuvi.station.network.data.request.UnclaimSensorRequest
import com.ruuvi.station.network.data.request.UnshareSensorRequest
import com.ruuvi.station.network.data.request.UpdateSensorRequest
import com.ruuvi.station.network.data.request.UpdateSensorSettingRequest
import com.ruuvi.station.network.data.request.UpdateUserSettingRequest
import com.ruuvi.station.network.data.request.UploadImageRequest
import com.ruuvi.station.network.data.requestWrappers.UploadImageRequestWrapper
import com.ruuvi.station.network.data.response.RuuviNetworkResponse
import com.ruuvi.station.network.data.response.UploadImageResponseBody
import com.ruuvi.station.network.domain.NetworkRequestExecutor.NetworkJobManager
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atMost
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import java.io.IOException
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

class NetworkRequestExecutorTest {
    private val tokenRepository = mock<NetworkTokenRepository>()
    private val networkRepository = mock<RuuviNetworkRepository>()
    private val requestRepository = mock<NetworkRequestRepository>()
    private val sensorSettingsRepository = mock<SensorSettingsRepository>()
    private val jobManager = NetworkJobManager()
    private var crashlytics: () -> FirebaseCrashlytics = FirebaseCrashlytics::getInstance
    private val executor = NetworkRequestExecutor(
        tokenRepository,
        networkRepository,
        requestRepository,
        sensorSettingsRepository,
        jobManager,
        crashlytics = { crashlytics() },
    )

    @Before
    fun setUp() {
        whenever(tokenRepository.getTokenInfo()).thenReturn(NetworkTokenInfo("owner@example.com", TOKEN))
        whenever(requestRepository.startExecuting(any())).thenReturn(true)
        whenever(requestRepository.getScheduledRequests()).thenReturn(emptyList())
        whenever(requestRepository.getSimilar(any())).thenReturn(emptyList())
    }

    @After
    fun cancelOutstandingJobs() = runBlocking {
        withTimeout(TIMEOUT) { executor.cancelAndJoinExecutingRequests() }
    }

    @Test
    fun `scheduled requests deserialize and route every request type in queue order`() = runBlocking<Unit> {
        val unclaim = UnclaimSensorRequest(SENSOR_ID, deleteData = true)
        val update = UpdateSensorRequest(
            sensor = SENSOR_ID,
            name = "Kitchen",
            public = true,
            offsetTemperature = 1.25,
            offsetHumidity = -2.0,
            offsetPressure = 3.5,
            timestamp = 123L,
        )
        val upload = imageRequest()
        val settings = UpdateUserSettingRequest("temperatureUnit", "fahrenheit", timestamp = 124L)
        val unshare = UnshareSensorRequest("guest@example.com", SENSOR_ID)
        val reset = UploadImageRequest.getResetImageRequest(SENSOR_ID)
        val alert = SetAlertRequest(SENSOR_ID, "temperature", -5.0, 30.0, true, "Too warm", 125L)
        val sensorSettings = UpdateSensorSettingRequest(
            SENSOR_ID,
            listOf("description", "displayOrder"),
            listOf("Kitchen sensor", "temperature,humidity"),
            timestamp = 126L,
        )
        val requests = listOf(
            queuedRequest(1, NetworkRequestType.UNCLAIM, unclaim),
            queuedRequest(2, NetworkRequestType.UPDATE_SENSOR, update),
            queuedRequest(3, NetworkRequestType.UPLOAD_IMAGE, upload),
            queuedRequest(4, NetworkRequestType.SETTINGS, settings),
            queuedRequest(5, NetworkRequestType.UNSHARE, unshare),
            queuedRequest(6, NetworkRequestType.RESET_IMAGE, reset),
            queuedRequest(7, NetworkRequestType.SET_ALERT, alert),
            queuedRequest(8, NetworkRequestType.SENSOR_SETTINGS, sensorSettings),
        )
        whenever(requestRepository.getScheduledRequests()).thenReturn(requests)
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(currentBackground())
        whenever { networkRepository.unclaimSensor(unclaim, TOKEN) }.thenReturn(response())
        whenever { networkRepository.updateSensor(update, TOKEN) }.thenReturn(response())
        whenever { networkRepository.uploadImage(IMAGE_FILENAME, upload.request, TOKEN) }
            .thenReturn(response(UploadImageResponseBody(uploadURL = "", guid = "uploaded-guid")))
        whenever { networkRepository.updateUserSettings(settings, TOKEN) }.thenReturn(response())
        whenever { networkRepository.unshareSensor(unshare, TOKEN) }.thenReturn(response())
        whenever { networkRepository.resetImage(reset, TOKEN) }.thenReturn(response())
        whenever { networkRepository.setAlert(alert, TOKEN) }.thenReturn(response())
        whenever { networkRepository.updateSensorSettings(sensorSettings, TOKEN) }.thenReturn(response())

        executeScheduled()

        inOrder(networkRepository) {
            verifyBlocking(networkRepository) { unclaimSensor(unclaim, TOKEN) }
            verifyBlocking(networkRepository) { updateSensor(update, TOKEN) }
            verifyBlocking(networkRepository) { uploadImage(IMAGE_FILENAME, upload.request, TOKEN) }
            verifyBlocking(networkRepository) { updateUserSettings(settings, TOKEN) }
            verifyBlocking(networkRepository) { unshareSensor(unshare, TOKEN) }
            verifyBlocking(networkRepository) { resetImage(reset, TOKEN) }
            verifyBlocking(networkRepository) { setAlert(alert, TOKEN) }
            verifyBlocking(networkRepository) { updateSensorSettings(sensorSettings, TOKEN) }
        }
        verifyNoMoreInteractions(networkRepository)
        requests.forEach { request ->
            inOrder(requestRepository) {
                verify(requestRepository).startExecuting(request)
                verify(requestRepository).disableRequest(request, NetworkRequestStatus.SUCCESS)
            }
            verify(requestRepository, times(1)).startExecuting(request)
            verifyTerminal(request, NetworkRequestStatus.SUCCESS)
            assertFalse(jobManager.isJobRunning(request.id))
        }
        inOrder(sensorSettingsRepository) {
            verify(sensorSettingsRepository).getSensorSettings(SENSOR_ID)
            verify(sensorSettingsRepository).updateNetworkBackground(SENSOR_ID, "uploaded-guid", null)
        }
        verifyNoMoreInteractions(sensorSettingsRepository)
    }

    @Test
    fun `empty schedule does not acquire a token or start network work`() = runBlocking<Unit> {
        executeScheduled()

        verifyNoInteractions(tokenRepository)
        verifyNoInteractions(networkRepository)
        verifyNoInteractions(sensorSettingsRepository)
        verify(requestRepository, never()).startExecuting(anyOrNull())
    }

    @Test
    fun `request rejected by the repository is not executed or marked failed`() = runBlocking<Unit> {
        val request = queuedRequest()
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(request))
        whenever(requestRepository.startExecuting(request)).thenReturn(false)

        executeScheduled()

        verify(requestRepository, times(1)).startExecuting(request)
        verify(requestRepository, never()).disableRequest(anyOrNull(), anyOrNull())
        verify(requestRepository, never()).registerFailedAttempt(anyOrNull())
        verify(tokenRepository, times(1)).getTokenInfo()
        verifyNoInteractions(networkRepository)
    }

    @Test
    fun `another scheduler pass does not duplicate an already running request`() = runBlocking<Unit> {
        val request = queuedRequest()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(request))
        whenever { networkRepository.unclaimSensor(any(), eq(TOKEN)) } doSuspendableAnswer {
            started.complete(Unit)
            release.await()
            response()
        }

        withTimeout(TIMEOUT.milliseconds) {
            val execution = launch { executor.executeScheduledRequests() }
            try {
                started.await()
                assertTrue(jobManager.isJobRunning(request.id))

                executor.executeScheduledRequests()

                verify(requestRepository, times(1)).startExecuting(request)
                verifyBlocking(networkRepository, times(1)) { unclaimSensor(any(), eq(TOKEN)) }
                verify(requestRepository, never()).disableRequest(anyOrNull(), anyOrNull())
                verify(requestRepository, never()).registerFailedAttempt(anyOrNull())

                release.complete(Unit)
                execution.join()
                verifyTerminal(request, NetworkRequestStatus.SUCCESS)
                assertFalse(jobManager.isJobRunning(request.id))
            } finally {
                release.complete(Unit)
                execution.cancel()
            }
        }
    }

    @Test
    fun `concurrent scheduler passes claim and execute a request only once`() = runBlocking<Unit> {
        val request = queuedRequest()
        val callersReady = CountDownLatch(2)
        val firstClaimEntered = CountDownLatch(1)
        val releaseFirstClaim = CountDownLatch(1)
        val firstClaim = AtomicBoolean(true)
        val requestIsReady = AtomicBoolean(true)
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(request))
        whenever(requestRepository.startExecuting(request)) doAnswer {
            val wasReady = requestIsReady.get()
            if (firstClaim.compareAndSet(true, false)) {
                firstClaimEntered.countDown()
                releaseFirstClaim.await()
            }
            requestIsReady.set(false)
            wasReady
        }
        whenever { networkRepository.unclaimSensor(any(), eq(TOKEN)) }.thenReturn(response())

        try {
            withTimeout(TIMEOUT.milliseconds) {
                val executions = List(2) {
                    async(Dispatchers.Default) {
                        callersReady.countDown()
                        executor.executeScheduledRequests()
                    }
                }
                callersReady.await()
                firstClaimEntered.await()
                releaseFirstClaim.countDown()
                executions.awaitAll()
            }
        } finally {
            releaseFirstClaim.countDown()
        }

        verify(requestRepository, atLeastOnce()).startExecuting(request)
        verify(requestRepository, atMost(2)).startExecuting(request)
        verifyBlocking(networkRepository, times(1)) { unclaimSensor(any(), eq(TOKEN)) }
        verifyTerminal(request, NetworkRequestStatus.SUCCESS)
    }

    @Test
    fun `conflict is terminal rather than a retryable failure`() = runBlocking<Unit> {
        val request = queuedRequest()
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(request))
        whenever { networkRepository.unclaimSensor(any(), eq(TOKEN)) }
            .thenReturn(response(result = RuuviNetworkResponse.errorResult, code = "ER_CONFLICT"))

        executeScheduled()

        verifyTerminal(request, NetworkRequestStatus.CONFLICT)
    }

    @Test
    fun `non-conflict error is retryable`() = runBlocking<Unit> {
        val request = queuedRequest()
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(request))
        whenever { networkRepository.unclaimSensor(any(), eq(TOKEN)) }
            .thenReturn(response(result = RuuviNetworkResponse.errorResult, code = "ER_UNAVAILABLE"))

        executeScheduled()

        verifyRetry(request)
    }

    @Test
    fun `null response is retryable`() = runBlocking<Unit> {
        val request = queuedRequest()
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(request))
        whenever { networkRepository.unclaimSensor(any(), eq(TOKEN)) }.thenReturn(null)

        executeScheduled()

        verifyRetry(request)
    }

    @Test
    fun `network exception is retryable and does not stop later scheduled requests`() = runBlocking<Unit> {
        val failedPayload = UnclaimSensorRequest(SENSOR_ID)
        val nextPayload = UnclaimSensorRequest("11:22:33:44:55:66")
        val failed = queuedRequest(1, payload = failedPayload)
        val next = queuedRequest(2, payload = nextPayload)
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(failed, next))
        whenever { networkRepository.unclaimSensor(failedPayload, TOKEN) }.thenAnswer { throw IOException("Offline") }
        whenever { networkRepository.unclaimSensor(nextPayload, TOKEN) }.thenReturn(response())

        executeScheduled()

        verifyRetry(failed)
        verifyTerminal(next, NetworkRequestStatus.SUCCESS)
        inOrder(networkRepository) {
            verifyBlocking(networkRepository) { unclaimSensor(failedPayload, TOKEN) }
            verifyBlocking(networkRepository) { unclaimSensor(nextPayload, TOKEN) }
        }
        verifyNoMoreInteractions(networkRepository)
    }

    @Test
    fun `completed failed job can be retried successfully by a later scheduler pass`() = runBlocking<Unit> {
        val request = queuedRequest()
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(request))
        whenever { networkRepository.unclaimSensor(any(), eq(TOKEN)) }.thenReturn(response(result = RuuviNetworkResponse.errorResult),
            response())

        executeScheduled()
        verifyRetry(request)
        assertFalse(jobManager.isJobRunning(request.id))

        executeScheduled()

        verifyBlocking(networkRepository, atLeastOnce()) { unclaimSensor(any(), eq(TOKEN)) }
        verifyBlocking(networkRepository, atMost(2)) { unclaimSensor(any(), eq(TOKEN)) }
        verify(requestRepository, atLeastOnce()).startExecuting(request)
        verify(requestRepository, atMost(2)).startExecuting(request)
        verify(requestRepository, times(1)).registerFailedAttempt(request)
        verify(requestRepository, times(1)).disableRequest(request, NetworkRequestStatus.SUCCESS)
        assertFalse(jobManager.isJobRunning(request.id))
    }

    @Test
    fun `malformed JSON is terminal and does not stop later scheduled requests`() = runBlocking<Unit> {
        val malformed = queuedRequest(1).copy(requestData = "{\"sensor\":")
        val next = queuedRequest(2)
        val crashlytics = mock<FirebaseCrashlytics>()
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(malformed, next))
        whenever { networkRepository.unclaimSensor(any(), eq(TOKEN)) }.thenReturn(response())
        this@NetworkRequestExecutorTest.crashlytics = { crashlytics }

        executeScheduled()

        verifyTerminal(malformed, NetworkRequestStatus.PARSE_FAIL)
        verifyTerminal(next, NetworkRequestStatus.SUCCESS)
        verifyBlocking(networkRepository, times(1)) { unclaimSensor(any(), eq(TOKEN)) }
        verify(crashlytics, times(1)).recordException(any())
    }

    @Test
    fun `null and empty JSON payloads are terminal parse failures without network calls`() = runBlocking<Unit> {
        val requests = listOf(
            queuedRequest(1).copy(requestData = "null"),
            queuedRequest(2).copy(requestData = ""),
        )
        whenever(requestRepository.getScheduledRequests()).thenReturn(requests)

        executeScheduled()

        requests.forEach { verifyTerminal(it, NetworkRequestStatus.PARSE_FAIL) }
        verifyNoInteractions(networkRepository)
    }

    @Test
    fun `missing token leaves scheduled request ready without sending it`() = runBlocking<Unit> {
        val request = queuedRequest()
        whenever(tokenRepository.getTokenInfo()).thenReturn(null)
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(request))

        executeScheduled()

        verify(tokenRepository, times(1)).getTokenInfo()
        verify(requestRepository, never()).startExecuting(request)
        verify(requestRepository, never()).disableRequest(anyOrNull(), anyOrNull())
        verify(requestRepository, never()).registerFailedAttempt(anyOrNull())
        verifyNoInteractions(networkRepository)
        verifyNoInteractions(sensorSettingsRepository)
    }

    @Test
    fun `queued registration cancels similar jobs before disabling and saving without execution`() = runBlocking<Unit> {
        val replacement = queuedRequest(3)
        val similar = listOf(queuedRequest(1), queuedRequest(2))
        val oldJobs = similar.map { request -> Job().also { jobManager.registerJob(request.id, it) } }
        val unrelated = Job()
        jobManager.registerJob(99, unrelated)
        whenever(requestRepository.getSimilar(replacement)).thenReturn(similar)
        whenever(requestRepository.disableSimilar(replacement)) doAnswer {
            assertTrue(oldJobs.all { it.isCancelled })
        }

        val registration = executor.registerRequest(replacement, executeNow = false)
        withTimeout(TIMEOUT.milliseconds) { registration.join() }

        assertFalse(registration.isCancelled)
        assertTrue(oldJobs.all { it.isCompleted })
        assertTrue(unrelated.isActive)
        inOrder(requestRepository) {
            verify(requestRepository).getSimilar(replacement)
            verify(requestRepository).disableSimilar(replacement)
            verify(requestRepository).saveRequest(replacement)
        }
        verifyNoMoreInteractions(requestRepository)
        verifyNoInteractions(tokenRepository)
        verifyNoInteractions(networkRepository)
    }

    @Test
    fun `queued registration is rejected while cancellation cleanup is in progress`() = runBlocking<Unit> {
        val request = queuedRequest()
        val cleanupStarted = CompletableDeferred<Unit>()
        val releaseCleanup = CompletableDeferred<Unit>()
        val cancellation = async {
            executor.cancelAndJoinExecutingRequests {
                cleanupStarted.complete(Unit)
                releaseCleanup.await()
            }
        }

        try {
            withTimeout(TIMEOUT.milliseconds) { cleanupStarted.await() }

            val registration = executor.registerRequest(request, executeNow = false)
            withTimeout(TIMEOUT.milliseconds) { registration.join() }

            verify(requestRepository, never()).getSimilar(request)
            verify(requestRepository, never()).saveRequest(request)
        } finally {
            releaseCleanup.complete(Unit)
            withTimeout(TIMEOUT.milliseconds) { cancellation.await() }
        }
    }

    @Test
    fun `status registration saves then reports progress and success`() = runBlocking<Unit> {
        val request = queuedRequest()
        whenever { networkRepository.unclaimSensor(any(), eq(TOKEN)) }.thenReturn(response())

        val statuses = collectStatuses(request)

        assertEquals(listOf(OperationStatus.InProgress, OperationStatus.Success), statuses)
        inOrder(requestRepository) {
            verify(requestRepository).getSimilar(request)
            verify(requestRepository).disableSimilar(request)
            verify(requestRepository).saveRequest(request)
            verify(requestRepository).startExecuting(request)
            verify(requestRepository).disableRequest(request, NetworkRequestStatus.SUCCESS)
        }
        verifyNoMoreInteractions(requestRepository)
        verifyBlocking(networkRepository, times(1)) { unclaimSensor(any(), eq(TOKEN)) }
    }

    @Test
    fun `status registration reports progress and failure for a retryable response`() = runBlocking<Unit> {
        val request = queuedRequest()
        whenever { networkRepository.unclaimSensor(any(), eq(TOKEN)) }.thenReturn(response(result = RuuviNetworkResponse.errorResult))

        val statuses = collectStatuses(request)

        assertEquals(
            listOf(OperationStatus.InProgress, OperationStatus.Fail(UiText.EmptyString)),
            statuses,
        )
        verifyRetry(request)
    }

    @Test
    fun `status registration reports failure without sending work when start is rejected`() = runBlocking<Unit> {
        val request = queuedRequest()
        whenever(requestRepository.startExecuting(request)).thenReturn(false)

        val statuses = collectStatuses(request)

        assertEquals(
            listOf(OperationStatus.InProgress, OperationStatus.Fail(UiText.EmptyString)),
            statuses,
        )
        verify(requestRepository, times(1)).saveRequest(request)
        verify(requestRepository, never()).registerFailedAttempt(anyOrNull())
        verify(requestRepository, never()).disableRequest(anyOrNull(), anyOrNull())
        verifyNoInteractions(networkRepository)
    }

    @Test
    fun `cancelling executing requests waits for network cancellation and does not report success`() = runBlocking<Unit> {
        val request = queuedRequest()
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(request))
        whenever { networkRepository.unclaimSensor(any(), eq(TOKEN)) } doSuspendableAnswer {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }

        withTimeout(TIMEOUT.milliseconds) {
            val execution = launch { executor.executeScheduledRequests() }
            started.await()

            executor.cancelAndJoinExecutingRequests()

            assertTrue(stopped.isCompleted)
            assertFalse(jobManager.isJobRunning(request.id))
            execution.join()
        }
        verifyRetry(request)
        verifyBlocking(networkRepository, times(1)) { unclaimSensor(any(), eq(TOKEN)) }
    }

    @Test
    fun `upload for missing sensor settings is retired without network or background writes`() = runBlocking<Unit> {
        verifyStaleUploadSkipped(null)
    }

    @Test
    fun `upload replaced by a default background is retired without network or background writes`() = runBlocking<Unit> {
        verifyStaleUploadSkipped(SensorSettings(id = SENSOR_ID, defaultBackground = 2))
    }

    @Test
    fun `upload replaced by another user image is retired without network or background writes`() = runBlocking<Unit> {
        verifyStaleUploadSkipped(SensorSettings(id = SENSOR_ID, userBackground = "newer-image.jpg"))
    }

    @Test
    fun `successful uploads without a guid preserve the stored network background`() = runBlocking<Unit> {
        val upload = imageRequest()
        val requests = listOf(
            queuedRequest(1, NetworkRequestType.UPLOAD_IMAGE, upload),
            queuedRequest(2, NetworkRequestType.UPLOAD_IMAGE, upload),
        )
        whenever(requestRepository.getScheduledRequests()).thenReturn(requests)
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(currentBackground())
        whenever { networkRepository.uploadImage(IMAGE_FILENAME, upload.request, TOKEN) }.thenReturn(response(),
            response(UploadImageResponseBody(uploadURL = "", guid = "")))

        executeScheduled()

        requests.forEach { verifyTerminal(it, NetworkRequestStatus.SUCCESS) }
        verifyBlocking(networkRepository, times(2)) { uploadImage(IMAGE_FILENAME, upload.request, TOKEN) }
        verify(sensorSettingsRepository, never()).updateNetworkBackground(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `failed upload is retryable and does not apply a guid from an error response`() = runBlocking<Unit> {
        val upload = imageRequest()
        val request = queuedRequest(type = NetworkRequestType.UPLOAD_IMAGE, payload = upload)
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(request))
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(currentBackground())
        whenever { networkRepository.uploadImage(IMAGE_FILENAME, upload.request, TOKEN) }.thenReturn(response(
            data = UploadImageResponseBody(uploadURL = "", guid = "must-not-be-saved"),
            result = RuuviNetworkResponse.errorResult,
        ))

        executeScheduled()

        verifyRetry(request)
        verify(sensorSettingsRepository, never()).updateNetworkBackground(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `image sync lookup is restricted to active uploads for the requested sensor`() {
        val otherSensor = "11:22:33:44:55:66"
        val upload = queuedRequest(type = NetworkRequestType.UPLOAD_IMAGE, payload = imageRequest())
        whenever(requestRepository.getActiveRequestsForKeyType(SENSOR_ID, NetworkRequestType.UPLOAD_IMAGE)).thenReturn(listOf(upload))
        whenever(requestRepository.getActiveRequestsForKeyType(otherSensor, NetworkRequestType.UPLOAD_IMAGE)).thenReturn(emptyList())

        assertTrue(executor.gotAnyImagesInSync(SENSOR_ID))
        assertFalse(executor.gotAnyImagesInSync(otherSensor))

        inOrder(requestRepository) {
            verify(requestRepository).getActiveRequestsForKeyType(SENSOR_ID, NetworkRequestType.UPLOAD_IMAGE)
            verify(requestRepository).getActiveRequestsForKeyType(otherSensor, NetworkRequestType.UPLOAD_IMAGE)
        }
        verifyNoMoreInteractions(requestRepository)
        verifyNoInteractions(networkRepository)
    }

    @Test
    fun `settings query distinguishes user settings from all other scheduled types`() {
        val nonSettingsRequests = NetworkRequestType.entries
            .filter { it != NetworkRequestType.SETTINGS }
            .mapIndexed { index, type -> queuedRequest(index + 1, type) }
        whenever(requestRepository.getScheduledRequests()).thenReturn(emptyList(),
            nonSettingsRequests,
            nonSettingsRequests + queuedRequest(99, NetworkRequestType.SETTINGS))

        assertFalse(executor.anySettingsRequests())
        assertFalse(executor.anySettingsRequests())
        assertTrue(executor.anySettingsRequests())

        verify(requestRepository, times(3)).getScheduledRequests()
        verify(requestRepository, never()).startExecuting(anyOrNull())
        verifyNoInteractions(networkRepository)
    }

    private suspend fun executeScheduled() {
        withTimeout(TIMEOUT.milliseconds) { executor.executeScheduledRequests() }
    }

    private suspend fun collectStatuses(request: NetworkRequest): List<OperationStatus> =
        withTimeout(TIMEOUT.milliseconds) { executor.registerRequestWithStatus(request).take(2).toList() }

    private suspend fun verifyStaleUploadSkipped(settings: SensorSettings?) {
        val request = queuedRequest(type = NetworkRequestType.UPLOAD_IMAGE, payload = imageRequest())
        whenever(requestRepository.getScheduledRequests()).thenReturn(listOf(request))
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(settings)

        executeScheduled()

        verifyTerminal(request, NetworkRequestStatus.SUCCESS)
        verifyNoInteractions(networkRepository)
        verify(sensorSettingsRepository, times(1)).getSensorSettings(SENSOR_ID)
        verify(sensorSettingsRepository, never()).updateNetworkBackground(anyOrNull(), anyOrNull(), anyOrNull())
    }

    private fun verifyTerminal(request: NetworkRequest, status: NetworkRequestStatus) {
        verify(requestRepository, times(1)).disableRequest(request, status)
        verify(requestRepository, times(1)).disableRequest(eq(request), any())
        verify(requestRepository, never()).registerFailedAttempt(request)
    }

    private fun verifyRetry(request: NetworkRequest) {
        verify(requestRepository, times(1)).registerFailedAttempt(request)
        verify(requestRepository, never()).disableRequest(eq(request), anyOrNull())
    }

    private fun queuedRequest(
        id: Int = 1,
        type: NetworkRequestType = NetworkRequestType.UNCLAIM,
        payload: Any = UnclaimSensorRequest(SENSOR_ID, deleteData = true),
    ) = NetworkRequest(type, SENSOR_ID, payload).apply {
        this.id = id
        requestDate = Date(0L)
    }

    private fun imageRequest() = UploadImageRequestWrapper(IMAGE_FILENAME, UploadImageRequest(SENSOR_ID))

    private fun currentBackground() = SensorSettings(
        id = SENSOR_ID,
        userBackground = IMAGE_FILENAME,
        networkBackground = "previous-guid",
    )

    private fun <T> response(
        data: T? = null,
        result: String = RuuviNetworkResponse.successResult,
        code: String? = null,
    ) = RuuviNetworkResponse(
        result = result,
        error = if (result == RuuviNetworkResponse.errorResult) "Unavailable" else "",
        data = data,
        code = code,
    )

    companion object {
        private const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
        private const val TOKEN = "executor-test-token"
        private const val IMAGE_FILENAME = "user-background.jpg"
        private const val TIMEOUT = 5_000L
    }
}
