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

    @Test
    fun `label gap separates the unit from the measurement name`() {
        val label = metrics(18f)
        val layout = calculateSimpleWidgetTextLayout(
            metrics(20f), label, label, 1f, keepLabelsApart = true, labelGap = 2.dp
        )

        assertEquals(
            layout.unitTopPadding + label.glyphBottom + 2.dp,
            layout.measurementTopPadding + label.glyphTop
        )
    }

    @Test
    fun `label gap is kept at the cost of some growth`() {
        val fitted = fitSimpleWidgetFonts(WidgetFontOffsets(unit = 9), 2.dp) { offsets, gap ->
            offsets.unit + gap.value <= 6f
        }
        assertEquals(FittedSimpleWidgetFonts(WidgetFontOffsets(unit = 4), 2.dp), fitted)
    }

    @Test
    fun `label gap is dropped when it would prevent all growth`() {
        val fitted = fitSimpleWidgetFonts(WidgetFontOffsets(unit = 9), 2.dp) { offsets, gap ->
            offsets.unit + gap.value <= 2f
        }
        assertEquals(FittedSimpleWidgetFonts(WidgetFontOffsets(unit = 2), 0.dp), fitted)
    }

    @Test
    fun `label gap is dropped when reduced fonts leave no room for it`() {
        val requested = WidgetFontOffsets(value = -3)
        val fitted = fitSimpleWidgetFonts(requested, 2.dp) { _, gap -> gap == 0.dp }
        assertEquals(FittedSimpleWidgetFonts(requested, 0.dp), fitted)
    }

    @Test
    fun `vertical spacing is unchanged when enlarged fonts already fit`() {
        assertEquals(SPACING, fitSimpleWidgetVerticalSpacing(SPACING) { true })
    }

    @Test
    fun `vertical spacing shrinks only as far as needed`() {
        val fitted = fitSimpleWidgetVerticalSpacing(SPACING) { it.padding <= 10.dp }
        assertEquals(SimpleWidgetVerticalSpacing(padding = 10.dp, title = 5.dp), fitted)
    }

    @Test
    fun `vertical spacing stops at its minimum`() {
        val fitted = fitSimpleWidgetVerticalSpacing(SPACING) { false }
        assertEquals(SimpleWidgetVerticalSpacing(padding = 8.dp, title = 3.dp), fitted)
    }

    @Test
    fun `spacing already below the minimum is not increased`() {
        val compact = SimpleWidgetVerticalSpacing(padding = 6.dp, title = 2.dp)
        assertEquals(compact, fitSimpleWidgetVerticalSpacing(compact) { false })
    }

    private companion object {
        val SPACING = SimpleWidgetVerticalSpacing(padding = 12.dp, title = 7.dp)
    }

    private fun metrics(height: Float) = WidgetTextMetrics(
        height = height.dp,
        baseline = (height - 2f).dp,
        glyphTop = 2.dp,
        glyphBottom = (height - 2f).dp,
        width = 10.dp,
    )
}
