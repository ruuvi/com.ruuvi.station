package com.ruuvi.station.network.domain

import com.ruuvi.station.database.domain.SensorShareListRepository
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.atMost
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify

class NetworkShareListInteractorTest {
    private val repository = mock<SensorShareListRepository>()
    private val interactor = NetworkShareListInteractor(repository)

    @Test
    fun `confirmed and pending shares are passed to the matching sensor`() {
        val first = denseSensor().copy(
            sharedTo = listOf("accepted@example.com"),
            sharedToPending = listOf("pending@example.com"),
        )
        val second = denseSensor("11:22:33:44:55:66").copy(
            sharedTo = listOf("another@example.com"),
            sharedToPending = emptyList(),
        )

        interactor.updateSharingInfo(denseResponse(first, second))

        verify(repository, times(1)).updateSharingList(first.sensor, first.sharedTo, first.sharedToPending)
        verify(repository, times(1)).updateSharingList(second.sensor, second.sharedTo, second.sharedToPending)
        verify(repository, atLeastOnce()).updateSharingList(any(), any(), any())
        verify(repository, atMost(2)).updateSharingList(any(), any(), any())
    }

    @Test
    fun `empty sharing lists are forwarded to remove stale local shares`() {
        interactor.updateSharingInfo(denseResponse(denseSensor()))

        verify(repository, times(1)).updateSharingList(SYNC_SENSOR_ID, emptyList(), emptyList())
    }

    @Test
    fun `empty sensor list leaves sharing data unchanged`() {
        interactor.updateSharingInfo(denseResponse())

        verify(repository, never()).updateSharingList(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `missing response data leaves sharing data unchanged`() {
        interactor.updateSharingInfo(denseResponse().copy(data = null))

        verify(repository, never()).updateSharingList(anyOrNull(), anyOrNull(), anyOrNull())
    }
}
