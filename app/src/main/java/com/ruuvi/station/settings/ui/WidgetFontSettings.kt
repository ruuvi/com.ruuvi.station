package com.ruuvi.station.settings.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.Icon
import androidx.compose.material.IconButton
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ruuvi.station.app.ui.components.DividerRuuvi
import com.ruuvi.station.app.ui.components.PageSurfaceWithPadding
import com.ruuvi.station.app.ui.components.Paragraph
import com.ruuvi.station.app.ui.components.RuuviTextButton
import com.ruuvi.station.app.ui.components.SubtitleWithPadding
import com.ruuvi.station.app.ui.theme.RuuviStationTheme
import com.ruuvi.station.widgets.data.WidgetFontElement
import com.ruuvi.station.widgets.data.WidgetFontOffsets

@Composable
fun WidgetFontSettings(
    viewModel: WidgetFontSettingsViewModel
) {
    val simpleOffsets by viewModel.simpleOffsets.collectAsState()
    val complexOffsets by viewModel.complexOffsets.collectAsState()

    PageSurfaceWithPadding {
        Column {
            Paragraph(text = WidgetFontStrings.DESCRIPTION)
            WidgetFontSection(
                title = WidgetFontStrings.SIMPLE_WIDGET,
                offsets = simpleOffsets,
                onChange = viewModel::changeSimpleFont
            )
            WidgetFontSection(
                title = WidgetFontStrings.COMPLEX_WIDGET,
                offsets = complexOffsets,
                onChange = viewModel::changeComplexFont
            )
            RuuviTextButton(
                text = WidgetFontStrings.RESET,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(top = RuuviStationTheme.dimensions.extended),
                enabled = !simpleOffsets.isDefault || !complexOffsets.isDefault,
                onClick = viewModel::resetToDefault
            )
        }
    }
}

@Composable
private fun WidgetFontSection(
    title: String,
    offsets: WidgetFontOffsets,
    onChange: (WidgetFontElement, Int) -> Unit
) {
    SubtitleWithPadding(
        text = title,
        modifier = Modifier.padding(top = RuuviStationTheme.dimensions.extended)
    )
    WidgetFontElement.entries.forEach { element ->
        FontSizeStepper(
            widgetTitle = title,
            title = element.title,
            offset = offsets[element],
            onChange = { delta -> onChange(element, delta) }
        )
        DividerRuuvi()
    }
}

private val WidgetFontElement.title: String
    get() = when (this) {
        WidgetFontElement.SENSOR_NAME -> WidgetFontStrings.SENSOR_NAME
        WidgetFontElement.VALUE -> WidgetFontStrings.VALUE
        WidgetFontElement.UNIT -> WidgetFontStrings.UNIT
        WidgetFontElement.MEASUREMENT_NAME -> WidgetFontStrings.MEASUREMENT_NAME
        WidgetFontElement.UPDATED_TIME -> WidgetFontStrings.UPDATED_TIME
    }

@Composable
private fun FontSizeStepper(
    widgetTitle: String,
    title: String,
    offset: Int,
    onChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RuuviStationTheme.dimensions.settingsListHeight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            modifier = Modifier.weight(1f),
            text = title,
            style = RuuviStationTheme.typography.paragraph
        )
        StepperButton(
            icon = Icons.Default.Remove,
            contentDescription =
                WidgetFontStrings.decrease(widgetTitle, title),
            enabled = offset > WidgetFontOffsets.MIN_OFFSET,
            onClick = { onChange(-1) }
        )
        Text(
            modifier = Modifier.widthIn(min = 72.dp),
            text = when {
                offset == 0 -> WidgetFontStrings.DEFAULT
                offset > 0 -> "+$offset"
                else -> "\u2212${-offset}"
            },
            style = RuuviStationTheme.typography.paragraph,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
        StepperButton(
            icon = Icons.Default.Add,
            contentDescription =
                WidgetFontStrings.increase(widgetTitle, title),
            enabled = offset < WidgetFontOffsets.MAX_OFFSET,
            onClick = { onChange(1) }
        )
    }
}

@Composable
private fun StepperButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    IconButton(
        modifier = Modifier.size(48.dp),
        enabled = enabled,
        onClick = onClick
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = RuuviStationTheme.colors.accent.copy(alpha = if (enabled) 1f else 0.3f)
        )
    }
}
