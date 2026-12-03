package com.ruuvi.station.app.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.ruuvi.station.R
import com.ruuvi.station.alarm.domain.AlarmSensorStatus
import com.ruuvi.station.alarm.domain.AlarmType
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.app.ui.theme.lightPalette
import com.ruuvi.station.dashboard.ui.ItemBottomUpdatedInfo
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tag.domain.ruuviTagPreview
import com.ruuvi.station.tag.domain.sensorMeasurementsPreview
import com.ruuvi.station.tagdetails.ui.SensorCardBottom
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS")
class GatewayTimestampColorComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `dashboard shows alert color when the offline alert triggers and the warning icon after an hour`() {
        assertOfflineIndicators(lightPalette.activeAlertThemed) { sensor, isStale ->
            ItemBottomUpdatedInfo(sensor = sensor, isStale = isStale)
        }
    }

    @Test
    fun `sensor details show alert color when the offline alert triggers and the warning icon after an hour`() {
        assertOfflineIndicators(lightPalette.activeAlert) { sensor, isStale ->
            SensorCardBottom(
                sensor = sensor,
                staleTimeoutSeconds = if (isStale) 60L else Long.MAX_VALUE,
                useDarkBackground = false,
            )
        }
    }

    private fun assertOfflineIndicators(
        alertColor: Color,
        footer: @Composable (RuuviTag, Boolean) -> Unit,
    ) {
        val now = System.currentTimeMillis()
        val recentCloudUpdate = Date(now - 30 * 60_000L)
        val oldCloudUpdate = Date(now - 90 * 60_000L)
        val activeOffline = AlarmSensorStatus.Triggered(setOf(AlarmType.OFFLINE))
        val activeTemperature = AlarmSensorStatus.Triggered(setOf(AlarmType.TEMPERATURE))
        compose.setContent {
            RuuviTheme(darkTheme = false) {
                Column {
                    Box(Modifier.testTag("offline_recent_cloud_update")) {
                        footer(sensorAt(recentCloudUpdate, recentCloudUpdate, activeOffline), false)
                    }
                    Box(Modifier.testTag("offline_old_cloud_update")) {
                        footer(sensorAt(Date(now), oldCloudUpdate, activeOffline), false)
                    }
                    Box(Modifier.testTag("temperature_alert")) {
                        footer(sensorAt(oldCloudUpdate, oldCloudUpdate, activeTemperature), true)
                    }
                    Box(Modifier.testTag("offline_with_stale_bluetooth")) {
                        footer(sensorAt(Date(now - 120_000L), recentCloudUpdate, activeOffline), true)
                    }
                }
            }
        }

        assertFooter("offline_recent_cloud_update", alertColor)
        assertFooter("offline_old_cloud_update", alertColor, R.string.alert_cloud_connection_title)
        assertFooter("temperature_alert", lightPalette.secondaryTextColor, R.string.sensor_measurements_outdated)
        assertFooter("offline_with_stale_bluetooth", alertColor, R.string.sensor_measurements_outdated)
    }

    private fun assertFooter(tag: String, expectedColor: Color, expectedWarning: Int? = null) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val inFooter = hasAnyAncestor(hasTestTag(tag))
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(inFooter and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(expectedColor, layouts.single().layoutInput.style.color)

        for (warning in listOf(R.string.alert_cloud_connection_title, R.string.sensor_measurements_outdated)) {
            val node = compose.onNode(inFooter and hasContentDescription(context.getString(warning)), useUnmergedTree = true)
            if (warning == expectedWarning) node.assertIsDisplayed() else node.assertDoesNotExist()
        }
    }

    private fun sensorAt(updatedAt: Date, networkLastSync: Date, alarmStatus: AlarmSensorStatus): RuuviTag =
        ruuviTagPreview.copy(
            networkLastSync = networkLastSync,
            alarmSensorStatus = alarmStatus,
            latestMeasurement = sensorMeasurementsPreview.copy(updatedAt = updatedAt),
        )
}
