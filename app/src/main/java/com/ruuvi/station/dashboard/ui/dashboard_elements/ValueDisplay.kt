package com.ruuvi.station.dashboard.ui.dashboard_elements

import com.ruuvi.station.units.model.mouldRiskPresentationOrNull
import com.ruuvi.station.app.ui.components.indexSemantics
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import com.ruuvi.station.units.model.IndexPresentation
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ruuvi.station.app.ui.components.limitScaleTo
import com.ruuvi.station.app.ui.theme.RuuviStationTheme
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.app.ui.theme.ruuviStationFontsSizes
import com.ruuvi.station.units.model.Accuracy
import com.ruuvi.station.units.model.EnvironmentValue
import com.ruuvi.station.units.model.UnitType

@Composable
fun ValueDisplay(
    value: EnvironmentValue,
    alertTriggered: Boolean,
    modifier: Modifier = Modifier,
    extended: Boolean = false
) {
    if (extended) {
        ValueDisplayExtended(
            value = value,
            alertTriggered = alertTriggered,
            modifier = modifier
        )
    } else {
        ValueDisplaySimple(
            value = value,
            alertTriggered = alertTriggered,
            modifier = modifier
        )
    }
}

@Composable
fun ValueDisplayExtended(
    value: EnvironmentValue,
    alertTriggered: Boolean,
    modifier: Modifier = Modifier
) {
    val index = value.mouldRiskPresentationOrNull()
    val textColor = if (alertTriggered) {
        RuuviStationTheme.colors.activeAlertThemed
    } else {
        RuuviStationTheme.colors.dashboardValue
    }

    Column {
        Row(
            modifier = modifier.indexSemantics(index),
            verticalAlignment = Alignment.Bottom
        ) {
            Text(
                modifier = Modifier.alignByBaseline(),
                text = value.valueWithoutUnit,
                style = RuuviStationTheme.typography.dashboardValue,
                fontSize = ruuviStationFontsSizes.compact.limitScaleTo(1.5f),
                color = textColor,
                maxLines = 1
            )
            Spacer(modifier = Modifier.width(width = 4.dp))
            Text(
                modifier = Modifier.alignByBaseline(),
                text = value.unitString,
                style = RuuviStationTheme.typography.dashboardUnit,
                fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f),
                maxLines = 1
            )
            IndexCategoryDot(index)
        }
        Text(
            modifier = Modifier,
            text = stringResource(value.unitType.measurementName),
            style = RuuviStationTheme.typography.dashboardValueTitle,
            fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun ValueDisplaySimple(
    value: EnvironmentValue,
    alertTriggered: Boolean,
    modifier: Modifier = Modifier
) {
    val index = value.mouldRiskPresentationOrNull()
    val textColor = if (alertTriggered) {
        RuuviStationTheme.colors.activeAlertThemed
    } else {
        RuuviStationTheme.colors.primary
    }

    Row(
        modifier = modifier.indexSemantics(index),
        verticalAlignment = Alignment.Bottom
    ) {
        Text(
            modifier = Modifier.alignByBaseline(),
            text = value.valueWithoutUnit,
            style = RuuviStationTheme.typography.dashboardValue,
            fontSize = ruuviStationFontsSizes.compact.limitScaleTo(1.5f),
            color = textColor,
            maxLines = 1
        )
        if (value.unitString.isNotEmpty()) {
            Spacer(modifier = Modifier.width(width = 4.dp))
            Text(
                modifier = Modifier.alignByBaseline(),
                text = value.unitString,
                style = RuuviStationTheme.typography.dashboardUnit,
                fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f),
                maxLines = 1
            )
        }
        IndexCategoryDot(index)
        Spacer(modifier = Modifier.width(width = 4.dp))
        Text(
            modifier = Modifier.alignByBaseline(),
            text = stringResource(value.unitType.measurementName),
            style = RuuviStationTheme.typography.dashboardValueTitle,
            fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * The index category's colour, beside the value rather than on it: the yellow of an elevated
 * score is too light for text on the white cards of the light theme. The outline keeps a light
 * dot visible there. The category name is read out through indexSemantics.
 */
@Composable
private fun RowScope.IndexCategoryDot(index: IndexPresentation?) {
    if (index == null) return
    Spacer(modifier = Modifier.width(width = 6.dp))
    Box(
        modifier = Modifier
            .align(Alignment.CenterVertically)
            .size(10.dp)
            .clip(CircleShape)
            .background(index.color)
            .border(1.dp, RuuviStationTheme.colors.dashboardValue.copy(alpha = 0.3f), CircleShape)
    )
}

@Preview
@Composable
private fun ValueDisplayExtendedPreview() {
    RuuviTheme {
        ValueDisplayExtended(
            value = EnvironmentValue(
                original = 22.50,
                value = 22.50,
                accuracy = Accuracy.Accuracy1,
                valueWithUnit = "22.5 %",
                valueWithoutUnit = "22.5",
                unitString = "%",
                unitType = UnitType.HumidityUnit.Relative
            ),
            alertTriggered = false,
        )
    }
}