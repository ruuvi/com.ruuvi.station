package com.ruuvi.station.settings.ui

import com.ruuvi.station.settings.domain.AppSettingsInteractor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class CloudSettingsViewModelTest {

    private lateinit var interactor: AppSettingsInteractor
    private lateinit var viewModel: CloudSettingsViewModel

    @Before
    fun setUp() {
        interactor = mock()
        whenever(interactor.isCloudModeEnabled()).thenReturn(false)
        viewModel = CloudSettingsViewModel(interactor)
    }

    @Test
    fun `initial value reflects interactor state`() {
        assertFalse(viewModel.cloudModeEnabled.value)
    }

    @Test
    fun `setIsCloudModeEnabled updates interactor and state flow`() {
        whenever(interactor.isCloudModeEnabled()).thenReturn(true)
        viewModel.setIsCloudModeEnabled(true)

        verify(interactor).setIsCloudModeEnabled(true)
        assertTrue(viewModel.cloudModeEnabled.value)
    }
}
