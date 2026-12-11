package com.ruuvi.station.tagdetails.ui.popup

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tagdetails.ui.resolveCurrentSheetValue
import com.ruuvi.station.units.model.EnvironmentValue
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.vico.model.ChartData
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/**
 * The value sheet of both sensor-card layouts. It follows the selected unit type rather than a
 * value, so the sheet keeps showing the sensor's newest reading while it is open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SensorValueBottomSheet(
    sensor: RuuviTag,
    unitType: UnitType,
    maxHeight: Int,
    getChartData: (String, UnitType, Int) -> Flow<ChartData>,
    scrollToChart: (UnitType) -> Unit,
    onChangeValue: (UnitType) -> Unit,
    onDismiss: () -> Unit
) {
    val value = resolveCurrentSheetValue(sensor, unitType) ?: return

    val chartHistory by produceState<ChartData?>(
        initialValue = null,
        key1 = sensor.id,
        key2 = value.unitType
    ) {
        getChartData(sensor.id, value.unitType, 48).collectLatest { data ->
            this.value = data
        }
    }

    ValueBottomSheet(
        sheetValue = value,
        extraValues = sheetInputs(sensor, value.unitType),
        alarmStatus = sensor.alarmSensorStatus,
        chartHistory = chartHistory,
        maxHeight = maxHeight,
        lastUpdate = sensor.latestMeasurement?.updatedAt,
        scrollToChart = scrollToChart,
        onChangeValue = { newValue -> onChangeValue(newValue.unitType) },
        onDismiss = onDismiss
    )
}

/** The measurements an index is calculated from, listed in its sheet. */
internal fun sheetInputs(sensor: RuuviTag, unitType: UnitType): List<EnvironmentValue> =
    when (unitType) {
        is UnitType.AirQuality -> listOfNotNull(sensor.latestMeasurement?.pm25, sensor.latestMeasurement?.co2)
        is UnitType.MouldRisk -> listOfNotNull(sensor.latestMeasurement?.temperature, sensor.latestMeasurement?.humidity)
        else -> emptyList()
    }
