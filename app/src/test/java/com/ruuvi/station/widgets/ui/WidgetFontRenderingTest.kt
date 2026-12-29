package com.ruuvi.station.widgets.ui

import android.app.Application
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import androidx.datastore.preferences.core.preferencesOf
import androidx.glance.appwidget.compose
import com.google.gson.Gson
import com.ruuvi.station.widgets.data.ComplexWidgetData
import com.ruuvi.station.widgets.data.SensorValue
import com.ruuvi.station.widgets.data.WidgetFontOffsets
import com.ruuvi.station.widgets.data.WidgetType
import com.ruuvi.station.widgets.ui.complexWidget.ComplexWidgetGlanceWidget
import com.ruuvi.station.widgets.ui.complexWidget.ComplexWidgetPrefKeys
import com.ruuvi.station.widgets.ui.simpleWidget.SimpleWidgetGlanceWidget
import com.ruuvi.station.widgets.ui.simpleWidget.SimpleWidgetPrefKeys
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetFontRenderingTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val enlarged = WidgetFontOffsets(3, 5, 2, 2, 1)

    private suspend fun simple(offsets: WidgetFontOffsets, type: WidgetType, width: Int): ViewGroup {
        val state = with(SimpleWidgetPrefKeys) {
            preferencesOf(
                sensorId to "sensor",
                displayName to "Kitchen",
                measurementType to type.code.toString(),
                measurementName to context.getString(type.titleResId),
                sensorValue to if (type == WidgetType.AIR_QUALITY) "85/100" else "21.5",
                unit to if (type == WidgetType.AIR_QUALITY) "" else "°C",
                updated to "12:34",
                fontOffsets to offsets.encode(),
            )
        }
        val views = SimpleWidgetGlanceWidget.compose(context, size = DpSize(width.dp, 160.dp), state = state)
        return views.apply(context, FrameLayout(context)) as ViewGroup
    }

    private fun ViewGroup.nameSize() = descendants.filterIsInstance<TextView>()
        .single { it.text.toString() == "Kitchen" }.textSize

    @Test
    fun simpleWidgetEnlargesSensorNameWhenSpaceAllows() = runBlocking {
        val normal = simple(WidgetFontOffsets.DEFAULT, WidgetType.TEMPERATURE, 320)
        val larger = simple(enlarged, WidgetType.TEMPERATURE, 320)
        assertTrue(larger.nameSize() > normal.nameSize())
    }

    @Test
    fun compactAirQualityWidgetKeepsReadingWithLargeFonts() = runBlocking {
        val widget = simple(WidgetFontOffsets(12, 12, 12, 12, 12), WidgetType.AIR_QUALITY, 130)
        assertTrue(widget.descendants.any { it.contentDescription?.contains("85") == true })
    }

    @Test
    fun complexWidgetRendersAdjustedMeasurementsWithAndWithoutUnits() = runBlocking {
        val readings = listOf(
            SensorValue(WidgetType.TEMPERATURE, "21.5", "°C"),
            SensorValue(WidgetType.AIR_QUALITY, "85/100", ""),
        )
        val sensor = ComplexWidgetData("sensor", Date(0), "Kitchen", readings, "12:34")
        val state = preferencesOf(
            ComplexWidgetPrefKeys.data to Gson().toJson(listOf(sensor)),
            ComplexWidgetPrefKeys.fontOffsets to enlarged.encode(),
        )
        val views = ComplexWidgetGlanceWidget.compose(context, size = DpSize(360.dp, 220.dp), state = state)
        val root = views.apply(context, FrameLayout(context)) as ViewGroup
        assertTrue(root.descendants.any { it is ListView })
        assertTrue(root.descendants.filterIsInstance<TextView>().none {
            it.text == context.getString(com.ruuvi.station.R.string.widgets_loading)
        })
    }
}
