package com.ruuvi.station.network.domain

import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.network.data.response.GetSubscriptionResponse
import com.ruuvi.station.network.data.response.GetSubscriptionResponseBody
import com.ruuvi.station.network.data.response.RuuviNetworkResponse
import com.ruuvi.station.network.data.response.SubscriptionInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class SubscriptionInfoSyncInteractorTest {
    private val preferencesRepository = mock<PreferencesRepository>()
    private val networkInteractor = mock<RuuviNetworkInteractor>()
    private val interactor = SubscriptionInfoSyncInteractor(preferencesRepository, networkInteractor)

    @Before
    fun setUp() {
        whenever(preferencesRepository.getSubscriptionRefreshDate()).thenReturn(0L)
    }

    @Test
    fun `stale subscription refresh uses limits from the first active subscription`() = runBlocking<Unit> {
        val onResult = requestRefresh()
        val active = subscription(active = true, maxShares = 10, maxSharesPerSensor = 3)

        onResult(response(
            subscription(active = false, maxShares = 100, maxSharesPerSensor = 50),
            active,
            subscription(active = true, maxShares = 20, maxSharesPerSensor = 5),
        ))

        verify(preferencesRepository, times(1)).setSubscriptionMaxSharesTotal(active.maxShares)
        verify(preferencesRepository, times(1)).setSubscriptionMaxSharesTotal(any())
        verify(preferencesRepository, times(1)).setSubscriptionMaxSharesPerSensor(active.maxSharesPerSensor)
        verify(preferencesRepository, times(1)).setSubscriptionMaxSharesPerSensor(any())
    }

    @Test
    fun `inactive subscriptions do not overwrite saved limits`() = runBlocking<Unit> {
        val onResult = requestRefresh()

        onResult(response(subscription(active = false)))

        verifyNoLimitChanges()
    }

    @Test
    fun `empty subscription list leaves saved limits unchanged`() = runBlocking<Unit> {
        val onResult = requestRefresh()

        onResult(response())

        verifyNoLimitChanges()
    }

    @Test
    fun `error response does not apply even an active subscription`() = runBlocking<Unit> {
        val onResult = requestRefresh()

        onResult(response(subscription(active = true)).copy(
            result = RuuviNetworkResponse.errorResult,
            error = "Unavailable",
        ))

        verifyNoLimitChanges()
    }

    @Test
    fun `null subscription response leaves saved limits unchanged`() = runBlocking<Unit> {
        val onResult = requestRefresh()

        onResult(null)

        verifyNoLimitChanges()
    }

    @Test
    fun `successful subscription response without data leaves saved limits unchanged`() = runBlocking<Unit> {
        val onResult = requestRefresh()

        onResult(response().copy(data = null))

        verifyNoLimitChanges()
    }

    private suspend fun requestRefresh(): (GetSubscriptionResponse?) -> Unit {
        val callback = CompletableDeferred<(GetSubscriptionResponse?) -> Unit>()
        whenever { networkInteractor.getSubscription(any()) } doSuspendableAnswer { invocation ->
            callback.complete(invocation.getArgument(0))
            Unit
        }

        interactor.syncSubscriptionInfo()

        return withTimeout(5_000L) { callback.await() }
    }

    private fun verifyNoLimitChanges() {
        verify(preferencesRepository, never()).setSubscriptionMaxSharesTotal(anyOrNull())
        verify(preferencesRepository, never()).setSubscriptionMaxSharesPerSensor(anyOrNull())
    }

    private fun response(vararg subscriptions: SubscriptionInfo): GetSubscriptionResponse =
        RuuviNetworkResponse(
            result = RuuviNetworkResponse.successResult,
            error = "",
            data = GetSubscriptionResponseBody(subscriptions.toList()),
            code = null,
        )

    private fun subscription(active: Boolean, maxShares: Int = 10, maxSharesPerSensor: Int = 3) = SubscriptionInfo(
        validDays = 30,
        maxClaims = 5,
        maxShares = maxShares,
        maxSharesPerSensor = maxSharesPerSensor,
        maxHistoryDays = 7,
        maxResolutionMinutes = 1,
        subscriptionName = "test-plan",
        claimCode = "",
        creatorId = "",
        isActive = active,
        startTime = 0L,
        endTime = null,
    )
}
