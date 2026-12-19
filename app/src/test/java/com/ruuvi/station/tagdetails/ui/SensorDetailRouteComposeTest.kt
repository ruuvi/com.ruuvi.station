package com.ruuvi.station.tagdetails.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import com.ruuvi.station.R
import com.ruuvi.station.alarm.domain.AlarmSensorStatus
import com.ruuvi.station.alarm.ui.AlarmItemsViewModel
import com.ruuvi.station.app.ui.UiText
import com.ruuvi.station.app.ui.theme.RuuviStationTheme
import com.ruuvi.station.app.ui.theme.darkPalette
import com.ruuvi.station.app.ui.theme.lightPalette
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tag.domain.ruuviTagPreview
import com.ruuvi.station.tagsettings.ui.RemoveSensorViewModel
import com.ruuvi.station.tagsettings.ui.TagSettingsViewModel
import com.ruuvi.station.tagsettings.ui.led_control.LedControlViewModel
import com.ruuvi.station.tagsettings.ui.notes.NotesViewModel
import com.ruuvi.station.tagsettings.ui.visible_measurements.VisibleMeasurementsViewModel
import com.ruuvi.station.util.Period
import com.ruuvi.station.util.ui.RuuviToast
import com.ruuvi.station.util.ui.latestToastText
import com.ruuvi.station.util.ui.toastShownCount
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.never
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-mdpi")
class SensorDetailRouteComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val sensors = MutableStateFlow<List<RuuviTag>>(emptyList())
    private val selectedSensorFlow = MutableStateFlow<String?>(null)
    private val historySyncSensorIds = MutableStateFlow<Set<String>>(emptySet())
    private val viewModel = mock<SensorCardViewModel>() {
        on { sensorsFlow } doReturn sensors
        on { selectedSensor } doReturn selectedSensorFlow
        on { chartViewPeriod } doReturn MutableStateFlow(Period.Day1)
        on { historyAllowances } doReturn MutableStateFlow<Map<String, Int>>(emptyMap())
        on { historyState } doReturn MutableStateFlow(com.ruuvi.station.history.HistoryController.State())
        on { historySetupError } doReturn MutableStateFlow<String?>(null)
        on { customHistorySelection } doReturn MutableStateFlow<com.ruuvi.station.history.HistoryWindow?>(null)
        on { historyExporting } doReturn MutableStateFlow(false)
        on { syncInProgress } doReturn MutableStateFlow(false)
        on { historySyncSensorIds } doReturn historySyncSensorIds
        on { showChartStats } doReturn MutableStateFlow(false)
        on { chartSizeLevel } doReturn MutableStateFlow(0)
        on { initialSensorId } doReturn null
        on { sensorDataTimeoutSeconds } doReturn 60
        on { getGattEvents(org.mockito.kotlin.any()) } doReturn MutableStateFlow(SyncStatus(sensorId = "", syncInProgress = false, statusMessage = UiText.EmptyString))
        on { historyUpdater(org.mockito.kotlin.any()) } doReturn MutableStateFlow(mutableListOf())
        on { getChartCleared(org.mockito.kotlin.any()) } doReturn MutableSharedFlow()
        on { getChartData(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any()) } doReturn flowOf(com.ruuvi.station.vico.model.ChartData(emptyList(), 0.0, 0.0))
        on { scrollToChartEvent } doReturn MutableSharedFlow()
        on { syncCloudHistory(org.mockito.kotlin.any()) } doReturn emptyFlow()
    }

    @Test
    fun `route follows sensor emissions external selection and title paging`() {
        compose.setContent {
            SensorDetailRoute(
                viewModel = viewModel,
                startDestination = SensorDetailStartDestination(SensorDetailDestination.CARD),
                viewModelProvider = viewModelProvider(),
                unitsConverter = mock(),
                useNewSensorCard = true,
                onFinish = {},
            )
        }

        compose.onNodeWithContentDescription("Sensor One").assertDoesNotExist()

        compose.runOnIdle {
            sensors.value = listOf(sensor("one", "Sensor One"), sensor("two", "Sensor Two"))
            selectedSensorFlow.value = "one"
        }
        settleAnimations()
        compose.onNodeWithContentDescription("Sensor One").assertExists()

        compose.runOnIdle { selectedSensorFlow.value = "two" }
        settleAnimations()
        compose.onNodeWithContentDescription("Sensor Two").assertExists()
        verify(viewModel, atLeastOnce()).saveSelected("two")

        compose.runOnIdle { selectedSensorFlow.value = "missing" }
        compose.waitForIdle()
        verify(viewModel, atLeastOnce()).saveSelected("two")

        compose.runOnIdle { selectedSensorFlow.value = "one" }
        settleAnimations()
        compose.onNodeWithContentDescription("Sensor One")
            .performTouchInput { swipeLeft() }
        settleAnimations()
        compose.onNodeWithContentDescription("Sensor Two").assertExists()

        compose.onNodeWithContentDescription(compose.activity.getString(R.string.previous_sensor)).performClick()
        settleAnimations()
        compose.onNodeWithContentDescription("Sensor One").assertExists()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.next_sensor)).performClick()
        settleAnimations()

        compose.onNodeWithContentDescription("Sensor Two").assertExists()
        verify(viewModel, atLeast(2)).saveSelected("two")
    }

    @Test
    fun `card destination renders through navigation bar inset path`() {
        val sensor = sensor("one", "Sensor One")
        sensors.value = listOf(sensor)
        selectedSensorFlow.value = sensor.id

        compose.setContent {
            SensorDetailRoute(
                viewModel = viewModel,
                startDestination = SensorDetailStartDestination(SensorDetailDestination.CARD),
                viewModelProvider = viewModelProvider(),
                unitsConverter = mock(),
                useNewSensorCard = true,
                onFinish = {},
            )
        }

        settleAnimations()
        compose.onNodeWithContentDescription("Sensor One").assertExists()
    }

    @Test
    fun `nested settings follow app theme while root keeps forced dark theme`() {
        var nestedSettings by mutableStateOf(true)
        var appDarkTheme by mutableStateOf(false)
        var observedBackground = lightPalette.background

        compose.setContent {
            SensorDetailContentTheme(
                nestedSettings = nestedSettings,
                appDarkTheme = appDarkTheme,
                rootDarkTheme = true,
            ) {
                val background = RuuviStationTheme.colors.background
                SideEffect {
                    observedBackground = background
                }
            }
        }

        compose.runOnIdle {
            assertEquals(lightPalette.background, observedBackground)
            appDarkTheme = true
        }
        compose.runOnIdle {
            assertEquals(darkPalette.background, observedBackground)
            appDarkTheme = false
            nestedSettings = false
        }
        compose.runOnIdle {
            assertEquals(darkPalette.background, observedBackground)
        }
    }

    @Test
    fun `destination selection resets nested route and back returns to settings root`() {
        val sensor = sensor("one", "Sensor One")
        val removeSensorViewModel = removeSensorViewModel(sensor)
        val settingsViewModel = tagSettingsViewModel(sensor)
        var finishCalls = 0
        sensors.value = listOf(sensor)
        selectedSensorFlow.value = sensor.id

        compose.setContent {
            SensorDetailRoute(
                viewModel = viewModel,
                startDestination = SensorDetailStartDestination(SensorDetailDestination.CARD),
                viewModelProvider = viewModelProvider(
                    settingsViewModel = settingsViewModel,
                    removeSensorViewModel = removeSensorViewModel,
                ),
                unitsConverter = mock(),
                useNewSensorCard = true,
                onFinish = { finishCalls++ },
            )
        }

        compose.onNodeWithContentDescription(
            compose.activity.getString(R.string.full_image_view),
        ).performClick()
        compose.onNodeWithContentDescription(
            compose.activity.getString(R.string.sensor_settings),
        ).performClick()
        settleAnimations()

        compose.onNodeWithText(compose.activity.getString(R.string.remove))
            .performScrollTo()
            .performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.remove_this_sensor))
            .performScrollTo()
            .performClick()
        settleAnimations()
        compose.onNodeWithText(
            compose.activity.getString(R.string.remove_local_sensor_description),
        ).assertExists()

        compose.runOnIdle {
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        settleAnimations()

        compose.onNodeWithText(compose.activity.getString(R.string.tag_name)).assertExists()
        compose.runOnIdle { assertEquals(0, finishCalls) }
    }

    @Test
    fun `refreshing a stale sensor hides its stale toast`() {
        val staleMessage = compose.activity.getString(R.string.sensor_measurements_outdated)
        val staleSensor = sensor("one", "Sensor One").copy(
            latestMeasurement = ruuviTagPreview.latestMeasurement?.copy(updatedAt = Date(0)),
        )
        sensors.value = listOf(staleSensor)
        selectedSensorFlow.value = staleSensor.id

        compose.setContent {
            SensorDetailRoute(
                viewModel = viewModel,
                startDestination = SensorDetailStartDestination(SensorDetailDestination.CARD),
                viewModelProvider = viewModelProvider(),
                unitsConverter = mock(),
                useNewSensorCard = true,
                onFinish = {},
            )
        }

        RuuviToast.cancel()
        val shownBefore = toastShownCount()
        compose.onNodeWithContentDescription(staleMessage).performClick()
        compose.runOnIdle {
            assertEquals(staleMessage, latestToastText())
            assertTrue(RuuviToast.isShowing(staleMessage))
        }

        // A second tap while the toast is visible does not show it again.
        compose.onNodeWithContentDescription(staleMessage).performClick()
        compose.runOnIdle { assertEquals(shownBefore + 1, toastShownCount()) }

        compose.runOnIdle {
            sensors.value = listOf(
                staleSensor.copy(
                    latestMeasurement = staleSensor.latestMeasurement?.copy(updatedAt = Date()),
                ),
            )
        }
        compose.waitForIdle()

        compose.runOnIdle { assertFalse(RuuviToast.isShowing()) }
    }

    @Test
    fun `leaving sensor details hides its stale toast`() {
        val staleMessage = compose.activity.getString(R.string.sensor_measurements_outdated)
        val staleSensor = sensor("one", "Sensor One").copy(
            latestMeasurement = ruuviTagPreview.latestMeasurement?.copy(updatedAt = Date(0)),
        )
        sensors.value = listOf(staleSensor)
        selectedSensorFlow.value = staleSensor.id

        compose.setContent {
            SensorDetailRoute(
                viewModel = viewModel,
                startDestination = SensorDetailStartDestination(SensorDetailDestination.CARD),
                viewModelProvider = viewModelProvider(),
                unitsConverter = mock(),
                useNewSensorCard = true,
                onFinish = {},
            )
        }

        RuuviToast.cancel()
        compose.onNodeWithContentDescription(staleMessage).performClick()
        compose.runOnIdle { assertTrue(RuuviToast.isShowing(staleMessage)) }

        // Back or Home stops the screen without changing the sensor or destination.
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)

        assertFalse(RuuviToast.isShowing(staleMessage))
    }

    @Test
    fun `nested light settings use dark status bar icons and back finishes launch flow`() {
        val sensor = sensor("one", "Sensor One")
        val removeSensorViewModel = removeSensorViewModel(sensor)
        var finishCalls = 0
        sensors.value = listOf(sensor)
        selectedSensorFlow.value = sensor.id

        compose.setContent {
            SensorDetailRoute(
                viewModel = viewModel,
                startDestination = SensorCardOpenType.REMOVE.resolveStartDestination(false),
                viewModelProvider = viewModelProvider(
                    removeSensorViewModel = removeSensorViewModel,
                ),
                unitsConverter = mock(),
                useNewSensorCard = true,
                onFinish = { finishCalls++ },
            )
        }

        compose.onNodeWithText(compose.activity.getString(R.string.remove)).assertExists()
        compose.runOnIdle {
            val window = compose.activity.window
            assertTrue(
                WindowCompat.getInsetsController(window, window.decorView)
                    .isAppearanceLightStatusBars,
            )
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        compose.runOnIdle { assertEquals(1, finishCalls) }
    }

    @Test
    fun `longer history owns graph downloads across paging and resume without the legacy loader`() {
        val firstSensor = sensor("one", "Sensor One")
        val secondSensor = sensor("two", "Sensor Two")
        val collected = mutableListOf<String>()
        whenever(viewModel.usesLongerHistory(org.mockito.kotlin.any())).thenReturn(true)
        whenever(viewModel.historyAllowances).thenReturn(MutableStateFlow(mapOf(firstSensor.id to 1096)))
        whenever { viewModel.observeLongerHistory(org.mockito.kotlin.any()) } doSuspendableAnswer { invocation ->
            collected += invocation.getArgument<String>(0)
            kotlinx.coroutines.awaitCancellation()
        }
        sensors.value = listOf(firstSensor, secondSensor)
        selectedSensorFlow.value = firstSensor.id
        compose.setContent {
            SensorDetailRoute(viewModel = viewModel,
                startDestination = SensorDetailStartDestination(SensorDetailDestination.HISTORY),
                viewModelProvider = viewModelProvider(), unitsConverter = mock(),
                useNewSensorCard = true, onFinish = {})
        }
        settleAnimations()
        compose.runOnIdle { assertEquals(listOf(firstSensor.id), collected) }
        compose.onAllNodes(hasTestTag("historyCalendar")).assertCountEquals(1)
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.next_sensor)).performClick()
        settleAnimations()
        compose.runOnIdle { assertEquals(listOf(firstSensor.id, secondSensor.id), collected) }
        // Only the first sensor's plan has answered: the second offers no cloud durations from it.
        compose.onAllNodes(hasTestTag("historyCalendar")).assertCountEquals(0)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        settleAnimations()
        compose.runOnIdle {
            assertEquals(listOf(firstSensor.id, secondSensor.id, secondSensor.id), collected)
            verify(viewModel, never()).syncCloudHistory(org.mockito.kotlin.any())
        }
    }

    @Test
    fun `history sync follows the selected sensor and refreshes on resume`() {
        val firstSensor = sensor("one", "Sensor One")
        val secondSensor = sensor("two", "Sensor Two")
        val collectedSensorIds = mutableListOf<String>()
        for (sensor in listOf(firstSensor, secondSensor)) {
            whenever(viewModel.syncCloudHistory(sensor.id)).thenReturn(flow {
                collectedSensorIds.add(sensor.id)
                emit(true)
            })
        }
        sensors.value = listOf(firstSensor, secondSensor)
        selectedSensorFlow.value = firstSensor.id

        compose.setContent {
            SensorDetailRoute(
                viewModel = viewModel,
                startDestination = SensorDetailStartDestination(SensorDetailDestination.HISTORY),
                viewModelProvider = viewModelProvider(),
                unitsConverter = mock(),
                useNewSensorCard = true,
                onFinish = {},
            )
        }

        settleAnimations()
        compose.runOnIdle { assertEquals(listOf(firstSensor.id), collectedSensorIds) }

        compose.onNodeWithContentDescription(compose.activity.getString(R.string.next_sensor)).performClick()
        settleAnimations()
        compose.runOnIdle { assertEquals(listOf(firstSensor.id, secondSensor.id), collectedSensorIds) }

        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        settleAnimations()

        compose.runOnIdle {
            assertEquals(listOf(firstSensor.id, secondSensor.id, secondSensor.id), collectedSensorIds)
        }
    }

    @Test
    fun `header spinner shows while the shown sensor's history downloads`() {
        val firstSensor = sensor("one", "Sensor One")
        val secondSensor = sensor("two", "Sensor Two")
        sensors.value = listOf(firstSensor, secondSensor)
        selectedSensorFlow.value = firstSensor.id
        val spinner = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)

        compose.setContent {
            SensorDetailRoute(
                viewModel = viewModel,
                startDestination = SensorDetailStartDestination(SensorDetailDestination.HISTORY),
                viewModelProvider = viewModelProvider(),
                unitsConverter = mock(),
                useNewSensorCard = true,
                onFinish = {},
            )
        }
        settleAnimations()
        compose.onAllNodes(spinner).assertCountEquals(0)

        historySyncSensorIds.value = setOf(firstSensor.id)
        settleAnimations()
        compose.onAllNodes(spinner).assertCountEquals(1)

        // Another sensor's download does not show for the one on screen.
        historySyncSensorIds.value = setOf(secondSensor.id)
        settleAnimations()
        compose.onAllNodes(spinner).assertCountEquals(0)

        selectedSensorFlow.value = secondSensor.id
        settleAnimations()
        compose.onAllNodes(spinner).assertCountEquals(1)

        historySyncSensorIds.value = emptySet()
        settleAnimations()
        compose.onAllNodes(spinner).assertCountEquals(0)
    }

    private fun settleAnimations() {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun sensor(id: String, displayName: String) = RuuviTag(
        id = id,
        name = displayName,
        displayName = displayName,
        temperatureOffset = null,
        humidityOffset = null,
        pressureOffset = null,
        defaultBackground = R.drawable.new_bg2,
        userBackground = null,
        networkBackground = null,
        alarmSensorStatus = AlarmSensorStatus.NoAlarms,
        lastSync = null,
        networkLastSync = null,
        networkSensor = false,
        owner = null,
        subscriptionName = null,
        firmware = null,
        defaultDisplayOrder = true,
        displayOrder = emptyList(),
        possibleDisplayOptions = emptyList(),
        description = null,
        valuesToDisplay = emptyList(),
        latestMeasurement = null,
    )

    private fun removeSensorViewModel(sensor: RuuviTag) =
        mock<RemoveSensorViewModel>() {
            on { sensorState } doReturn MutableStateFlow(sensor)
            on { sensorOwnedByUser } doReturn MutableStateFlow(false)
            on { removeWithCloudData } doReturn MutableStateFlow(false)
        }

    private fun tagSettingsViewModel(sensor: RuuviTag) =
        mock<TagSettingsViewModel>() {
            on { sensorState } doReturn MutableStateFlow(sensor)
            on { userLoggedIn } doReturn MutableStateFlow(false)
            on { sensorShared } doReturn MutableStateFlow(UiText.EmptyString)
            on { sensorOwnedByUser } doReturn flowOf(false)
            on { sensorOwnedOrOffline } doReturn flowOf(false)
            on { isLowBattery } doReturn flowOf(false)
            on { firmware } doReturn flowOf(null)
            on { askToClaim } doReturn MutableSharedFlow()
            on { uiEvent } doReturn MutableSharedFlow()
        }

    private fun viewModelProvider(
        settingsViewModel: TagSettingsViewModel = mock(),
        removeSensorViewModel: RemoveSensorViewModel = mock(),
    ) = SensorDetailViewModelProvider(
        settings = { settingsViewModel },
        alerts = { mock<AlarmItemsViewModel>() },
        removeSensor = { removeSensorViewModel },
        visibleMeasurements = { mock<VisibleMeasurementsViewModel>() },
        ledControl = { mock<LedControlViewModel>() },
        notes = { mock<NotesViewModel>() },
    )
}
