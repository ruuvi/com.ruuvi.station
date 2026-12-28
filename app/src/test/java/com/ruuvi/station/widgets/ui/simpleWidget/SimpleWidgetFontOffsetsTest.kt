package com.ruuvi.station.widgets.ui.simpleWidget

import androidx.compose.ui.unit.dp
import com.ruuvi.station.widgets.data.WidgetFontOffsets
import com.ruuvi.station.widgets.ui.glance.WidgetTextMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleWidgetFontOffsetsTest {
    @Test
    fun `reductions always apply`() {
        val requested = WidgetFontOffsets(value = -3, unit = -1)
        assertEquals(requested, fitSimpleWidgetFontOffsets(requested) { false })
    }

    @Test
    fun `enlargements apply fully when they fit`() {
        val requested = WidgetFontOffsets(sensorName = 4, value = 12)
        assertEquals(requested, fitSimpleWidgetFontOffsets(requested) { true })
    }

    @Test
    fun `limited space is shared between enlarged fonts`() {
        val requested = WidgetFontOffsets(sensorName = 10, value = 10, updatedTime = -2)
        val fitted = fitSimpleWidgetFontOffsets(requested) { it.sensorName + it.value <= 6 }
        assertEquals(WidgetFontOffsets(sensorName = 3, value = 3, updatedTime = -2), fitted)
    }

    @Test
    fun `blocked font does not prevent another from growing`() {
        val requested = WidgetFontOffsets(value = 5, updatedTime = 5)
        val fitted = fitSimpleWidgetFontOffsets(requested) { it.value <= 1 }
        assertEquals(WidgetFontOffsets(value = 1, updatedTime = 5), fitted)
    }

    @Test
    fun `labels larger than the value do not overlap`() {
        val value = metrics(20f)
        val label = metrics(18f)
        val layout = calculateSimpleWidgetTextLayout(value, label, label, 1f, keepLabelsApart = true)

        assertTrue(layout.measurementTopPadding + label.glyphTop >= layout.unitTopPadding + label.glyphBottom)
        assertEquals(layout.measurementTopPadding + label.height, layout.height)
    }

    private fun metrics(height: Float) = WidgetTextMetrics(
        height = height.dp,
        baseline = (height - 2f).dp,
        glyphTop = 2.dp,
        glyphBottom = (height - 2f).dp,
        width = 10.dp,
    )
}
