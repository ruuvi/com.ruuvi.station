package com.ruuvi.station.alarm.domain

import android.content.Context
import com.ruuvi.station.R
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.database.domain.AlarmRepository
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.tables.Alarm
import com.ruuvi.station.database.tables.RuuviTagEntity
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tag.domain.TagConverter
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.EnvironmentValue
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.util.extensions.diff
import com.ruuvi.station.util.extensions.diffGreaterThan
import timber.log.Timber
import java.util.*

class AlarmCheckInteractor(
    private val context: Context,
    private val tagConverter: TagConverter,
    private val sensorHistoryRepository: SensorHistoryRepository,
    private val alarmRepository: AlarmRepository,
    private val preferencesRepository: PreferencesRepository,
    private val unitsConverter: UnitsConverter,
    private val alertNotificationInteractor: AlertNotificationInteractor
) {
    fun getAlarmStatus(ruuviTag: RuuviTag): AlarmSensorStatus {
        val alarms = getEnabledAlarms(ruuviTag)
        if (alarms.isEmpty()) return AlarmSensorStatus.NoAlarms
        val triggeredTypes = mutableSetOf<AlarmType>()
        alarms
            .forEach { alarm ->
                if (AlarmChecker(ruuviTag, alarm).triggered) {
                    triggeredTypes.add(alarm.alarmType)
                }
            }
        if (triggeredTypes.isEmpty()) {
            return AlarmSensorStatus.NotTriggered(alarms.size)
        } else {
            return AlarmSensorStatus.Triggered(
                alarmTypes = triggeredTypes,
            )
        }
    }

    fun checkAlarm(sensor: RuuviTag, alarm: Alarm): Boolean {
        return AlarmChecker(sensor, alarm).triggered
    }

    /**
     * Sends notifications for the sensor's triggered alerts. With [localOnly], only alerts the
     * cloud cannot evaluate (no cloud code, such as the mould risk index) are checked: in cloud
     * mode the cloud sends the others, so checking them here too would notify twice.
     */
    fun checkAlarmsForSensor(sensor: RuuviTagEntity, sensorSettings: SensorSettings, localOnly: Boolean = false) {
        //TODO REWRITE
        checkAlarms(tagConverter.fromDatabase(sensor, sensorSettings), localOnly)
    }

    internal fun checkAlarms(ruuviTag: RuuviTag, localOnly: Boolean) {
        getEnabledAlarms(ruuviTag)
            .filter { !localOnly || it.alarmType.networkCode == null }
            .forEach { alarm ->
                val checker = AlarmChecker(ruuviTag, alarm)
                if (checker.triggered && canNotify(alarm)) {
                    sendAlert(checker)
                }
            }
    }

    private fun getEnabledAlarms(ruuviTag: RuuviTag): List<Alarm> =
        alarmRepository.getForSensor(ruuviTag.id).filter { it.enabled }

    private fun canNotify(alarm: Alarm): Boolean {
        val dosingAlert = alarm.latestTriggered?.diffGreaterThan(NOTIFICATION_THRESHOLD_DOSING) == false
        val limitLocalAlerts = preferencesRepository.getLimitLocalAlerts() &&
                alarm.latestTriggered?.diffGreaterThan(LIMIT_LOCAL_ALERTS_THRESHOLD) == false
        val mutedAlarm = alarm.mutedTill?.let { it > Date()} ?: false

        return !(mutedAlarm || limitLocalAlerts || dosingAlert)
    }

    private fun sendAlert(checker: AlarmChecker) {
        Timber.d("sendAlert tag.tagName = ${checker.ruuviTag}tagName; alarm.id = ${checker.alarm.id}; notificationResourceId = ${checker.alarmResource}")
        val message = checker.getMessage()
        if (message?.isNotEmpty() == true) {
            val notificationData = AlertNotificationInteractor.AlertNotificationData(
                sensorId = checker.ruuviTag.id,
                title = message,
                alarmId = checker.alarm.id,
                summary = checker.ruuviTag.displayName,
                body = checker.alarm.customDescription
            )

            alertNotificationInteractor.notify(checker.alarm.id, notificationData)
            alarmRepository.updateLatestTriggered(checker.alarm)
        }
    }

    fun removeNotificationById(notificationId: Int) {
        alertNotificationInteractor.removeNotificationById(notificationId)
    }

    inner class AlarmChecker(
        val ruuviTag: RuuviTag,
        val alarm: Alarm
    ) {
        var alarmResource: Int? = null
        private var thresholdValue: Double = 0.0

        val triggered: Boolean
            get() = alarmResource != null

        init {
            checkAlarmStatus()
        }

        fun getMessage(): String? {
            alarmResource?.let { resource ->
                return when (alarm.alarmType) {
                    AlarmType.HUMIDITY -> {
                        val displayThreshold = unitsConverter.getDisplayValue(thresholdValue.toFloat())
                        context.getString(resource, "$displayThreshold ${unitsConverter.getHumidityUnitString(
                            UnitType.HumidityUnit.Relative)}")
                    }
                    AlarmType.PRESSURE -> {
                        val displayThreshold = unitsConverter.getDisplayValue(unitsConverter.getPressureValue(thresholdValue).toFloat())
                        val thresholdString = "$displayThreshold ${unitsConverter.getPressureUnitString()}"
                        context.getString(resource, thresholdString)
                    }
                    AlarmType.TEMPERATURE -> {
                        val displayThreshold = unitsConverter.getDisplayValue(unitsConverter.getTemperatureValue(thresholdValue).toFloat())
                        val thresholdString = "$displayThreshold${unitsConverter.getTemperatureUnitString()}"
                        context.getString(resource, thresholdString)
                    }
                    AlarmType.RSSI -> {
                        val displayThreshold = unitsConverter.getDisplayValue(thresholdValue.toFloat())
                        context.getString(resource, "$displayThreshold ${unitsConverter.getSignalUnit()}")
                    }
                    AlarmType.CO2 -> {
                        val displayThreshold = unitsConverter.getDisplayValue(thresholdValue.toFloat())
                        context.getString(resource, "$displayThreshold ${context.getString(R.string.unit_co2)}")
                    }
                    AlarmType.NOX -> {
                        val displayThreshold = unitsConverter.getDisplayValue(thresholdValue.toFloat())
                        context.getString(resource, "$displayThreshold ${context.getString(R.string.unit_nox)}")
                    }
                    AlarmType.VOC -> {
                        val displayThreshold = unitsConverter.getDisplayValue(thresholdValue.toFloat())
                        context.getString(resource, "$displayThreshold ${context.getString(R.string.unit_voc)}")
                    }
                    AlarmType.SOUND -> {
                        val displayThreshold = unitsConverter.getDisplayValue(thresholdValue.toFloat())
                        context.getString(resource, "$displayThreshold ${context.getString(R.string.unit_sound)}")
                    }
                    AlarmType.LUMINOSITY -> {
                        val displayThreshold = unitsConverter.getDisplayValue(thresholdValue.toFloat())
                        context.getString(resource, "$displayThreshold ${context.getString(R.string.unit_luminosity)}")
                    }
                    AlarmType.PM10, AlarmType.PM25, AlarmType.PM40, AlarmType.PM100 -> {
                        val displayThreshold = unitsConverter.getDisplayValue(thresholdValue.toFloat())
                        context.getString(resource, "$displayThreshold ${context.getString(R.string.unit_pm25)}")
                    }
                    AlarmType.AQI, AlarmType.MOULD_INDEX -> {
                        val displayThreshold = unitsConverter.getDisplayValue(thresholdValue.toFloat())
                        context.getString(resource, displayThreshold)
                    }
                    AlarmType.ABSOLUTE_HUMIDITY -> {
                        val displayThreshold = unitsConverter.getDisplayValue(thresholdValue.toFloat())
                        context.getString(resource, "$displayThreshold ${context.getString(R.string.humidity_absolute_unit)}")
                    }
                    AlarmType.DEW_POINT -> {
                        val displayThreshold = unitsConverter.getDisplayValue(
                            unitsConverter.getTemperatureValue(thresholdValue).toFloat()
                        )
                        context.getString(resource, "$displayThreshold ${unitsConverter.getTemperatureUnitString()}")
                    }
                    AlarmType.BATTERY_VOLTAGE -> {
                        val displayThreshold = unitsConverter.getDisplayValue(thresholdValue.toFloat())
                        context.getString(resource, "$displayThreshold ${context.getString(R.string.voltage_unit)}")
                    }
                    AlarmType.MOVEMENT -> context.getString(resource)
                    else -> null
                }
            }
            return null
        }

        private fun checkAlarmStatus() {
            when (alarm.alarmType) {
                AlarmType.HUMIDITY,
                AlarmType.PRESSURE,
                AlarmType.TEMPERATURE,
                AlarmType.RSSI,
                AlarmType.CO2,
                AlarmType.PM10,
                AlarmType.PM25,
                AlarmType.PM40,
                AlarmType.PM100,
                AlarmType.SOUND,
                AlarmType.LUMINOSITY,
                AlarmType.VOC,
                AlarmType.AQI,
                AlarmType.NOX,
                AlarmType.DEW_POINT,
                AlarmType.ABSOLUTE_HUMIDITY,
                AlarmType.BATTERY_VOLTAGE,
                AlarmType.MOULD_INDEX -> compareWithAlarmRange()
                AlarmType.MOVEMENT -> checkMovementData()
                AlarmType.OFFLINE -> checkOfflineData()
            }
        }

        private fun compareWithAlarmRange() {
            when (alarm.type) {
                Alarm.TEMPERATURE ->
                    if (ruuviTag.latestMeasurement?.temperature != null) {
                        compareValues(
                            ruuviTag.latestMeasurement.temperature,
                            R.string.alert_notification_temperature_low_threshold to
                                R.string.alert_notification_temperature_high_threshold
                        )
                    }
                Alarm.HUMIDITY ->
                    if (ruuviTag.latestMeasurement?.humidity != null) {
                        compareValues(
                            ruuviTag.latestMeasurement.humidity,
                            R.string.alert_notification_humidity_low_threshold to
                                R.string.alert_notification_humidity_high_threshold
                        )
                    }
                Alarm.PRESSURE ->
                    if (ruuviTag.latestMeasurement?.pressure != null) {
                        compareValues(
                            ruuviTag.latestMeasurement.pressure,
                            R.string.alert_notification_pressure_low_threshold to
                                R.string.alert_notification_pressure_high_threshold
                        )
                    }
                Alarm.RSSI ->
                    if (ruuviTag.latestMeasurement?.rssi != null) {
                        compareValues(
                            ruuviTag.latestMeasurement.rssi,
                            R.string.alert_notification_rssi_low_threshold to
                                    R.string.alert_notification_rssi_high_threshold
                        )
                    }
                AlarmType.CO2.value ->
                    ruuviTag.latestMeasurement?.co2?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_co2_low_threshold to
                            R.string.alert_notification_co2_high_threshold
                        )
                    }

                AlarmType.LUMINOSITY.value ->
                    ruuviTag.latestMeasurement?.luminosity?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_luminosity_low_threshold to
                                    R.string.alert_notification_luminosity_high_threshold
                        )
                    }
                AlarmType.SOUND.value ->
                    ruuviTag.latestMeasurement?.dBaAvg?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_sound_low_threshold to
                                    R.string.alert_notification_sound_high_threshold
                        )
                    }
                AlarmType.VOC.value ->
                    ruuviTag.latestMeasurement?.voc?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_voc_low_threshold to
                                    R.string.alert_notification_voc_high_threshold
                        )
                    }
                AlarmType.NOX.value ->
                    ruuviTag.latestMeasurement?.nox?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_nox_low_threshold to
                                    R.string.alert_notification_nox_high_threshold
                        )
                    }
                AlarmType.PM25.value ->
                    ruuviTag.latestMeasurement?.pm25?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_pm25_low_threshold to
                                    R.string.alert_notification_pm25_high_threshold
                        )
                    }
                AlarmType.PM10.value ->
                    ruuviTag.latestMeasurement?.pm10?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_pm10_low_threshold to
                                    R.string.alert_notification_pm10_high_threshold
                        )
                    }
                AlarmType.PM40.value ->
                    ruuviTag.latestMeasurement?.pm40?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_pm40_low_threshold to
                                    R.string.alert_notification_pm40_high_threshold
                        )
                    }
                AlarmType.PM100.value ->
                    ruuviTag.latestMeasurement?.pm100?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_pm100_low_threshold to
                                    R.string.alert_notification_pm100_high_threshold
                        )
                    }
                AlarmType.AQI.value ->
                    ruuviTag.latestMeasurement?.aqi?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_aqi_low_threshold to
                                    R.string.alert_notification_aqi_high_threshold
                        )
                    }
                AlarmType.ABSOLUTE_HUMIDITY.value ->
                    ruuviTag.latestMeasurement?.absoluteHumidity?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_absolute_humidity_low_threshold to
                                    R.string.alert_notification_absolute_humidity_high_threshold
                        )
                    }
                AlarmType.DEW_POINT.value ->
                    ruuviTag.latestMeasurement?.dew_point?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_dew_point_low_threshold to
                                    R.string.alert_notification_dew_point_high_threshold
                        )
                    }
                AlarmType.BATTERY_VOLTAGE.value ->
                    ruuviTag.latestMeasurement?.voltage?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_battery_voltage_low_threshold to
                                    R.string.alert_notification_battery_voltage_high_threshold
                        )
                    }
                AlarmType.MOULD_INDEX.value ->
                    // Calibrated inputs, as on the card. An unavailable index never triggers.
                    ruuviTag.latestMeasurement?.let { measurement ->
                        unitsConverter.getMouldRiskEnvironmentValue(
                            measurement.temperature?.original,
                            measurement.humidity?.original,
                        ).takeIf { it.isAvailable }
                    }?.let {
                        compareValues(
                            it,
                            R.string.alert_notification_mould_risk_low_threshold to
                                    R.string.alert_notification_mould_risk_high_threshold
                        )
                    }
            }
        }

        private fun checkMovementData() {
            val readings: List<TagSensorReading> =
                sensorHistoryRepository.getLatestForSensor(ruuviTag.id, 2)
            if (readings.size == 2) {
                alarmResource = when {
                    readings.first().dataFormat == FORMAT5 && readings.first().movementCounter != readings.last().movementCounter -> R.string.alert_notification_movement
                    readings.first().dataFormat != FORMAT5 && hasTagMoved(readings.first(), readings.last()) -> R.string.alert_notification_movement
                    else -> null
                }
            }
        }

        private fun checkOfflineData() {
            val syncDate = preferencesRepository.getLastSyncDate()
            if (syncDate - (ruuviTag.networkLastSync?.time ?: 0) > alarm.max.toLong() * 1000) {
                alarmResource = R.string.alert_notification_offline_message
            }
        }

        private fun compareValues(
            comparedValue: EnvironmentValue,
            resources: Pair<Int, Int>
        ) {
            val (lowResourceId, highResourceId) = resources
            when {
                comparedValue.original < alarm.min -> {
                    alarmResource = lowResourceId
                    thresholdValue = alarm.min
                }
                comparedValue.original > alarm.max -> {
                    alarmResource = highResourceId
                    thresholdValue = alarm.max
                }
            }
        }

        private fun hasTagMoved(one: TagSensorReading, two: TagSensorReading): Boolean {
            val accelX1 = one.accelX ?: 0.0
            val accelY1 = one.accelY ?: 0.0
            val accelZ1 = one.accelZ ?: 0.0
            val accelX2 = two.accelX ?: 0.0
            val accelY2 = two.accelY ?: 0.0
            val accelZ2 = two.accelZ ?: 0.0
            return accelZ1.diff(accelZ2) > MOVEMENT_THRESHOLD ||
                    accelY1.diff(accelY2) > MOVEMENT_THRESHOLD ||
                    accelX1.diff(accelX2) > MOVEMENT_THRESHOLD
        }
    }

    companion object {
        private const val FORMAT5 = 5
        private const val MOVEMENT_THRESHOLD = 0.03
        private const val NOTIFICATION_THRESHOLD_DOSING = 30 * 1000L
        private const val LIMIT_LOCAL_ALERTS_THRESHOLD = 60 * 60 * 1000L
    }
}

sealed class AlarmSensorStatus {
    object NoAlarms: AlarmSensorStatus()
    data class NotTriggered(
        val enabledCount: Int,
    ): AlarmSensorStatus()
    data class Triggered(
        val alarmTypes: Set<AlarmType>,
    ): AlarmSensorStatus()

    fun triggered(alarmType: AlarmType): Boolean {
        return if (this is Triggered) {
            alarmTypes.contains(alarmType)
        } else {
            false
        }
    }
}
