package com.ruuvi.station.settings.ui

import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.feature.data.FeatureFlag
import com.ruuvi.station.feature.domain.RuntimeBehavior
import com.ruuvi.station.settings.domain.AppSettingsInteractor
import com.ruuvi.station.units.model.UnitType.HumidityUnit
import com.ruuvi.station.units.model.UnitType.PressureUnit
import com.ruuvi.station.units.model.UnitType.TemperatureUnit
import com.ruuvi.station.util.BackgroundScanModes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class AppSettingsListViewModelTest {

    private lateinit var interactor: AppSettingsInteractor
    private lateinit var preferencesRepository: PreferencesRepository
    private lateinit var runtimeBehavior: RuntimeBehavior
    private lateinit var viewModel: AppSettingsListViewModel

    @Before
    fun setUp() {
        interactor = mock()
        preferencesRepository = mock()
        runtimeBehavior = mock()

        viewModel = AppSettingsListViewModel(
            interactor,
            preferencesRepository,
            runtimeBehavior
        )
    }

    @Test
    fun `getBackgroundScanMode returns interactor scan mode`() {
        whenever(interactor.getBackgroundScanMode()).thenReturn(BackgroundScanModes.BACKGROUND)
        assertEquals(BackgroundScanModes.BACKGROUND, viewModel.getBackgroundScanMode())
    }

    @Test
    fun `getBackgroundScanInterval returns interactor interval`() {
        whenever(interactor.getBackgroundScanInterval()).thenReturn(600)
        assertEquals(600, viewModel.getBackgroundScanInterval())
    }

    @Test
    fun `getGatewayUrl returns data forwarding url`() {
        whenever(interactor.getDataForwardingUrl()).thenReturn("https://example.com/api")
        assertEquals("https://example.com/api", viewModel.getGatewayUrl())
    }

    @Test
    fun `units methods return interactor units`() {
        whenever(interactor.getTemperatureUnit()).thenReturn(TemperatureUnit.Fahrenheit)
        whenever(interactor.getHumidityUnit()).thenReturn(HumidityUnit.Absolute)
        whenever(interactor.getPressureUnit()).thenReturn(PressureUnit.MmHg)

        assertEquals(TemperatureUnit.Fahrenheit, viewModel.getTemperatureUnit())
        assertEquals(HumidityUnit.Absolute, viewModel.getHumidityUnit())
        assertEquals(PressureUnit.MmHg, viewModel.getPressureUnit())
    }

    @Test
    fun `cloud mode settings delegate to interactor`() {
        whenever(interactor.isCloudModeEnabled()).thenReturn(true)
        whenever(interactor.shouldShowCloudMode()).thenReturn(true)

        assertTrue(viewModel.isCloudModeEnabled())
        assertTrue(viewModel.shouldShowCloudMode())

        viewModel.setIsCloudModeEnabled(false)
        verify(interactor).setIsCloudModeEnabled(false)
    }

    @Test
    fun `shouldShowGlobalUnitsSettings delegates to runtimeBehavior`() {
        whenever(runtimeBehavior.isFeatureEnabled(FeatureFlag.GLOBAL_UNITS_SETTINGS)).thenReturn(true)
        assertTrue(viewModel.shouldShowGlobalUnitsSettings())
        verify(runtimeBehavior).isFeatureEnabled(FeatureFlag.GLOBAL_UNITS_SETTINGS)
    }
}
