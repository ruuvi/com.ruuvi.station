package com.ruuvi.station.network.ui.claim

import com.ruuvi.gateway.tester.nfc.model.SensorNfсScanInfo
import com.ruuvi.station.R
import com.ruuvi.station.app.ui.UiEvent
import com.ruuvi.station.app.ui.UiText
import com.ruuvi.station.bluetooth.domain.SensorInfoInteractor
import com.ruuvi.station.bluetooth.model.SensorFirmwareResult
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.network.data.response.CheckSensorResponse
import com.ruuvi.station.network.data.response.CheckSensorResponseBody
import com.ruuvi.station.network.data.response.ClaimSensorResponse
import com.ruuvi.station.network.data.response.ClaimSensorResponseBody
import com.ruuvi.station.network.data.response.ContestSensorResponse
import com.ruuvi.station.network.data.response.ContestSensorResponseBody
import com.ruuvi.station.network.data.response.RuuviNetworkResponse
import com.ruuvi.station.network.domain.RuuviNetworkInteractor
import com.ruuvi.station.network.domain.SensorClaimInteractor
import com.ruuvi.station.nfc.NfcScanReciever
import com.ruuvi.station.tagsettings.domain.TagSettingsInteractor
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking

@OptIn(ExperimentalCoroutinesApi::class)
class ClaimSensorViewModelTest {
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `claim state is checked once so rotating keeps the force claim instructions`() = runBlocking<Unit> {
        val networkInteractor = signedInInteractor(ownerEmail = "other@example.com")
        val viewModel = viewModel(networkInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.checkClaimState()
        withTimeout(5.seconds) { while (events.isEmpty()) delay(10) }
        viewModel.checkClaimState()
        delay(200)

        assertEquals(listOf(UiEvent.Navigate(ClaimRoutes.FORCE_CLAIM_INIT, true)), events.toList())
        verifyBlocking(networkInteractor, times(1)) { getSensorOwner(eq(SENSOR_ID), any()) }
        collector.cancel()
    }

    @Test
    fun `checkClaimState navigates to FREE_TO_CLAIM when owner email is empty`() = runBlocking<Unit> {
        val networkInteractor = signedInInteractor(ownerEmail = "")
        val viewModel = viewModel(networkInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.checkClaimState()
        withTimeout(5.seconds) { while (events.isEmpty()) delay(10) }

        assertEquals(listOf(UiEvent.Navigate(ClaimRoutes.FREE_TO_CLAIM, true)), events.toList())
        collector.cancel()
    }

    @Test
    fun `checkClaimState navigates to UNCLAIM when sensor is owned by current user`() = runBlocking<Unit> {
        val networkInteractor = signedInInteractor(ownerEmail = "current@example.com")
        val viewModel = viewModel(networkInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.checkClaimState()
        withTimeout(5.seconds) { while (events.isEmpty()) delay(10) }

        assertEquals(listOf(UiEvent.Navigate(ClaimRoutes.UNCLAIM, true)), events.toList())
        collector.cancel()
    }

    @Test
    fun `checkClaimState navigates to FORCE_CLAIM_ERROR when getSensorOwner fails`() = runBlocking<Unit> {
        val networkInteractor = mock<RuuviNetworkInteractor> {
            on { signedIn } doReturn true
            onBlocking { getSensorOwner(eq(SENSOR_ID), any()) } doAnswer { invocation ->
                invocation.getArgument<(CheckSensorResponse?) -> Unit>(1)(
                    RuuviNetworkResponse(RuuviNetworkResponse.errorResult, "Network error", null, null)
                )
            }
        }
        val viewModel = viewModel(networkInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.checkClaimState()
        withTimeout(5.seconds) { while (events.isEmpty()) delay(10) }

        assertEquals(listOf(UiEvent.Navigate(ClaimRoutes.FORCE_CLAIM_ERROR, true)), events.toList())
        collector.cancel()
    }

    @Test
    fun `signed out state is also decided only once`() {
        val networkInteractor = mock<RuuviNetworkInteractor> { on { signedIn } doReturn false }
        val viewModel = viewModel(networkInteractor)

        viewModel.checkClaimState()
        viewModel.checkClaimState()

        verify(networkInteractor, times(1)).signedIn
        assertEquals(UiEvent.Navigate(ClaimRoutes.NOT_SIGNED_IN, true), viewModel.uiEvent.replayCache.single())
    }

    @Test
    fun `claimSensor navigates to CLAIM_IN_PROGRESS then NavigateUp on success`() = runBlocking<Unit> {
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { claimSensor(eq(SENSOR_ID), eq(SENSOR_NAME), any()) } doAnswer { invocation ->
                invocation.getArgument<(ClaimSensorResponse?) -> Unit>(2)(
                    RuuviNetworkResponse(RuuviNetworkResponse.successResult, "", ClaimSensorResponseBody(SENSOR_ID), null)
                )
            }
        }
        val viewModel = viewModel(sensorClaimInteractor = sensorClaimInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.claimSensor()
        withTimeout(5.seconds) { while (events.size < 2) delay(10) }

        assertEquals(
            listOf(
                UiEvent.Navigate(ClaimRoutes.CLAIM_IN_PROGRESS, true),
                UiEvent.NavigateUp
            ),
            events.toList()
        )
        collector.cancel()
    }

    @Test
    fun `claimSensor shows error toast and NavigateUp on API failure`() = runBlocking<Unit> {
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { claimSensor(eq(SENSOR_ID), eq(SENSOR_NAME), any()) } doAnswer { invocation ->
                invocation.getArgument<(ClaimSensorResponse?) -> Unit>(2)(
                    RuuviNetworkResponse(RuuviNetworkResponse.errorResult, "Claim error", null, null)
                )
            }
        }
        val viewModel = viewModel(sensorClaimInteractor = sensorClaimInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.claimSensor()
        withTimeout(5.seconds) { while (events.size < 3) delay(10) }

        assertEquals(
            listOf(
                UiEvent.Navigate(ClaimRoutes.CLAIM_IN_PROGRESS, true),
                UiEvent.ShowToast(UiText.DynamicString("Claim error")),
                UiEvent.NavigateUp
            ),
            events.toList()
        )
        collector.cancel()
    }

    @Test
    fun `claimSensor uses fallback error when API response is null`() = runBlocking<Unit> {
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { claimSensor(eq(SENSOR_ID), eq(SENSOR_NAME), any()) } doAnswer { invocation ->
                invocation.getArgument<(ClaimSensorResponse?) -> Unit>(2)(null)
            }
        }
        val viewModel = viewModel(sensorClaimInteractor = sensorClaimInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.claimSensor()
        withTimeout(5.seconds) { while (events.size < 3) delay(10) }

        assertEquals(UiEvent.ShowToast(UiText.DynamicString("Error")), events[1])
        collector.cancel()
    }

    @Test
    fun `claimSensor shows error toast when exception occurs`() = runBlocking<Unit> {
        val tagSettingsInteractor = mock<TagSettingsInteractor> {
            on { getSensorSettings(SENSOR_ID) } doThrow RuntimeException("Settings error")
        }
        val viewModel = viewModel(tagSettingsInteractor = tagSettingsInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.claimSensor()
        withTimeout(5.seconds) { while (events.size < 2) delay(10) }

        assertEquals(
            listOf(
                UiEvent.Navigate(ClaimRoutes.CLAIM_IN_PROGRESS, true),
                UiEvent.ShowToast(UiText.DynamicString("Settings error"))
            ),
            events.toList()
        )
        collector.cancel()
    }

    @Test
    fun `unclaimSensor navigates to CLAIM_IN_PROGRESS then NavigateUp on success`() = runBlocking<Unit> {
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { unclaimSensor(eq(SENSOR_ID), eq(true), any()) } doAnswer { invocation ->
                invocation.getArgument<(ClaimSensorResponse?) -> Unit>(2)(
                    RuuviNetworkResponse(RuuviNetworkResponse.successResult, "", ClaimSensorResponseBody(SENSOR_ID), null)
                )
            }
        }
        val viewModel = viewModel(sensorClaimInteractor = sensorClaimInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.unclaimSensor(deleteData = true)
        withTimeout(5.seconds) { while (events.size < 2) delay(10) }

        assertEquals(
            listOf(
                UiEvent.Navigate(ClaimRoutes.CLAIM_IN_PROGRESS, true),
                UiEvent.NavigateUp
            ),
            events.toList()
        )
        verifyBlocking(sensorClaimInteractor) { unclaimSensor(eq(SENSOR_ID), eq(true), any()) }
        collector.cancel()
    }

    @Test
    fun `unclaimSensor shows error toast and NavigateUp on API failure`() = runBlocking<Unit> {
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { unclaimSensor(eq(SENSOR_ID), eq(false), any()) } doAnswer { invocation ->
                invocation.getArgument<(ClaimSensorResponse?) -> Unit>(2)(
                    RuuviNetworkResponse(RuuviNetworkResponse.errorResult, "Unclaim error", null, null)
                )
            }
        }
        val viewModel = viewModel(sensorClaimInteractor = sensorClaimInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.unclaimSensor(deleteData = false)
        withTimeout(5.seconds) { while (events.size < 3) delay(10) }

        assertEquals(
            listOf(
                UiEvent.Navigate(ClaimRoutes.CLAIM_IN_PROGRESS, true),
                UiEvent.ShowToast(UiText.DynamicString("Unclaim error")),
                UiEvent.NavigateUp
            ),
            events.toList()
        )
        verifyBlocking(sensorClaimInteractor) { unclaimSensor(eq(SENSOR_ID), eq(false), any()) }
        collector.cancel()
    }

    @Test
    fun `unclaimSensor uses fallback error when API response is null`() = runBlocking<Unit> {
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { unclaimSensor(eq(SENSOR_ID), eq(true), any()) } doAnswer { invocation ->
                invocation.getArgument<(ClaimSensorResponse?) -> Unit>(2)(null)
            }
        }
        val viewModel = viewModel(sensorClaimInteractor = sensorClaimInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.unclaimSensor(deleteData = true)
        withTimeout(5.seconds) { while (events.size < 3) delay(10) }

        assertEquals(UiEvent.ShowToast(UiText.DynamicString("Error")), events[1])
        collector.cancel()
    }

    @Test
    fun `unclaimSensor shows error toast when exception occurs`() = runBlocking<Unit> {
        val tagSettingsInteractor = mock<TagSettingsInteractor> {
            on { getSensorSettings(SENSOR_ID) } doThrow RuntimeException("Settings error")
        }
        val viewModel = viewModel(tagSettingsInteractor = tagSettingsInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.unclaimSensor(deleteData = true)
        withTimeout(5.seconds) { while (events.size < 2) delay(10) }

        assertEquals(
            listOf(
                UiEvent.Navigate(ClaimRoutes.CLAIM_IN_PROGRESS, true),
                UiEvent.ShowToast(UiText.DynamicString("Settings error"))
            ),
            events.toList()
        )
        collector.cancel()
    }

    @Test
    fun `contestSensor navigates to CLAIM_IN_PROGRESS then NavigateUp on success`() = runBlocking<Unit> {
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { contestSensor(eq(SENSOR_ID), eq(SENSOR_NAME), eq(SECRET), any()) } doAnswer { invocation ->
                invocation.getArgument<(ContestSensorResponse?) -> Unit>(3)(
                    RuuviNetworkResponse(RuuviNetworkResponse.successResult, "", ContestSensorResponseBody(SENSOR_ID), null)
                )
            }
        }
        val viewModel = viewModel(sensorClaimInteractor = sensorClaimInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.contestSensor(SECRET)
        withTimeout(5.seconds) { while (events.size < 2) delay(10) }

        assertEquals(
            listOf(
                UiEvent.Navigate(ClaimRoutes.CLAIM_IN_PROGRESS, true),
                UiEvent.NavigateUp
            ),
            events.toList()
        )
        collector.cancel()
    }

    @Test
    fun `contestSensor shows error toast and NavigateUp on API failure`() = runBlocking<Unit> {
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { contestSensor(eq(SENSOR_ID), eq(SENSOR_NAME), eq(SECRET), any()) } doAnswer { invocation ->
                invocation.getArgument<(ContestSensorResponse?) -> Unit>(3)(
                    RuuviNetworkResponse(RuuviNetworkResponse.errorResult, "Contest error", null, null)
                )
            }
        }
        val viewModel = viewModel(sensorClaimInteractor = sensorClaimInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.contestSensor(SECRET)
        withTimeout(5.seconds) { while (events.size < 3) delay(10) }

        assertEquals(
            listOf(
                UiEvent.Navigate(ClaimRoutes.CLAIM_IN_PROGRESS, true),
                UiEvent.ShowToast(UiText.DynamicString("Contest error")),
                UiEvent.NavigateUp
            ),
            events.toList()
        )
        collector.cancel()
    }

    @Test
    fun `contestSensor uses fallback error when API response is null`() = runBlocking<Unit> {
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { contestSensor(eq(SENSOR_ID), eq(SENSOR_NAME), eq(SECRET), any()) } doAnswer { invocation ->
                invocation.getArgument<(ContestSensorResponse?) -> Unit>(3)(null)
            }
        }
        val viewModel = viewModel(sensorClaimInteractor = sensorClaimInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.contestSensor(SECRET)
        withTimeout(5.seconds) { while (events.size < 3) delay(10) }

        assertEquals(UiEvent.ShowToast(UiText.DynamicString("Error")), events[1])
        collector.cancel()
    }

    @Test
    fun `contestSensor shows error toast when exception occurs`() = runBlocking<Unit> {
        val tagSettingsInteractor = mock<TagSettingsInteractor> {
            on { getSensorSettings(SENSOR_ID) } doThrow RuntimeException("Settings error")
        }
        val viewModel = viewModel(tagSettingsInteractor = tagSettingsInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.contestSensor(SECRET)
        withTimeout(5.seconds) { while (events.size < 2) delay(10) }

        assertEquals(
            listOf(
                UiEvent.Navigate(ClaimRoutes.CLAIM_IN_PROGRESS, true),
                UiEvent.ShowToast(UiText.DynamicString("Settings error"))
            ),
            events.toList()
        )
        collector.cancel()
    }

    @Test
    fun `claim operations stop when sensor settings are missing`() = runBlocking<Unit> {
        val tagSettingsInteractor = mock<TagSettingsInteractor> {
            on { getSensorSettings(SENSOR_ID) } doReturn null
        }
        val sensorClaimInteractor = mock<SensorClaimInteractor>()
        val viewModel = viewModel(
            sensorClaimInteractor = sensorClaimInteractor,
            tagSettingsInteractor = tagSettingsInteractor,
        )
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.claimSensor()
        withTimeout(5.seconds) { while (events.size < 1) delay(10) }
        viewModel.unclaimSensor(deleteData = true)
        withTimeout(5.seconds) { while (events.size < 2) delay(10) }
        viewModel.contestSensor(SECRET)
        withTimeout(5.seconds) { while (events.size < 3) delay(10) }

        assertEquals(3, events.count { it == UiEvent.Navigate(ClaimRoutes.CLAIM_IN_PROGRESS, true) })
        verifyBlocking(sensorClaimInteractor, never()) { claimSensor(anyOrNull(), anyOrNull(), anyOrNull()) }
        verifyBlocking(sensorClaimInteractor, never()) { unclaimSensor(anyOrNull(), anyOrNull(), anyOrNull()) }
        verifyBlocking(sensorClaimInteractor, never()) { contestSensor(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()) }
        collector.cancel()
    }

    @Test
    fun `claim operations use fallback error when exception message is null`() = runBlocking<Unit> {
        val tagSettingsInteractor = mock<TagSettingsInteractor> {
            on { getSensorSettings(SENSOR_ID) } doThrow RuntimeException()
        }
        val viewModel = viewModel(tagSettingsInteractor = tagSettingsInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.claimSensor()
        withTimeout(5.seconds) { while (events.size < 2) delay(10) }
        viewModel.unclaimSensor(deleteData = true)
        withTimeout(5.seconds) { while (events.size < 4) delay(10) }
        viewModel.contestSensor(SECRET)
        withTimeout(5.seconds) { while (events.size < 6) delay(10) }

        assertEquals(
            3,
            events.count { it == UiEvent.ShowToast(UiText.DynamicString("Error")) },
        )
        collector.cancel()
    }

    @Test
    fun `NFC scan with wrong MAC address shows wrong sensor scanned toast`() = runBlocking<Unit> {
        val sensorInfoInteractor = mock<SensorInfoInteractor> {
            onBlocking { getSensorFirmwareVersion(SENSOR_ID) } doSuspendableAnswer { awaitCancellation() }
        }
        val viewModel = viewModel(sensorInfoInteractor = sensorInfoInteractor)
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        viewModel.getSensorId()
        nfcScans().emit(SensorNfсScanInfo(id = SECRET, mac = "WRONG:MAC", sw = "3.31.1"))
        withTimeout(5.seconds) { while (events.size < 2) delay(10) }

        assertEquals(
            listOf(
                UiEvent.Navigate(ClaimRoutes.FORCE_CLAIM_GETTING_ID, true),
                UiEvent.ShowToast(UiText.StringResource(R.string.claim_wrong_sensor_scanned))
            ),
            events.toList()
        )
        collector.cancel()
    }

    @Test
    fun `Bluetooth scanning retries on placeholder ID until valid ID is returned`() = runBlocking<Unit> {
        var calls = 0
        val sensorInfoInteractor = mock<SensorInfoInteractor> {
            onBlocking { getSensorFirmwareVersion(SENSOR_ID) } doAnswer {
                calls++
                if (calls == 1) {
                    SensorFirmwareResult(isSuccess = true, fw = "3.31.1", error = "", id = "XX:XX:XX:XX:XX:XX:XX:XX")
                } else {
                    SensorFirmwareResult(isSuccess = true, fw = "3.31.1", error = "", id = SECRET)
                }
            }
        }
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { contestSensor(eq(SENSOR_ID), eq(SENSOR_NAME), eq(SECRET), any()) } doReturn Unit
        }
        val viewModel = viewModel(
            sensorInfoInteractor = sensorInfoInteractor,
            sensorClaimInteractor = sensorClaimInteractor
        )

        viewModel.getSensorId()
        mainDispatcher.scheduler.advanceUntilIdle()

        verifyBlocking(sensorClaimInteractor, timeout(5_000).times(1)) {
            contestSensor(eq(SENSOR_ID), eq(SENSOR_NAME), eq(SECRET), any())
        }
    }

    @Test
    fun `tapping force claim repeatedly starts only one NFC and Bluetooth job`() = runBlocking<Unit> {
        val sensorInfoInteractor = mock<SensorInfoInteractor> {
            onBlocking { getSensorFirmwareVersion(SENSOR_ID) } doSuspendableAnswer { awaitCancellation() }
        }
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { contestSensor(any(), any(), any(), any()) } doReturn Unit
        }
        val viewModel = viewModel(
            sensorInfoInteractor = sensorInfoInteractor,
            sensorClaimInteractor = sensorClaimInteractor,
        )
        val events = mutableListOf<UiEvent>()
        val collector = launch(mainDispatcher) { viewModel.uiEvent.collect { events.add(it) } }

        repeat(3) { viewModel.getSensorId() }

        assertEquals(1, events.count { it == UiEvent.Navigate(ClaimRoutes.FORCE_CLAIM_GETTING_ID, true) })
        verifyBlocking(sensorInfoInteractor, times(1)) { getSensorFirmwareVersion(SENSOR_ID) }

        nfcScans().emit(SCAN)
        verifyBlocking(sensorClaimInteractor, timeout(5_000).times(1)) {
            contestSensor(eq(SENSOR_ID), eq(SENSOR_NAME), eq(SECRET), any())
        }
        delay(200)
        verifyBlocking(sensorClaimInteractor, times(1)) { contestSensor(any(), any(), any(), any()) }
        collector.cancel()
    }

    @Test
    fun `touching the sensor again after the NFC claim started sends no second request`() = runBlocking<Unit> {
        val sensorInfoInteractor = mock<SensorInfoInteractor> {
            onBlocking { getSensorFirmwareVersion(SENSOR_ID) } doSuspendableAnswer { awaitCancellation() }
        }
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { contestSensor(any(), any(), any(), any()) } doReturn Unit
        }
        val viewModel = viewModel(
            sensorInfoInteractor = sensorInfoInteractor,
            sensorClaimInteractor = sensorClaimInteractor,
        )
        viewModel.getSensorId()

        nfcScans().emit(SCAN)
        verifyBlocking(sensorClaimInteractor, timeout(5_000).times(1)) {
            contestSensor(eq(SENSOR_ID), eq(SENSOR_NAME), eq(SECRET), any())
        }

        nfcScans().emit(SCAN)
        nfcScans().emit(SCAN)
        viewModel.getSensorId()
        nfcScans().emit(SCAN)
        delay(200)

        verifyBlocking(sensorClaimInteractor, times(1)) { contestSensor(any(), any(), any(), any()) }
    }

    @Test
    fun `Bluetooth result after the NFC claim started sends no second request`() = runBlocking<Unit> {
        val bluetoothResult = CompletableDeferred<SensorFirmwareResult>()
        val sensorInfoInteractor = mock<SensorInfoInteractor> {
            onBlocking { getSensorFirmwareVersion(SENSOR_ID) } doSuspendableAnswer { bluetoothResult.await() }
        }
        val sensorClaimInteractor = mock<SensorClaimInteractor> {
            onBlocking { contestSensor(any(), any(), any(), any()) } doReturn Unit
        }
        val viewModel = viewModel(
            sensorInfoInteractor = sensorInfoInteractor,
            sensorClaimInteractor = sensorClaimInteractor,
        )
        viewModel.getSensorId()

        nfcScans().emit(SCAN)
        bluetoothResult.complete(SensorFirmwareResult(isSuccess = true, fw = "3.31.1", error = "", id = SECRET))
        delay(200)

        verifyBlocking(sensorClaimInteractor, times(1)) { contestSensor(any(), any(), any(), any()) }
    }

    @Test
    fun `isAir property is null when tag does not exist`() {
        val tagSettingsNull = mock<TagSettingsInteractor> {
            on { getTagById(SENSOR_ID) } doReturn null
        }
        val viewModelNull = viewModel(tagSettingsInteractor = tagSettingsNull)
        assertNull(viewModelNull.isAir)
    }

    private fun signedInInteractor(ownerEmail: String) = mock<RuuviNetworkInteractor> {
        on { signedIn } doReturn true
        on { getEmail() } doReturn "current@example.com"
        onBlocking { getSensorOwner(eq(SENSOR_ID), any()) } doAnswer { invocation ->
            invocation.getArgument<(CheckSensorResponse?) -> Unit>(1)(
                RuuviNetworkResponse(RuuviNetworkResponse.successResult, "", CheckSensorResponseBody(ownerEmail), null)
            )
        }
    }

    private fun viewModel(
        networkInteractor: RuuviNetworkInteractor = mock(),
        sensorInfoInteractor: SensorInfoInteractor = mock(),
        sensorClaimInteractor: SensorClaimInteractor = mock(),
        tagSettingsInteractor: TagSettingsInteractor = mock {
            on { getSensorSettings(SENSOR_ID) } doReturn SensorSettings(id = SENSOR_ID, name = SENSOR_NAME)
        },
    ) = ClaimSensorViewModel(
        sensorId = SENSOR_ID,
        ruuviNetworkInteractor = networkInteractor,
        interactor = tagSettingsInteractor,
        sensorInfoInteractor = sensorInfoInteractor,
        sensorClaimInteractor = sensorClaimInteractor,
    )

    @Suppress("UNCHECKED_CAST")
    private fun nfcScans(): MutableSharedFlow<SensorNfсScanInfo?> =
        NfcScanReciever::class.java.getDeclaredField("_nfcSensorScanned")
            .apply { isAccessible = true }
            .get(null) as MutableSharedFlow<SensorNfсScanInfo?>

    private val SCAN = SensorNfсScanInfo(id = SECRET, mac = SENSOR_ID, sw = "3.31.1")

    private companion object {
        const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
        const val SENSOR_NAME = "Ruuvi EEFF"
        const val SECRET = "11:22:33:44:55:66:77:88"
    }
}
