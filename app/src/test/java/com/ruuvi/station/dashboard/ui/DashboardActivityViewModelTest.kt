package com.ruuvi.station.dashboard.ui

import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.dashboard.DashboardTapAction
import com.ruuvi.station.dashboard.DashboardType
import com.ruuvi.station.dashboard.domain.DashboardSensorLink
import com.ruuvi.station.network.data.response.MarketingConsentResponseBody
import com.ruuvi.station.network.data.response.MarketingConsentStatus
import com.ruuvi.station.network.domain.MarketingConsentInteractor
import com.ruuvi.station.network.domain.RuuviNetworkInteractor
import com.ruuvi.station.tag.domain.TagInteractor
import com.ruuvi.station.tag.domain.ruuviTagPreview
import com.ruuvi.station.tag.domain.sensorMeasurementsPreview
import com.ruuvi.station.tagdetails.ui.SensorCardOpenType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever
import java.io.IOException
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardActivityViewModelTest {
    private val tagInteractor = mock<TagInteractor>()
    private val preferencesRepository = mock<PreferencesRepository>()
    private val dispatcher = StandardTestDispatcher()
    private val networkInteractor = mock<RuuviNetworkInteractor>()
    private val marketingConsentInteractor = mock<MarketingConsentInteractor>()
    private var sensors = listOf(sensor())
    private var timeoutSeconds = 60L

    private val viewModel by lazy {
        DashboardActivityViewModel(
            tagInteractor = tagInteractor,
            networkDataSyncInteractor = mock(),
            networkInteractor = mock(),
            preferencesRepository = preferencesRepository,
            permissionLogicInteractor = mock(),
            networkApplicationSettings = mock(),
            networkSignInInteractor = mock(),
            nfcResultInteractor = mock(),
            sortingInteractor = mock(),
            runtimeBehavior = mock(),
            bluetoothInteractor = mock(),
            marketingConsentInteractor = mock(),
            imageInteractor = mock()
        )
    }

    @Before
    fun setUp() {
        whenever(tagInteractor.getTags()) doAnswer { sensors }
        whenever(preferencesRepository.getDashboardCardTimeoutSeconds()) doAnswer { timeoutSeconds }
        whenever(preferencesRepository.getDashboardType()).thenReturn(DashboardType.IMAGE_VIEW)
        whenever(preferencesRepository.getDashboardTapAction()).thenReturn(DashboardTapAction.getByCode(""))
        Dispatchers.setMain(dispatcher)
        whenever(networkInteractor.signedIn).thenReturn(true)
        whenever(marketingConsentInteractor.isEnabled()).thenReturn(true)
        whenever { marketingConsentInteractor.refresh() }.thenReturn(MarketingConsentResponseBody(consent = false, status = "unsubscribed"))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `card becomes stale at the timeout without receiving another update`() {
        viewModel.refreshSensorFreshness(UPDATED_AT + 59_999)
        assertTrue(viewModel.staleSensorIds.value.isEmpty())

        viewModel.refreshSensorFreshness(UPDATED_AT + 60_000)
        assertEquals(setOf("sensor"), viewModel.staleSensorIds.value)
        verify(tagInteractor, times(1)).getTags()
    }

    @Test
    fun `one second timeout does not mark a card stale early`() {
        timeoutSeconds = 1L

        viewModel.refreshSensorFreshness(UPDATED_AT + 999)
        assertTrue(viewModel.staleSensorIds.value.isEmpty())

        viewModel.refreshSensorFreshness(UPDATED_AT + 1_000)
        assertEquals(setOf("sensor"), viewModel.staleSensorIds.value)
    }

    @Test
    fun `freshness is evaluated independently for local cloud and missing measurements`() {
        sensors = listOf(
            sensor(id = "local-stale", updatedAt = UPDATED_AT - 60_000),
            sensor(id = "local-fresh"),
            sensor(id = "cloud-stale", updatedAt = UPDATED_AT - 60_000).copy(
                networkSensor = true,
                networkLastSync = Date(UPDATED_AT - 60_000)
            ),
            sensor(id = "cloud-fresh").copy(
                networkSensor = true,
                networkLastSync = Date(UPDATED_AT)
            ),
            sensor(id = "no-data").copy(latestMeasurement = null)
        )

        viewModel.refreshSensorFreshness(UPDATED_AT)

        assertEquals(setOf("local-stale", "cloud-stale"), viewModel.staleSensorIds.value)
    }

    @Test
    fun `old measurements are stale as soon as the dashboard opens`() {
        assertEquals(setOf("sensor"), viewModel.staleSensorIds.value)
    }

    @Test
    fun `future measurement timestamp is not stale`() {
        viewModel.refreshSensorFreshness(UPDATED_AT - 1_000)

        assertTrue(viewModel.staleSensorIds.value.isEmpty())
    }

    @Test
    fun `updated developer timeout takes effect without recreating the dashboard`() {
        viewModel.refreshSensorFreshness(UPDATED_AT + 30_000)
        assertTrue(viewModel.staleSensorIds.value.isEmpty())

        timeoutSeconds = 5L
        viewModel.refreshSensorFreshness(UPDATED_AT + 30_000)
        assertEquals(setOf("sensor"), viewModel.staleSensorIds.value)

        timeoutSeconds = 300L
        viewModel.refreshSensorFreshness(UPDATED_AT + 30_000)
        assertTrue(viewModel.staleSensorIds.value.isEmpty())
    }

    @Test
    fun `large timeout does not overflow into a stale card`() {
        timeoutSeconds = Long.MAX_VALUE

        viewModel.refreshSensorFreshness(UPDATED_AT + 60_000)

        assertTrue(viewModel.staleSensorIds.value.isEmpty())
    }

    @Test
    fun `new measurement restores freshness even when sensor values are unchanged`() = runBlocking<Unit> {
        assertEquals(setOf("sensor"), viewModel.staleSensorIds.value)
        sensors = listOf(sensor(updatedAt = System.currentTimeMillis()))

        viewModel.refreshSensors()

        assertTrue(viewModel.staleSensorIds.value.isEmpty())
    }

    @Test
    fun `card still expires while sensor list updates are paused for scrolling`() {
        viewModel.refreshSensorFreshness(UPDATED_AT)
        viewModel.setSensorListScrolling(true)

        viewModel.refreshSensorFreshness(UPDATED_AT + 60_000)

        assertEquals(setOf("sensor"), viewModel.staleSensorIds.value)
    }

    @Test
    fun `resuming scrolling restores freshness from a pending measurement`() = runBlocking<Unit> {
        assertEquals(setOf("sensor"), viewModel.staleSensorIds.value)
        viewModel.setSensorListScrolling(true)
        sensors = listOf(sensor(updatedAt = System.currentTimeMillis()))

        viewModel.refreshSensors()
        assertEquals(setOf("sensor"), viewModel.staleSensorIds.value)
        viewModel.setSensorListScrolling(false)

        assertTrue(viewModel.staleSensorIds.value.isEmpty())
    }

    @Test
    fun `removed sensors no longer appear in stale sensor state`() = runBlocking<Unit> {
        assertEquals(setOf("sensor"), viewModel.staleSensorIds.value)
        sensors = emptyList()

        viewModel.refreshSensors()

        assertTrue(viewModel.staleSensorIds.value.isEmpty())
    }


    @Test
    fun `declining marketing consent hides the prompt and starts the cooldown`() = runTest(dispatcher) {
        val viewModel = marketingViewModel()
        val lastShown = argumentCaptor<Long>()
        awaitPrompt(viewModel)

        viewModel.respondToMarketingConsentPrompt(false)

        assertEquals(MarketingConsentPrompt.Hidden, viewModel.marketingConsentPrompt.value)
        verify(preferencesRepository, times(1)).setMarketingConsentPromptLastShown(lastShown.capture())
        assertTrue(lastShown.lastValue <= System.currentTimeMillis())
        verifyBlocking(marketingConsentInteractor, never()) { update(anyOrNull()) }
    }

    @Test
    fun `successful marketing consent saves the cooldown after the request succeeds`() = runTest(dispatcher) {
        val viewModel = marketingViewModel()
        val lastShown = argumentCaptor<Long>()
        whenever { marketingConsentInteractor.update(true) }.thenReturn(MarketingConsentResponseBody(consent = true, status = "subscribed"))
        awaitPrompt(viewModel)

        viewModel.respondToMarketingConsentPrompt(true)

        assertEquals(MarketingConsentPrompt.Saving, viewModel.marketingConsentPrompt.value)
        advanceUntilIdle()

        assertEquals(MarketingConsentPrompt.Saved, viewModel.marketingConsentPrompt.value)
        verify(preferencesRepository, times(1)).setMarketingConsentPromptLastShown(lastShown.capture())
        assertTrue(lastShown.lastValue <= System.currentTimeMillis())
    }

    @Test
    fun `null marketing consent response keeps prompt retryable without a cooldown`() = runTest(dispatcher) {
        val viewModel = marketingViewModel()
        whenever { marketingConsentInteractor.update(true) }.thenReturn(null)
        awaitPrompt(viewModel)

        viewModel.respondToMarketingConsentPrompt(true)
        advanceUntilIdle()

        assertEquals(MarketingConsentPrompt.Error, viewModel.marketingConsentPrompt.value)
        verify(preferencesRepository, never()).setMarketingConsentPromptLastShown(anyOrNull())
    }

    @Test
    fun `marketing consent request exception keeps prompt retryable without a cooldown`() = runTest(dispatcher) {
        val viewModel = marketingViewModel()
        // Mockito rejects checked exceptions a method does not declare, so throw it from an answer.
        whenever { marketingConsentInteractor.update(true) }.thenAnswer { throw IOException("Offline") }
        awaitPrompt(viewModel)

        viewModel.respondToMarketingConsentPrompt(true)
        advanceUntilIdle()

        assertEquals(MarketingConsentPrompt.Error, viewModel.marketingConsentPrompt.value)
        verify(preferencesRepository, never()).setMarketingConsentPromptLastShown(anyOrNull())
    }

    @Test
    fun `marketing consent can be retried after a failed request`() = runTest(dispatcher) {
        val viewModel = marketingViewModel()
        whenever { marketingConsentInteractor.update(true) }.thenReturn(null,
            MarketingConsentResponseBody(consent = true, status = "subscribed"))
        awaitPrompt(viewModel)

        viewModel.respondToMarketingConsentPrompt(true)
        advanceUntilIdle()
        viewModel.respondToMarketingConsentPrompt(true)
        advanceUntilIdle()

        assertEquals(MarketingConsentPrompt.Saved, viewModel.marketingConsentPrompt.value)
        verifyBlocking(marketingConsentInteractor, times(2)) { update(true) }
        verify(preferencesRepository, times(1)).setMarketingConsentPromptLastShown(any())
    }

    @Test
    fun `marketing consent ignores duplicate taps while saving`() = runTest(dispatcher) {
        val viewModel = marketingViewModel()
        val requestStarted = CompletableDeferred<Unit>()
        val requestResult = CompletableDeferred<MarketingConsentResponseBody>()
        whenever { marketingConsentInteractor.update(true) } doSuspendableAnswer {
            requestStarted.complete(Unit)
            requestResult.await()
        }
        awaitPrompt(viewModel)

        viewModel.respondToMarketingConsentPrompt(true)
        runCurrent()
        requestStarted.await()
        viewModel.respondToMarketingConsentPrompt(true)

        assertEquals(MarketingConsentPrompt.Saving, viewModel.marketingConsentPrompt.value)
        verifyBlocking(marketingConsentInteractor, times(1)) { update(true) }

        requestResult.complete(
            MarketingConsentResponseBody(consent = true, status = "subscribed"),
        )
        advanceUntilIdle()

        assertEquals(MarketingConsentPrompt.Saved, viewModel.marketingConsentPrompt.value)
    }

    @Test
    fun `marketing consent prompt stays hidden when consent is already granted`() = runTest(dispatcher) {
        whenever { marketingConsentInteractor.refresh() }.thenReturn(MarketingConsentResponseBody(consent = true, status = "subscribed"))

        val viewModel = marketingViewModel()
        advanceUntilIdle()

        assertEquals(MarketingConsentPrompt.Hidden, viewModel.marketingConsentPrompt.value)
        verifyBlocking(marketingConsentInteractor, never()) { update(anyOrNull()) }
    }

    @Test
    fun `marketing consent prompt is shown for an address not found in the subscription list`() = runTest(dispatcher) {
        whenever { marketingConsentInteractor.refresh() }.thenReturn(MarketingConsentResponseBody(
            consent = false,
            status = MarketingConsentStatus.NOT_FOUND.value,
        ))

        val viewModel = marketingViewModel()

        awaitPrompt(viewModel)
    }

    @Test
    fun `marketing consent prompt stays hidden for ineligible subscription statuses`() = runTest(dispatcher) {
        val ineligibleStatuses = MarketingConsentStatus.entries - setOf(
            MarketingConsentStatus.UNSUBSCRIBED,
            MarketingConsentStatus.NOT_FOUND,
        )

        ineligibleStatuses.forEach { status ->
            whenever { marketingConsentInteractor.refresh() }
                .thenReturn(MarketingConsentResponseBody(consent = false, status = status.value))

            val viewModel = marketingViewModel()
            advanceUntilIdle()

            assertEquals(
                "Prompt should stay hidden for $status",
                MarketingConsentPrompt.Hidden,
                viewModel.marketingConsentPrompt.value,
            )
        }
    }

    @Test
    fun `marketing consent prompt stays hidden during the cooldown`() = runTest(dispatcher) {
        whenever(preferencesRepository.getMarketingConsentPromptLastShown()).thenReturn(System.currentTimeMillis())

        val viewModel = marketingViewModel()
        advanceUntilIdle()

        assertEquals(MarketingConsentPrompt.Hidden, viewModel.marketingConsentPrompt.value)
        verifyBlocking(marketingConsentInteractor, never()) { update(anyOrNull()) }
    }

    @Test
    fun `link opens a sensor in the app on the card or on its alerts`() {
        sensors = listOf(sensor(id = "AA:BB:CC:DD:EE:FF"), sensor(id = "11:22:33:44:55:66"))

        assertEquals(
            DashboardSensorLink("AA:BB:CC:DD:EE:FF", SensorCardOpenType.CARD),
            viewModel.findLinkedSensor("https://station.ruuvi.com/dashboard/AA%3ABB%3ACC%3ADD%3AEE%3AFF?env=dev"),
        )
        assertEquals(
            DashboardSensorLink("11:22:33:44:55:66", SensorCardOpenType.ALERTS),
            viewModel.findLinkedSensor("https://station.ruuvi.com/dashboard/11:22:33:44:55:66/alerts"),
        )
    }

    @Test
    fun `link matches a sensor in either case and returns the id the app stores`() {
        sensors = listOf(sensor(id = "aa:bb:cc:dd:ee:ff"), sensor(id = "11:22:33:AA:BB:CC"))

        assertEquals(
            "aa:bb:cc:dd:ee:ff",
            viewModel.findLinkedSensor("https://station.ruuvi.com/dashboard/AA:BB:CC:DD:EE:FF")?.sensorId,
        )
        assertEquals(
            "11:22:33:AA:BB:CC",
            viewModel.findLinkedSensor("https://station.ruuvi.com/dashboard/11:22:33:aa:bb:cc")?.sensorId,
        )
    }

    @Test
    fun `link to a sensor that is not in the app opens nothing`() {
        sensors = listOf(sensor(id = "AA:BB:CC:DD:EE:FF"))

        assertNull(viewModel.findLinkedSensor("https://station.ruuvi.com/dashboard/11:22:33:44:55:66"))
        assertNull(viewModel.findLinkedSensor("https://station.ruuvi.com/dashboard/11:22:33:44:55:66/alerts"))
    }

    @Test
    fun `link opens nothing when the app has no sensors`() {
        sensors = emptyList()

        assertNull(viewModel.findLinkedSensor("https://station.ruuvi.com/dashboard/AA:BB:CC:DD:EE:FF"))
    }

    @Test
    fun `plain dashboard link opens nothing`() {
        sensors = listOf(sensor(id = "AA:BB:CC:DD:EE:FF"))

        assertNull(viewModel.findLinkedSensor("https://station.ruuvi.com/dashboard"))
        assertNull(viewModel.findLinkedSensor(null))
    }

    private suspend fun TestScope.awaitPrompt(viewModel: DashboardActivityViewModel) {
        advanceUntilIdle()
        assertEquals(MarketingConsentPrompt.Ask, viewModel.marketingConsentPrompt.value)
    }

    private fun marketingViewModel() = DashboardActivityViewModel(
        tagInteractor = mock(),
        networkDataSyncInteractor = mock(),
        networkInteractor = networkInteractor,
        preferencesRepository = preferencesRepository,
        permissionLogicInteractor = mock(),
        networkApplicationSettings = mock(),
        networkSignInInteractor = mock(),
        nfcResultInteractor = mock(),
        sortingInteractor = mock(),
        runtimeBehavior = mock(),
        bluetoothInteractor = mock(),
        marketingConsentInteractor = marketingConsentInteractor,
        imageInteractor = mock(),
    )

    private fun sensor(id: String = "sensor", updatedAt: Long = UPDATED_AT) =
        ruuviTagPreview.copy(
            id = id,
            networkSensor = false,
            networkLastSync = null,
            latestMeasurement = sensorMeasurementsPreview.copy(updatedAt = Date(updatedAt))
        )

    companion object {
        private const val UPDATED_AT = 1_000_000L
    }
}
