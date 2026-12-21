package com.ruuvi.station.tagdetails.ui.elements

import com.ruuvi.station.app.ui.components.indexSemantics
import com.ruuvi.station.units.model.IndexPresentation
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ruuvi.station.app.ui.components.blinkingAlpha
import com.ruuvi.station.app.ui.components.limitScaleTo
import com.ruuvi.station.app.ui.components.scaleUpTo
import com.ruuvi.station.app.ui.theme.RuuviStationTheme
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.app.ui.theme.White80
import com.ruuvi.station.app.ui.theme.ruuviStationFonts
import com.ruuvi.station.units.model.UnitType

@Composable
fun SensorValueItem(
    icon: Int,
    value: String,
    unit: String,
    name: String,
    itemHeight: Dp,
    alertActive: Boolean,
    modifier: Modifier = Modifier,
    index: IndexPresentation? = null,
    clickAction: () -> Unit
) {
    val shape = RoundedCornerShape(itemHeight / 2)
    val alertColor = RuuviStationTheme.colors.activeAlert
    val valueColor = if (alertActive) alertColor else index?.color ?: Color.White

    val borderModifier = if (alertActive) {
        Modifier.border(
            width = 1.dp,
            color = alertColor.copy(alpha = blinkingAlpha()),
            shape = shape
        )
    } else Modifier

    val internalModifier = Modifier
        .height(itemHeight)
        .clip(RoundedCornerShape(itemHeight / 2))
        .background(Color.White.copy(alpha = 0.1f))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
        modifier = modifier
            .indexSemantics(index)
            .then(internalModifier)
            .then(borderModifier)
            .clickable { clickAction.invoke() }
    ) {
        Icon(
            modifier = Modifier
                .height(24.dp.scaleUpTo(1.5f))
                .padding(horizontal = RuuviStationTheme.dimensions.medium),
            painter = painterResource(id = icon),
            tint = index?.color ?: Color(0xff5ebdb2),
            contentDescription = ""
        )

        Column (
            modifier = Modifier.padding(
                end = RuuviStationTheme.dimensions.extended
            )
        ) {
            Row() {
                Text(
                    modifier = Modifier
                        .alignByBaseline(),
                    fontSize = RuuviStationTheme.fontSizes.extended.limitScaleTo(1.5f),
                    style = RuuviStationTheme.typography.dashboardBigValueUnit,
                    fontFamily = ruuviStationFonts.mulishBold,
                    fontWeight = FontWeight.Bold,
                    text = value,
                    color = valueColor
                )

                Text(
                    modifier = Modifier
                        .alignByBaseline()
                        .padding(
                            start = RuuviStationTheme.dimensions.small
                        ),
                    style = RuuviStationTheme.typography.dashboardSecondary,
                    // As for air quality, an alert colours only the value: the High and Very
                    // high category colours are too close to the alert orange for "/100".
                    color = if (alertActive) Color.White else index?.color ?: Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = RuuviStationTheme.fontSizes.compact.limitScaleTo(1.5f),
                    text = unit,
                    maxLines = 1
                )
            }
            if (name.isNotEmpty()) {
                Text(
                    style = RuuviStationTheme.typography.dashboardSecondary,
                    color = White80,
                    fontSize = RuuviStationTheme.fontSizes.miniature.limitScaleTo(1.5f),
                    text = name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun SensorUnitName(
    icon: Int,
    name: String,
    itemHeight: Dp,
    alertActive: Boolean,
    modifier: Modifier = Modifier,
    clickAction: () -> Unit
) {
    val shape = RoundedCornerShape(itemHeight / 2)

    val borderModifier = if (alertActive) {
        Modifier.border(
            width = 1.dp,
            color = RuuviStationTheme.colors.activeAlert.copy(alpha = blinkingAlpha()),
            shape = shape
        )
    } else Modifier

    val internalModifier = Modifier
        .height(itemHeight)
        .clip(shape)
        .background(Color.White.copy(alpha = 0.1f))

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
        modifier = internalModifier
            .then(borderModifier)
            .then(modifier)
            .clickable { clickAction.invoke() }
    ) {
        Icon(
            modifier = Modifier
                .height(24.dp)
                .padding(horizontal = RuuviStationTheme.dimensions.medium),
            painter = painterResource(id = icon),
            tint = Color(0xff5ebdb2),
            contentDescription = ""
        )
        Text(
            modifier = Modifier
                .padding(end = RuuviStationTheme.dimensions.extended),
            fontSize = RuuviStationTheme.fontSizes.compact.limitScaleTo(1.5f),
            style = RuuviStationTheme.typography.dashboardSecondary,
            fontFamily = ruuviStationFonts.mulishBold,
            fontWeight = FontWeight.Bold,
            text = name,
            color = Color.White,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Preview
@Composable
private fun SensorValueItemPreview() {
    RuuviTheme {
        val unitType = UnitType.TemperatureUnit.Celsius
        SensorValueItem(
            icon = unitType.iconRes,
            value = "23.5",
            unit = stringResource(unitType.unit),
            name = stringResource(unitType.measurementName),
            itemHeight = RuuviStationTheme.dimensions.sensorCardValueItemHeight,
            alertActive = false,
            modifier = Modifier,
        ) {}
    }
}

@Preview
@Composable
private fun SensorValueNamePreview() {
    RuuviTheme {
        val unitType = UnitType.HumidityUnit.Relative
        SensorUnitName(
            icon = unitType.iconRes,
            name = stringResource(unitType.measurementTitle),
            itemHeight = RuuviStationTheme.dimensions.sensorCardValueItemHeight,
            alertActive = false,
            modifier = Modifier,
        ) {}
    }
}
