package com.ruuvi.station.database.domain

import com.raizlabs.android.dbflow.sql.language.SQLite
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.SensorSettings_Table
import timber.log.Timber
import java.util.*

class SensorSettingsRepository {
    fun getSensorSettings(sensorId: String): SensorSettings? =
        SQLite
            .select()
            .from(SensorSettings::class.java)
            .where(SensorSettings_Table.id.eq(sensorId))
            .querySingle()

    /** Called under HistoryAllowanceUpdates by both cloud response writers. */
    fun updateHistoryAllowance(sensorId: String, days: Int?) {
        SQLite.update(SensorSettings::class.java).set(SensorSettings_Table.maxHistoryDays.eq(days))
            .where(SensorSettings_Table.id.eq(sensorId)).execute()
    }

    fun getSensorSettings(): List<SensorSettings> =
        SQLite
            .select()
            .from(SensorSettings::class.java)
            .queryList()

    fun getSensorSettingsOrCreate(sensorId: String): SensorSettings {
        var settings = getSensorSettings(sensorId)
        if (settings == null) {
            settings = SensorSettings(sensorId, Date())
            settings.insert()
        }
        return settings
    }

    fun updateSensorName(sensorId: String, sensorName: String?) {
        var settings = getSensorSettingsOrCreate(sensorId)
        settings.name = sensorName
        settings.lastUpdated = Date().time / 1000
        settings.update()
    }

    fun setSensorTemperatureCalibrationOffset(sensorId: String, temperatureOffset: Double) {
        var settings = getSensorSettingsOrCreate(sensorId)
        settings.temperatureOffset = temperatureOffset
        settings.temperatureOffsetDate = Date()
        settings.lastUpdated = Date().time / 1000
        settings.update()
    }

    fun clearTemperatureCalibration(sensorId: String) {
        var settings = getSensorSettings(sensorId)
        settings?.let {
            it.temperatureOffset = null
            it.temperatureOffsetDate = null
            settings.lastUpdated = Date().time / 1000
            it.update()
        }
    }

    fun setSensorPressureCalibrationOffset(sensorId: String, offset: Double) {
        var settings = getSensorSettingsOrCreate(sensorId)
        settings.pressureOffset = offset
        settings.pressureOffsetDate = Date()
        settings.lastUpdated = Date().time / 1000
        settings.update()
    }

    fun clearPressureCalibration(sensorId: String) {
        val settings = getSensorSettings(sensorId)
        settings?.let {
            it.pressureOffset = null
            it.pressureOffsetDate = null
            it.lastUpdated = Date().time / 1000
            it.update()
        }
    }

    fun setSensorHumidityOffset(sensorId: String, offset: Double) {
        val settings = getSensorSettingsOrCreate(sensorId)
        settings.humidityOffset = offset
        settings.humidityOffsetDate = Date()
        settings.lastUpdated = Date().time / 1000
        settings.update()
    }

    fun clearHumidityCalibration(sensorId: String) {
        val settings = getSensorSettings(sensorId)
        settings?.let {
            it.humidityOffset = null
            it.humidityOffsetDate = null
            it.lastUpdated = Date().time / 1000
            it.update()
        }
    }

    fun setDefaultSensorBackground(sensorId: String, defaultBackground: Int) {
        val settings = getSensorSettingsOrCreate(sensorId)
        settings.userBackground = null
        settings.defaultBackground = defaultBackground
        settings.networkBackground = null
        settings.imageUrl = null
        settings.update()
    }

    fun updateSensorBackground(
        sensorId: String,
        userBackground: String?,
        defaultBackground: Int?,
        networkBackground: String?,
        timestamp: Long = Date().time / 1000,
        imageUrl: String? = null,
    ) {
        val settings = getSensorSettingsOrCreate(sensorId)
        settings.userBackground = userBackground
        settings.defaultBackground = defaultBackground ?: 0
        settings.networkBackground = networkBackground
        settings.backgroundTimestamp = timestamp
        settings.lastUpdated = maxOf(settings.lastUpdated, timestamp)
        imageUrl?.let {
            settings.imageUrl = it
        }
        settings.update()
    }

    fun updateNetworkBackground(sensorId: String, networkBackground: String?, timestamp: Long? = null) {
        Timber.d("updateNetworkBackground $sensorId $networkBackground")
        val settings = getSensorSettingsOrCreate(sensorId)
        val updateTime = timestamp ?: (Date().time / 1000)
        settings.networkBackground = networkBackground
        settings.backgroundTimestamp = updateTime
        settings.lastUpdated = updateTime
        settings.update()
    }

    fun setSensorOwner(sensorId: String, owner: String?, isNetworkSensor: Boolean?) {
        val settings = getSensorSettingsOrCreate(sensorId)
        settings.owner = owner
        settings.networkSensor = isNetworkSensor ?: settings.networkSensor
        if (owner == null) {
            settings.subscriptionName = null
        }
        settings.update()
    }

    fun updateLastSync(sensorId: String, date: Date?) {
        val settings = getSensorSettingsOrCreate(sensorId)
        settings.lastSync = date
        settings.update()
    }

    fun clearLastSync(sensorId: String) {
        val settings = getSensorSettingsOrCreate(sensorId)
        settings.lastSync = null
        settings.networkHistoryLastSync = null
        settings.update()
    }

    // The sync and a graph's history download each write their own timestamp, and run at the same
    // time. Each writes only its column: saving the whole row would put back the other's value
    // as it was when the row was read. Neither creates the row: a sensor deleted meanwhile stays
    // deleted.
    fun updateNetworkLastSync(sensorId: String, date: Date) {
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.networkLastSync.eq(date))
            .where(SensorSettings_Table.id.eq(sensorId))
            .execute()
    }

    fun updateNetworkHistoryLastSync(sensorId: String, date: Date) {
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.networkHistoryLastSync.eq(date))
            .where(SensorSettings_Table.id.eq(sensorId))
            .execute()
    }

    fun clearLastSyncGatt() {
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.lastSync.eq(null))
            .execute()
    }

    fun setSensorFirmware(sensorId: String, firmware: String?) {
        getSensorSettings(sensorId)?.let {
            it.firmware = firmware
            it.update()
        }
    }

    fun updateUseDefaultSensorOrder(sensorId: String, enabled: Boolean, timestamp: Long) {
        getSensorSettings(sensorId)?.let { settings ->
            if (timestamp > settings.defaultDisplayOrderTimestamp) {
                settings.defaultDisplayOrder = enabled
                settings.defaultDisplayOrderTimestamp = timestamp
                settings.update()
            }
        }
    }

    fun newDisplayOrder(sensorId: String, displayOrder: String, timestamp: Long) {
        getSensorSettings(sensorId)?.let { settings ->
            if (timestamp > settings.displayOrderTimestamp) {
                settings.displayOrder = displayOrder
                settings.displayOrderTimestamp = timestamp
                settings.update()
            }
        }
    }

    fun newDescription(sensorId: String, description: String?, timestamp: Long) {
        getSensorSettings(sensorId)?.let { settings ->
            if (timestamp > settings.descriptionTimestamp) {
                settings.description = description
                settings.descriptionTimestamp = timestamp
                settings.update()
            }
        }
    }
}