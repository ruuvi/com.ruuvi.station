package com.ruuvi.station.graph

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.Accuracy
import com.ruuvi.station.units.model.UnitType.HumidityUnit
import com.ruuvi.station.units.model.UnitType.TemperatureUnit
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChartUnitLabelComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `dew point chart label uses the global temperature unit`() {
        val preferences = mock<PreferencesRepository> {
            on { getTemperatureUnit() } doReturn TemperatureUnit.Fahrenheit
            on { getDewPointAccuracy() } doReturn Accuracy.Accuracy0
        }
        val activity = compose.activity
        val converter = UnitsConverter(activity, preferences)

        compose.setContent {
            RuuviTheme {
                ChartViewPrototype(
                    lineChart = remember { LineChart(activity) },
                    modifier = Modifier,
                    chartData = remember { mutableListOf(Entry(0f, 52f), Entry(60_000f, 54f)) },
                    unitsConverter = converter,
                    unitType = HumidityUnit.DewPoint,
                    alertTriggered = false,
                    graphDrawDots = false,
                    showChartStats = false,
                    limits = null,
                    from = 0L,
                    to = 60_000L,
                    sharedX = remember { mutableStateOf<Float?>(null) },
                )
            }
        }

        compose.onNodeWithText(activity.getString(TemperatureUnit.Fahrenheit.unit)).assertIsDisplayed()
        compose.onNodeWithText(activity.getString(HumidityUnit.DewPoint.unit)).assertDoesNotExist()
    }
}
