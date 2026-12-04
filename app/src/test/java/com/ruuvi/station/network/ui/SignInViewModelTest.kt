package com.ruuvi.station.network.ui

import com.ruuvi.station.R
import com.ruuvi.station.app.ui.UiEvent
import com.ruuvi.station.app.ui.UiText
import com.ruuvi.station.network.data.NetworkSyncEvent
import com.ruuvi.station.network.data.request.UserRegisterRequest
import com.ruuvi.station.network.domain.NetworkDataSyncInteractor
import com.ruuvi.station.network.domain.NetworkSignInInteractor
import com.ruuvi.station.network.domain.RuuviNetworkInteractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class SignInViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val networkInteractor = mock<RuuviNetworkInteractor>()
    private val networkSignInInteractor = mock<NetworkSignInInteractor>()
    private val networkDataSyncInteractor = mock<NetworkDataSyncInteractor>()
    private lateinit var viewModel: SignInViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        viewModel = SignInViewModel(networkInteractor, networkSignInInteractor, networkDataSyncInteractor)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `code is verified with the trimmed e-mail the code was requested for`() = runTest(dispatcher) {
        viewModel.submitEmail("  $EMAIL \n")

        assertEquals(EMAIL, viewModel.email.value)
        verify(networkInteractor, times(1)).registerUser(eq(UserRegisterRequest(EMAIL)), any())

        viewModel.verifyCode(CODE)

        verify(networkSignInInteractor, times(1)).signIn(eq(CODE), eq(EMAIL), any())
    }

    @Test
    fun `code is not verified without an e-mail and the user is sent back to the e-mail page`() = runTest(dispatcher) {
        val events = collectEvents()

        viewModel.verifyCode(CODE)

        verify(networkSignInInteractor, never()).signIn(anyOrNull(), anyOrNull(), anyOrNull())
        assertEquals(listOf<UiEvent>(UiEvent.NavigateUp), events)
    }

    @Test
    fun `code is not verified with a blank e-mail`() = runTest(dispatcher) {
        viewModel.submitEmail("   ")
        val events = collectEvents()

        viewModel.verifyCode(CODE)

        verify(networkSignInInteractor, never()).signIn(anyOrNull(), anyOrNull(), anyOrNull())
        assertEquals(listOf<UiEvent>(UiEvent.NavigateUp), events)
    }

    @Test
    fun `successful verification finishes after sensors sync and clears the code`() = runTest(dispatcher) {
        val syncEvents = MutableSharedFlow<NetworkSyncEvent>()
        whenever(networkDataSyncInteractor.syncEvents).thenReturn(syncEvents)
        whenever(networkSignInInteractor.signIn(eq(CODE), eq(EMAIL), any())) doAnswer { invocation ->
            invocation.getArgument<(UiText?) -> Unit>(2)(null)
        }
        viewModel.submitEmail(EMAIL)
        val events = collectEvents()
        val tokenProcessed = mutableListOf<Boolean>()
        backgroundScope.launch(dispatcher) { viewModel.tokenProcessed.toList(tokenProcessed) }

        viewModel.verifyCode(CODE)

        verify(networkDataSyncInteractor, times(1)).syncNetworkData()
        assertEquals(listOf<UiEvent>(UiEvent.Progress(true, null)), events)
        assertTrue(tokenProcessed.isEmpty())

        syncEvents.emit(NetworkSyncEvent.SensorsSynced)

        assertEquals(
            listOf(UiEvent.Progress(true, null), UiEvent.Progress(false, null), UiEvent.Finish),
            events,
        )
        assertEquals(listOf(true), tokenProcessed)
        assertEquals(0, syncEvents.subscriptionCount.value)
    }

    @Test
    fun `failed verification shows the error and clears the code without navigating`() = runTest(dispatcher) {
        val error = UiText.StringResource(R.string.cloud_er_sub_code_expired)
        val onResult = argumentCaptor<(UiText?) -> Unit>()
        whenever(networkSignInInteractor.signIn(any(), any(), onResult.capture())) doAnswer {
            onResult.lastValue(error)
        }
        viewModel.submitEmail(EMAIL)
        val events = collectEvents()
        val tokenProcessed = mutableListOf<Boolean>()
        backgroundScope.launch(dispatcher) { viewModel.tokenProcessed.toList(tokenProcessed) }

        viewModel.verifyCode(CODE)

        assertEquals(listOf(UiEvent.ShowToast(error)), events.filterIsInstance<UiEvent.ShowToast>())
        assertTrue(events.none { it is UiEvent.Navigate || it is UiEvent.NavigateUp || it is UiEvent.Finish })
        assertEquals(UiEvent.Progress(false, null), events.last { it is UiEvent.Progress })
        assertEquals(listOf(true), tokenProcessed)
        verify(networkDataSyncInteractor, never()).syncNetworkData()
    }

    private fun TestScope.collectEvents(): List<UiEvent> {
        val events = mutableListOf<UiEvent>()
        backgroundScope.launch(dispatcher) { viewModel.uiEvent.toList(events) }
        return events
    }

    private companion object {
        const val CODE = "AB12"
        const val EMAIL = "user@example.com"
    }
}
