package com.ruuvi.station.tagdetails.ui

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.ruuvi.station.R
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.dashboard.ui.DashboardItem
import com.ruuvi.station.dashboard.ui.dashboard_elements.AQIDisplay
import com.ruuvi.station.dashboard.ui.dashboard_elements.BigValueDisplay
import com.ruuvi.station.dashboard.ui.dashboard_elements.BigValueExtDisplay
import com.ruuvi.station.dashboard.ui.dashboard_elements.IndexDisplay
import com.ruuvi.station.dashboard.ui.dashboard_elements.ValueDisplay
import com.ruuvi.station.tag.domain.ruuviTagPreview
import com.ruuvi.station.tagdetails.ui.elements.CircularAQIDisplay
import com.ruuvi.station.tagdetails.ui.elements.CircularIndexDisplay
import com.ruuvi.station.tagdetails.ui.elements.SensorCardLegacy
import com.ruuvi.station.tagdetails.ui.popup.SensorValueBottomSheet
import com.ruuvi.station.units.domain.aqi.AQI
import com.ruuvi.station.units.model.Accuracy
import com.ruuvi.station.units.model.EnvironmentValue
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.units.model.mouldRiskPresentation
import com.ruuvi.station.vico.model.ChartData
import com.ruuvi.station.vico.model.Segment
import com.ruuvi.station.vico.model.SegmentType
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-mdpi")
@OptIn(ExperimentalMaterial3Api::class)
class MouldRiskComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context get() = compose.activity
    private val index = UnitType.MouldRisk.Index
    private val mould = value(50.0, index)
    private val unavailable = mould.copy(
        valueWithoutUnit = "—",
        isAvailable = false,
        unavailableReason = R.string.mould_risk_missing_input,
    )
    private val temperature = value(20.0, UnitType.TemperatureUnit.Celsius, "°C")
    private val humidity = value(80.0, UnitType.HumidityUnit.Relative, "%")

    @Test
    fun `new sensor card opens the mould sheet and switches to its humidity input`() {
        val sensor = ruuviTagPreview.copy(
            valuesToDisplay = listOf(mould),
            latestMeasurement = ruuviTagPreview.latestMeasurement?.copy(
                temperature = temperature,
                humidity = humidity,
            ),
        )
        val chartRequests = mutableListOf<UnitType>()
        compose.setContent {
            RuuviTheme {
                SensorCard(
                    sensor = sensor,
                    getChartData = { _, unit, _ ->
                        chartRequests.add(unit)
                        emptyFlow()
                    },
                    scrollToChart = {},
                )
            }
        }

        compose.onNodeWithContentDescription(description("50", R.string.mould_risk_high))
            .assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.mould_risk_scale)).assertIsDisplayed()
        compose.onNode(hasText(humidity.valueWithoutUnit) and hasClickAction())
            .performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.mould_risk_scale)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(index, humidity.unitType), chartRequests) }
    }

    @Test
    fun `legacy card opens an unavailable mould reading from the secondary list`() {
        val sensor = ruuviTagPreview.copy(
            displayOrder = listOf(temperature.unitType, index),
            valuesToDisplay = listOf(temperature, unavailable),
            latestMeasurement = null,
        )
        compose.setContent {
            RuuviTheme {
                SensorCardLegacy(sensor = sensor, getChartData = { _, _, _ -> emptyFlow() }, scrollToChart = {})
            }
        }

        compose.onNode(category(R.string.mould_risk_unavailable) and hasClickAction())
            .performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.mould_risk_missing_input)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.popup_no_data)).assertIsDisplayed()
    }

    @Test
    fun `mould sheet displays historical data and follows the latest reading`() {
        val sensor = mutableStateOf(ruuviTagPreview.copy(valuesToDisplay = listOf(mould)))
        val history = ChartData(
            segments = listOf(Segment(listOf(0L, 60_000L), listOf(25.0, 50.0), SegmentType.Solid)),
            minValue = 25.0,
            maxValue = 50.0,
        )
        var requests = 0
        compose.setContent {
            RuuviTheme {
                SensorValueBottomSheet(
                    sensor = sensor.value,
                    unitType = index,
                    maxHeight = 600,
                    getChartData = { _, _, _ ->
                        requests++
                        flowOf(history)
                    },
                    scrollToChart = {},
                    onChangeValue = {},
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.mould_risk_scale)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.popup_no_data)).assertDoesNotExist()
        compose.runOnIdle { sensor.value = sensor.value.copy(valuesToDisplay = listOf(unavailable)) }
        compose.onNodeWithText(context.getString(R.string.mould_risk_missing_input)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test
    fun `dashboard exposes the index score and category across card styles`() {
        val aqi = AQI.getAQI(pm25 = 12.0, co2 = 600)
        compose.setContent {
            RuuviTheme {
                Column {
                    IndexDisplay(mould.mouldRiskPresentation(), alertTriggered = false)
                    IndexDisplay(unavailable.mouldRiskPresentation(), alertTriggered = false)
                    BigValueDisplay(mould, alertTriggered = false)
                    BigValueExtDisplay(mould, alertTriggered = false, showTitle = true)
                    ValueDisplay(mould, alertTriggered = false)
                    ValueDisplay(unavailable, alertTriggered = false, extended = true)
                    ValueDisplay(temperature, alertTriggered = false)
                    AQIDisplay(aqi, alertTriggered = true)
                }
            }
        }

        compose.onAllNodes(hasContentDescription(description("50", R.string.mould_risk_high)))
            .assertCountEquals(1)
        compose.onAllNodes(hasContentDescription(description("—", R.string.mould_risk_unavailable)))
            .assertCountEquals(1)
        compose.onAllNodes(category(R.string.mould_risk_high)).assertCountEquals(3)
        compose.onAllNodes(category(R.string.mould_risk_unavailable)).assertCountEquals(1)
        compose.onNodeWithText(temperature.valueWithoutUnit).assertExists()
    }

    @Test
    fun `circular gauge announces an unavailable index and preserves AQI semantics`() {
        val aqi = AQI.getAQI(pm25 = 12.0, co2 = 600)
        var clicks = 0
        compose.setContent {
            RuuviTheme {
                Column {
                    CircularIndexDisplay(
                        unavailable.mouldRiskPresentation(),
                        alertActive = false,
                        clickAction = { clicks++ },
                    )
                    CircularAQIDisplay(value(0.0, UnitType.AirQuality.AqiIndex), aqi, alertActive = true)
                }
            }
        }

        compose.onNodeWithContentDescription(description("—", R.string.mould_risk_unavailable)).performClick()
        compose.onNodeWithContentDescription(
            context.getString(R.string.index_accessibility, context.getString(R.string.air_quality),
                aqi.scoreString, 100, context.getString(aqi.descriptionRes)),
        ).assertExists()
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun `dashboard card keeps mould risk in the selected primary or secondary slot`() {
        val sensor = mutableStateOf(ruuviTagPreview.copy(valuesToDisplay = listOf(mould, temperature)))
        compose.setContent {
            RuuviTheme {
                DashboardItem(
                    lazyGridState = rememberLazyStaggeredGridState(),
                    itemIndex = 0,
                    sensor = sensor.value,
                    userEmail = null,
                    displacementOffset = null,
                    itemIsDragged = false,
                    setName = { _, _ -> },
                    moveItem = { _, _, _ -> },
                    getDefaultImageResource = { R.drawable.new_bg2 },
                    interactionEnabled = false,
                )
            }
        }

        compose.onNodeWithContentDescription(description("50", R.string.mould_risk_high)).assertExists()
        compose.runOnIdle { sensor.value = sensor.value.copy(valuesToDisplay = listOf(temperature, mould)) }
        compose.onNode(category(R.string.mould_risk_high)).assertExists()
        compose.onNodeWithContentDescription(description("50", R.string.mould_risk_high)).assertDoesNotExist()
    }

    private fun category(label: Int): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(label))

    private fun description(score: String, category: Int): String =
        context.getString(R.string.index_accessibility, context.getString(R.string.mould_risk_index),
            score, 100, context.getString(category))

    private fun value(number: Double, unitType: UnitType, unit: String = "") = EnvironmentValue(
        original = number,
        value = number,
        accuracy = Accuracy.Accuracy0,
        valueWithUnit = number.toInt().toString(),
        valueWithoutUnit = number.toInt().toString(),
        unitString = unit,
        unitType = unitType,
    )
}
