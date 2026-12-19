package com.ruuvi.station.network.domain

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.ruuvi.station.R
import com.ruuvi.station.app.ui.UiText
import com.ruuvi.station.firebase.domain.PushRegisterInteractor
import com.ruuvi.station.network.data.response.RuuviNetworkResponse
import com.ruuvi.station.network.data.response.UserVerifyResponse
import com.ruuvi.station.network.data.response.UserVerifyResponseBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkSignInInteractorTest {
    private val networkInteractor = mock<RuuviNetworkInteractor>()
    private val pushRegisterInteractor = mock<PushRegisterInteractor>()
    private val networkDataSyncInteractor = mock<NetworkDataSyncInteractor>()
    private val networkTokenRepository = mock<NetworkTokenRepository>()
    private val progressiveHistory = mock<com.ruuvi.station.history.ProgressiveHistoryRepository>()
    private val interactor = NetworkSignInInteractor(
        tagRepository = mock(),
        networkInteractor = networkInteractor,
        networkDataSyncInteractor = networkDataSyncInteractor,
        networkTokenRepository = networkTokenRepository,
        networkRequestRepository = mock(),
        sensorSettingsRepository = mock(),
        pushRegisterInteractor = pushRegisterInteractor,
        preferencesRepository = mock(),
        progressiveHistory = progressiveHistory,
    )

    @Test
    fun `sign out deletes downloaded cloud history after the token is cleared`() {
        val events = mutableListOf<String>()
        whenever(networkDataSyncInteractor.stopSync(any())) doAnswer {
            runBlocking { it.getArgument<suspend () -> Unit>(0).invoke() }
            Job().also { job -> job.complete() }
        }
        whenever(networkTokenRepository.clearTokenInfo()) doAnswer { events += "token cleared" }
        runBlocking { whenever(progressiveHistory.removeObsolete()) doAnswer { events += "history removed" } }
        val finished = CountDownLatch(1)
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            interactor.signOut { finished.countDown() }
            assertTrue(finished.await(10, TimeUnit.SECONDS))
        } finally { Dispatchers.resetMain() }
        // With the token still stored the archive would count as the current session's.
        assertEquals(listOf("token cleared", "history removed"), events)
    }

    @Test
    fun `successful response with data signs in`() {
        assertEquals(listOf<UiText?>(null), signIn(successResponse()))

        verify(networkInteractor, times(1)).verifyUser(eq(CODE), eq(EMAIL), any())
        verify(pushRegisterInteractor, times(1)).checkAndRegisterDeviceToken()
    }

    @Test
    fun `body without result is not a sign in`() {
        val response: UserVerifyResponse = Gson().fromJson(
            """{"data":{"email":"$EMAIL","accessToken":"token","newUser":false}}""",
            object : TypeToken<UserVerifyResponse>() {}.type
        )

        assertEquals(listOf<UiText?>(UNKNOWN_ERROR), signIn(response))

        verify(pushRegisterInteractor, never()).checkAndRegisterDeviceToken()
    }

    @Test
    fun `successful response without data is not a sign in`() {
        assertEquals(listOf<UiText?>(UNKNOWN_ERROR), signIn(successResponse().copy(data = null)))

        verify(pushRegisterInteractor, never()).checkAndRegisterDeviceToken()
    }

    @Test
    fun `missing response shows the unknown error`() {
        assertEquals(listOf<UiText?>(UNKNOWN_ERROR), signIn(null))

        verify(pushRegisterInteractor, never()).checkAndRegisterDeviceToken()
    }

    @Test
    fun `error without a message shows the unknown error`() {
        val response = successResponse().copy(result = RuuviNetworkResponse.errorResult, data = null)

        assertEquals(listOf<UiText?>(UNKNOWN_ERROR), signIn(response))
    }

    @Test
    fun `error message is passed on`() {
        val response = successResponse().copy(
            result = RuuviNetworkResponse.errorResult,
            error = "That code is incorrect.",
            data = null,
            code = NetworkResponseLocalizer.ER_TOKEN_EXPIRED,
            subCode = NetworkResponseLocalizer.ER_SUB_INVALID_CODE,
        )

        assertEquals(listOf<UiText?>(UiText.DynamicString("That code is incorrect.")), signIn(response))

        verify(pushRegisterInteractor, never()).checkAndRegisterDeviceToken()
    }

    private fun signIn(response: UserVerifyResponse?): List<UiText?> {
        val onResult = argumentCaptor<(UserVerifyResponse?) -> Unit>()
        whenever(networkInteractor.verifyUser(any(), any(), onResult.capture())) doAnswer {
            onResult.lastValue(response)
        }
        val results = mutableListOf<UiText?>()
        interactor.signIn(CODE, EMAIL) { results.add(it) }
        return results
    }

    private fun successResponse(): UserVerifyResponse =
        RuuviNetworkResponse(
            result = RuuviNetworkResponse.successResult,
            error = "",
            data = UserVerifyResponseBody(email = EMAIL, accessToken = "token", newUser = false),
            code = null,
        )

    private companion object {
        const val CODE = "AB12"
        const val EMAIL = "user@example.com"
        val UNKNOWN_ERROR = UiText.StringResource(R.string.unknown_error)
    }
}
