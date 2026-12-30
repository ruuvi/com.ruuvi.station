package com.ruuvi.station.settings.ui

import com.ruuvi.station.settings.domain.AppSettingsInteractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ChartSettingsViewModelTest {

    private lateinit var interactor: AppSettingsInteractor
    private lateinit var viewModel: ChartSettingsViewModel

    @Before
    fun setUp() {
        interactor = mock()
        whenever(interactor.getGraphViewPeriod()).thenReturn(2)
        whenever(interactor.isShowAllGraphPoint()).thenReturn(false)
        whenever(interactor.graphDrawDots()).thenReturn(true)

        viewModel = ChartSettingsViewModel(interactor)
    }

    @Test
    fun `setViewPeriod updates interactor and state flow`() {
        whenever(interactor.getGraphViewPeriod()).thenReturn(5)
        viewModel.setViewPeriod(5)

        verify(interactor).setGraphViewPeriod(5)
        assertEquals(5, viewModel.viewPeriod.value)
    }

    @Test
    fun `setShowAllPoints updates interactor and state flow`() {
        whenever(interactor.isShowAllGraphPoint()).thenReturn(true)
        viewModel.setShowAllPoints(true)

        verify(interactor).setIsShowAllGraphPoint(true)
        assertTrue(viewModel.showAllPoints.value)
    }

    @Test
    fun `setDrawDots updates interactor and state flow`() {
        whenever(interactor.graphDrawDots()).thenReturn(true)
        viewModel.setDrawDots(true)

        verify(interactor).setGraphDrawDots(true)
        assertTrue(viewModel.drawDots.value)
    }
}
