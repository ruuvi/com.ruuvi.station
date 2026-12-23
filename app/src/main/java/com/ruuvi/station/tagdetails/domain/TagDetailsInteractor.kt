package com.ruuvi.station.tagdetails.domain

import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.units.domain.UnitsConverter

class TagDetailsInteractor(
    private val tagRepository: TagRepository,
    private val sensorHistoryRepository: SensorHistoryRepository,
    private val sensorSettingsRepository: SensorSettingsRepository,
    private val unitsConverter: UnitsConverter,
    private val preferences: PreferencesRepository
) {

    fun getTagById(tagId: String): RuuviTag? =
        tagRepository.getFavoriteSensorById(tagId)

    fun clearLastSync(sensorId: String) =
        sensorSettingsRepository.clearLastSync(sensorId)

    fun getTagReadings(sensorId: String, keepMouldRiskBreaks: Boolean = false): List<TagSensorReading> {
        var viewPeriod = preferences.getGraphViewPeriodHours()
        return getTagReadings(sensorId, viewPeriod, keepMouldRiskBreaks)
    }

    /**
     * Calibrated readings of the period. With [keepMouldRiskBreaks], sampled history also keeps
     * where the mould risk index is unavailable, so its graph is not drawn across that time.
     */
    fun getTagReadings(sensorId: String, hours: Int, keepMouldRiskBreaks: Boolean = false): List<TagSensorReading> {
        val sensorSettings = sensorSettingsRepository.getSensorSettings(sensorId)
        val viewPeriod = if (hours == 0) 24 * 10 else hours
        val history =  if (preferences.isShowAllGraphPoint()) {
            sensorHistoryRepository.getHistory(sensorId, viewPeriod)
        } else {
            val mouldRiskCalibration = if (keepMouldRiskBreaks) {
                SensorHistoryRepository.MouldRiskCalibration(
                    temperatureOffset = sensorSettings?.temperatureOffset ?: 0.0,
                    humidityOffset = sensorSettings?.humidityOffset ?: 0.0,
                )
            } else {
                null
            }
            sensorHistoryRepository.getCompositeHistory(
                sensorId, viewPeriod, preferences.getGraphPointInterval(), mouldRiskCalibration
            )
        }.map { it.copy(
            temperature = it.temperature?.let { temperature -> temperature + (sensorSettings?.temperatureOffset ?: 0.0) },
            humidity = it.humidity?.let { humidity -> humidity + (sensorSettings?.humidityOffset ?: 0.0)},
            pressure = it.pressure?.let { pressure -> pressure + (sensorSettings?.pressureOffset ?: 0.0)}
        )
        }
        return history
    }
}