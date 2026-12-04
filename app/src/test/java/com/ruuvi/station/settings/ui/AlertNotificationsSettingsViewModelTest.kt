package com.ruuvi.station.settings.ui

import com.ruuvi.station.settings.domain.AppSettingsInteractor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class AlertNotificationsSettingsViewModelTest {

    private lateinit var interactor: AppSettingsInteractor
    private lateinit var viewModel: AlertNotificationsSettingsViewModel

    @Before
    fun setUp() {
        interactor = mock()
        whenever(interactor.isLimitLocalAlertsEnabled()).thenReturn(false)
        whenever(interactor.isEmailAlerts()).thenReturn(false)
        whenever(interactor.isPushAlerts()).thenReturn(false)

        viewModel = AlertNotificationsSettingsViewModel(interactor)
    }

    @Test
    fun `initial state flow values match interactor defaults`() {
        assertFalse(viewModel.limitLocalAlerts.value)
        assertFalse(viewModel.emailAlerts.value)
        assertFalse(viewModel.pushAlerts.value)
    }

    @Test
    fun `setLimitLocalAlerts updates state flow and interactor`() {
        whenever(interactor.isLimitLocalAlertsEnabled()).thenReturn(true)
        viewModel.setLimitLocalAlerts(true)

        verify(interactor).setLimitLocalAlertsEnabled(true)
        assertTrue(viewModel.limitLocalAlerts.value)
    }

    @Test
    fun `setEmailAlerts updates state flow and interactor`() {
        whenever(interactor.isEmailAlerts()).thenReturn(true)
        viewModel.setEmailAlerts(true)

        verify(interactor).setEmailAlerts(true)
        assertTrue(viewModel.emailAlerts.value)
    }

    @Test
    fun `setPushAlerts updates state flow and interactor`() {
        whenever(interactor.isPushAlerts()).thenReturn(true)
        viewModel.setPushAlerts(true)

        verify(interactor).setPushAlerts(true)
        assertTrue(viewModel.pushAlerts.value)
    }
}
