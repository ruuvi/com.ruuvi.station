package com.ruuvi.station.tagsettings.ui

import com.ruuvi.station.network.domain.NetworkDataSyncInteractor
import com.ruuvi.station.network.domain.RuuviNetworkInteractor
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tagsettings.domain.TagSettingsInteractor
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class RemoveSensorViewModelTest {
    private val mainDispatcher = UnconfinedTestDispatcher()
    private val interactor = mock<TagSettingsInteractor>()
    private val networkDataSyncInteractor = mock<NetworkDataSyncInteractor>()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        whenever(interactor.getFavouriteSensorById(SENSOR_ID)).thenReturn(mock<RuuviTag>())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `removing a sensor stops its history download before deleting it`() = runBlocking<Unit> {
        val stopping = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        whenever(networkDataSyncInteractor.stopHistorySync(SENSOR_ID)) doSuspendableAnswer {
            stopping.complete(Unit)
            release.await()
        }
        val removed = CompletableDeferred<Unit>()
        val viewModel = viewModel()
        viewModel.setRemoveWithCloudData(true)

        viewModel.removeSensor { removed.complete(Unit) }
        withTimeout(TIMEOUT) { stopping.await() }

        // The download has not stopped yet: nothing is deleted and the screen stays.
        verify(interactor, never()).deleteTagsAndRelatives(SENSOR_ID, true)
        assertFalse(removed.isCompleted)

        release.complete(Unit)
        withTimeout(TIMEOUT) { removed.await() }
        inOrder(networkDataSyncInteractor, interactor) {
            verify(networkDataSyncInteractor).stopHistorySync(SENSOR_ID)
            verify(interactor).deleteTagsAndRelatives(SENSOR_ID, true)
        }
    }

    @Test
    fun `confirming twice removes the sensor once`() = runBlocking<Unit> {
        val removed = CompletableDeferred<Int>()
        var calls = 0
        val viewModel = viewModel()

        viewModel.removeSensor { calls++; removed.complete(calls) }
        viewModel.removeSensor { calls++ }
        withTimeout(TIMEOUT) { removed.await() }

        verify(networkDataSyncInteractor, times(1)).stopHistorySync(SENSOR_ID)
        verify(interactor, times(1)).deleteTagsAndRelatives(SENSOR_ID, false)
        assertEquals(1, calls)
    }

    private fun viewModel() = RemoveSensorViewModel(
        sensorId = SENSOR_ID,
        interactor = interactor,
        networkInteractor = mock<RuuviNetworkInteractor>(),
        networkDataSyncInteractor = networkDataSyncInteractor,
        removalScope = CoroutineScope(Dispatchers.IO),
    )

    companion object {
        private const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
        private val TIMEOUT = 5.seconds
    }
}
