package com.ruuvi.station.dashboard.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import com.ruuvi.station.R
import com.ruuvi.station.alarm.domain.AlarmSensorStatus
import com.ruuvi.station.dashboard.DashboardTapAction
import com.ruuvi.station.dashboard.DashboardType
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.util.ui.UiTestApplication
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = UiTestApplication::class, sdk = [35], qualifiers = "en-rUS-w800dp-h360dp-land-mdpi")
class DashboardMenuComposeTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun landscapeMenuOpensOverSensorList() {
        checkMenu(listOf(sensor("AA:00", "Sensor A")))
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h800dp-port-mdpi")
    fun portraitMenuOpensOnEmptyDashboard() {
        checkMenu(emptyList())
    }

    private fun checkMenu(sensors: List<RuuviTag>) {
        val app = RuntimeEnvironment.getApplication() as UiTestApplication
        val model = mock<DashboardActivityViewModel>()
        app.dashboardViewModel = model
        app.preferences = mock()
        whenever(model.userEmail).thenReturn(mock())
        whenever(model.marketingConsent).thenReturn(mock())
        whenever(model.marketingConsentPrompt).thenReturn(MutableStateFlow(MarketingConsentPrompt.Hidden))
        whenever(model.signedInOnce).thenReturn(MutableStateFlow(true))
        whenever(model.bannerDisabled).thenReturn(MutableStateFlow(false))
        whenever(model.sensorsList).thenReturn(MutableStateFlow(sensors))
        whenever(model.staleSensorIds).thenReturn(MutableStateFlow(emptySet()))
        whenever(model.dataRefreshing).thenReturn(MutableStateFlow(false))
        whenever(model.syncEvents).thenReturn(MutableSharedFlow())
        whenever(model.syncInProgress).thenReturn(MutableStateFlow(false))
        whenever(model.dashboardType).thenReturn(MutableStateFlow(DashboardType.SIMPLE_VIEW))
        whenever(model.dashboardTapAction).thenReturn(MutableStateFlow(DashboardTapAction.OPEN_CARD))
        whenever(model.shouldAskNotificationPermission).thenReturn(MutableStateFlow(false))
        whenever(model.isMarketingConsentEnabled()).thenReturn(true)

        ActivityScenario.launch(DashboardActivity::class.java).use {
            val addSensor = compose.onNodeWithText(app.getString(R.string.menu_add_new_sensor))
            addSensor.assertIsNotDisplayed()
            compose.onNode(isRoot() and hasAnyDescendant(hasText(app.getString(R.string.menu_add_new_sensor))))
                .performTouchInput { click(Offset(28f, 48f)) }
            addSensor.assertIsDisplayed()
        }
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
}
