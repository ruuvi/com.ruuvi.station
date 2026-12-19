package com.ruuvi.station.tagdetails.ui

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.dashboard.DashboardTapAction
import com.ruuvi.station.feature.data.FeatureFlag
import com.ruuvi.station.feature.domain.RuntimeBehavior
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.util.Period
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.bind
import org.kodein.di.factory
import org.kodein.di.singleton
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    application = SensorCardActivityTestApplication::class,
    sdk = [35],
)
class SensorCardActivityComposeWiringTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var application: SensorCardActivityTestApplication
    private lateinit var viewModel: SensorCardViewModel
    private lateinit var preferences: PreferencesRepository
    private lateinit var runtimeBehavior: RuntimeBehavior

    @Before
    fun setUp() {
        application = RuntimeEnvironment.getApplication() as SensorCardActivityTestApplication
        viewModel = mock()
        preferences = mock()
        runtimeBehavior = mock()

        whenever(viewModel.sensorsFlow).thenReturn(MutableStateFlow(emptyList()))
        whenever(viewModel.selectedSensor).thenReturn(MutableStateFlow(null))
        whenever(viewModel.chartViewPeriod).thenReturn(MutableStateFlow(Period.Day1))
        whenever(viewModel.historyAllowances).thenReturn(MutableStateFlow<Map<String, Int>>(emptyMap()))
        whenever(viewModel.historyState).thenReturn(MutableStateFlow(com.ruuvi.station.history.HistoryController.State()))
        whenever(viewModel.historySetupError).thenReturn(MutableStateFlow<String?>(null))
        whenever(viewModel.customHistorySelection).thenReturn(MutableStateFlow<com.ruuvi.station.history.HistoryWindow?>(null))
        whenever(viewModel.historyExporting).thenReturn(MutableStateFlow(false))
        whenever(viewModel.syncInProgress).thenReturn(MutableStateFlow(value = false))
        whenever(viewModel.historySyncSensorIds).thenReturn(MutableStateFlow(value = emptySet()))
        whenever(viewModel.showChartStats).thenReturn(MutableStateFlow(value = false))
        whenever(viewModel.chartSizeLevel).thenReturn(MutableStateFlow(0))
        whenever(preferences.getDashboardTapAction()).thenReturn(DashboardTapAction.SHOW_CHART)
        whenever(runtimeBehavior.isFeatureEnabled(FeatureFlag.NEW_SENSOR_CARD)).thenReturn(true)

        application.sensorCardViewModel = viewModel
        application.preferences = preferences
        application.runtimeBehavior = runtimeBehavior
        application.unitsConverter = mock()
        application.createdViewModelArguments = null
    }

    @Test
    fun `onCreate resolves dependencies and binds sensor id to the route view model`() {
        // Closed at the end so a later test that changes the night mode does not recreate it.
        Robolectric.buildActivity(
            SensorCardActivity::class.java,
            Intent(application, SensorCardActivity::class.java)
                .putExtra(SensorCardActivity.ARGUMENT_SENSOR_ID, SENSOR_ID),
        ).use { controller ->
            val activity = controller.setup().get()

            composeRule.waitForIdle()

            assertEquals(SENSOR_ID, application.createdViewModelArguments?.sensorId)
            assertFalse(activity.isFinishing)
            verify(preferences, times(1)).getDashboardTapAction()
            verify(runtimeBehavior, times(1)).isFeatureEnabled(FeatureFlag.NEW_SENSOR_CARD)
        }
    }

    private companion object {
        const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
    }
}

class SensorCardActivityTestApplication : Application(), DIAware {
    lateinit var sensorCardViewModel: SensorCardViewModel
    lateinit var preferences: PreferencesRepository
    lateinit var runtimeBehavior: RuntimeBehavior
    lateinit var unitsConverter: UnitsConverter
    var createdViewModelArguments: SensorCardViewModelArguments? = null

    override val di = DI.lazy {
        bind<PreferencesRepository>() with singleton { preferences }
        bind<RuntimeBehavior>() with singleton { runtimeBehavior }
        bind<UnitsConverter>() with singleton { unitsConverter }
        bind<SensorCardViewModel>() with factory { arguments: SensorCardViewModelArguments ->
            createdViewModelArguments = arguments
            sensorCardViewModel
        }
    }
}
