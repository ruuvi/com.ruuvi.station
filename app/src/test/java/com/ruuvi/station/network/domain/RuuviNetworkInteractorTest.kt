package com.ruuvi.station.network.domain

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.ruuvi.station.firebase.domain.FirebaseInteractor
import com.ruuvi.station.network.data.NetworkTokenInfo
import com.ruuvi.station.network.data.response.RuuviNetworkResponse
import com.ruuvi.station.network.data.response.UserVerifyResponse
import com.ruuvi.station.network.data.response.UserVerifyResponseBody
import org.junit.Assert.assertEquals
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
import org.mockito.kotlin.whenever

class RuuviNetworkInteractorTest {
    private val tokenRepository = mock<NetworkTokenRepository>()
    private val networkRepository = mock<RuuviNetworkRepository>()
    private val firebaseInteractor = mock<FirebaseInteractor>()
    private val networkResponseLocalizer = mock<NetworkResponseLocalizer>()
    private val interactor = RuuviNetworkInteractor(
        tokenRepository = tokenRepository,
        networkRepository = networkRepository,
        networkRequestExecutor = mock(),
        sensorSettingsRepository = mock(),
        firebaseInteractor = firebaseInteractor,
        networkResponseLocalizer = networkResponseLocalizer,
    )

    @Test
    fun `verifyUser sends the code with the e-mail and saves the token on success`() {
        val response = successResponse()

        assertEquals(listOf<UserVerifyResponse?>(response), verifyUser(response))

        verify(networkRepository, times(1)).verifyUser(eq(CODE), eq(EMAIL), any())
        verify(networkResponseLocalizer, times(1)).localizeResponse(response)
        verify(tokenRepository, times(1)).saveTokenInfo(NetworkTokenInfo(EMAIL, TOKEN))
        verify(firebaseInteractor, times(1)).logSignIn()
    }

    @Test
    fun `verifyUser does not save a token from a body without result`() {
        val response: UserVerifyResponse = Gson().fromJson(
            """{"data":{"email":"$EMAIL","accessToken":"$TOKEN","newUser":false}}""",
            object : TypeToken<UserVerifyResponse>() {}.type
        )

        assertEquals(listOf<UserVerifyResponse?>(response), verifyUser(response))

        assertNotSignedIn()
    }

    @Test
    fun `verifyUser does not save a token from an error response`() {
        verifyUser(successResponse().copy(result = RuuviNetworkResponse.errorResult))
        assertNotSignedIn()

        verifyUser(successResponse().copy(data = null))
        assertNotSignedIn()

        assertEquals(listOf<UserVerifyResponse?>(null), verifyUser(null))
        assertNotSignedIn()
    }

    private fun assertNotSignedIn() {
        verify(tokenRepository, never()).saveTokenInfo(anyOrNull())
        verify(firebaseInteractor, never()).logSignIn()
    }

    private fun verifyUser(response: UserVerifyResponse?): List<UserVerifyResponse?> {
        val onResult = argumentCaptor<(UserVerifyResponse?) -> Unit>()
        whenever(networkRepository.verifyUser(any(), any(), onResult.capture())) doAnswer {
            onResult.lastValue(response)
        }
        val results = mutableListOf<UserVerifyResponse?>()
        interactor.verifyUser(CODE, EMAIL) { results.add(it) }
        return results
    }

    private fun successResponse(): UserVerifyResponse =
        RuuviNetworkResponse(
            result = RuuviNetworkResponse.successResult,
            error = "",
            data = UserVerifyResponseBody(email = EMAIL, accessToken = TOKEN, newUser = false),
            code = null,
        )

    private companion object {
        const val CODE = "AB12"
        const val EMAIL = "user@example.com"
        const val TOKEN = "token"
    }
}
