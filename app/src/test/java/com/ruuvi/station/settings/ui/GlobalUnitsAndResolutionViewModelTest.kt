package com.ruuvi.station.settings.ui

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.ruuvi.station.settings.domain.AppSettingsInteractor
import com.ruuvi.station.settings.domain.ResolutionSettingsTarget
import com.ruuvi.station.units.model.Accuracy
import com.ruuvi.station.units.model.UnitType.HumidityUnit
import com.ruuvi.station.units.model.UnitType.PressureUnit
import com.ruuvi.station.units.model.UnitType.TemperatureUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class GlobalUnitsAndResolutionViewModelTest {

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private lateinit var appSettingsInteractor: AppSettingsInteractor
    private lateinit var viewModel: GlobalUnitsAndResolutionViewModel

    @Before
    fun setUp() {
        appSettingsInteractor = mock()
        whenever(appSettingsInteractor.getAccuracy(any())).thenReturn(Accuracy.Accuracy2)
        whenever(appSettingsInteractor.getAccuracyLiveData(any())).thenAnswer { MutableLiveData(Accuracy.Accuracy2) }
        viewModel = GlobalUnitsAndResolutionViewModel(appSettingsInteractor)
    }

    @Test
    fun `getAllHumidityUnits filters out DewPoint`() {
        whenever(appSettingsInteractor.getAllHumidityUnits()).thenReturn(listOf(
            HumidityUnit.Relative,
            HumidityUnit.Absolute,
            HumidityUnit.DewPoint
        ))

        val units = viewModel.getAllHumidityUnits()
        assertEquals(2, units.size)
        assertFalse(units.contains(HumidityUnit.DewPoint))
    }

    @Test
    fun `setTemperatureUnit delegates to interactor`() {
        viewModel.setTemperatureUnit(TemperatureUnit.Kelvin)
        verify(appSettingsInteractor).setTemperatureUnit(TemperatureUnit.Kelvin)
    }

    @Test
    fun `setHumidityUnit delegates to interactor`() {
        viewModel.setHumidityUnit(HumidityUnit.Absolute)
        verify(appSettingsInteractor).setHumidityUnit(HumidityUnit.Absolute)
    }

    @Test
    fun `setPressureUnit delegates to interactor`() {
        viewModel.setPressureUnit(PressureUnit.InchHg)
        verify(appSettingsInteractor).setPressureUnit(PressureUnit.InchHg)
    }

    @Test
    fun `setAccuracy delegates to interactor`() {
        viewModel.setAccuracy(ResolutionSettingsTarget.Temperature, Accuracy.Accuracy1)
        verify(appSettingsInteractor).setAccuracy(ResolutionSettingsTarget.Temperature, Accuracy.Accuracy1)
    }
}
