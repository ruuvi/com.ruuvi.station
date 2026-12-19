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
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.name.eq(settings.name),
                SensorSettings_Table.lastUpdated.eq(settings.lastUpdated))
            .where(SensorSettings_Table.id.eq(sensorId)).execute()
    }

    fun setSensorTemperatureCalibrationOffset(sensorId: String, temperatureOffset: Double) {
        var settings = getSensorSettingsOrCreate(sensorId)
        settings.temperatureOffset = temperatureOffset
        settings.temperatureOffsetDate = Date()
        settings.lastUpdated = Date().time / 1000
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.temperatureOffset.eq(settings.temperatureOffset),
                SensorSettings_Table.temperatureOffsetDate.eq(settings.temperatureOffsetDate),
                SensorSettings_Table.lastUpdated.eq(settings.lastUpdated))
            .where(SensorSettings_Table.id.eq(sensorId)).execute()
    }

    fun clearTemperatureCalibration(sensorId: String) {
        var settings = getSensorSettings(sensorId)
        settings?.let {
            it.temperatureOffset = null
            it.temperatureOffsetDate = null
            settings.lastUpdated = Date().time / 1000
            SQLite.update(SensorSettings::class.java)
                .set(SensorSettings_Table.temperatureOffset.eq(it.temperatureOffset),
                    SensorSettings_Table.temperatureOffsetDate.eq(it.temperatureOffsetDate),
                    SensorSettings_Table.lastUpdated.eq(it.lastUpdated))
                .where(SensorSettings_Table.id.eq(sensorId)).execute()
        }
    }

    fun setSensorPressureCalibrationOffset(sensorId: String, offset: Double) {
        var settings = getSensorSettingsOrCreate(sensorId)
        settings.pressureOffset = offset
        settings.pressureOffsetDate = Date()
        settings.lastUpdated = Date().time / 1000
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.pressureOffset.eq(settings.pressureOffset),
                SensorSettings_Table.pressureOffsetDate.eq(settings.pressureOffsetDate),
                SensorSettings_Table.lastUpdated.eq(settings.lastUpdated))
            .where(SensorSettings_Table.id.eq(sensorId)).execute()
    }

    fun clearPressureCalibration(sensorId: String) {
        val settings = getSensorSettings(sensorId)
        settings?.let {
            it.pressureOffset = null
            it.pressureOffsetDate = null
            it.lastUpdated = Date().time / 1000
            SQLite.update(SensorSettings::class.java)
                .set(SensorSettings_Table.pressureOffset.eq(it.pressureOffset),
                    SensorSettings_Table.pressureOffsetDate.eq(it.pressureOffsetDate),
                    SensorSettings_Table.lastUpdated.eq(it.lastUpdated))
                .where(SensorSettings_Table.id.eq(sensorId)).execute()
        }
    }

    fun setSensorHumidityOffset(sensorId: String, offset: Double) {
        val settings = getSensorSettingsOrCreate(sensorId)
        settings.humidityOffset = offset
        settings.humidityOffsetDate = Date()
        settings.lastUpdated = Date().time / 1000
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.humidityOffset.eq(settings.humidityOffset),
                SensorSettings_Table.humidityOffsetDate.eq(settings.humidityOffsetDate),
                SensorSettings_Table.lastUpdated.eq(settings.lastUpdated))
            .where(SensorSettings_Table.id.eq(sensorId)).execute()
    }

    fun clearHumidityCalibration(sensorId: String) {
        val settings = getSensorSettings(sensorId)
        settings?.let {
            it.humidityOffset = null
            it.humidityOffsetDate = null
            it.lastUpdated = Date().time / 1000
            SQLite.update(SensorSettings::class.java)
                .set(SensorSettings_Table.humidityOffset.eq(it.humidityOffset),
                    SensorSettings_Table.humidityOffsetDate.eq(it.humidityOffsetDate),
                    SensorSettings_Table.lastUpdated.eq(it.lastUpdated))
                .where(SensorSettings_Table.id.eq(sensorId)).execute()
        }
    }

    fun setDefaultSensorBackground(sensorId: String, defaultBackground: Int) {
        val settings = getSensorSettingsOrCreate(sensorId)
        settings.userBackground = null
        settings.defaultBackground = defaultBackground
        settings.networkBackground = null
        settings.imageUrl = null
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.userBackground.eq(settings.userBackground),
                SensorSettings_Table.defaultBackground.eq(settings.defaultBackground),
                SensorSettings_Table.networkBackground.eq(settings.networkBackground),
                SensorSettings_Table.imageUrl.eq(settings.imageUrl))
            .where(SensorSettings_Table.id.eq(sensorId)).execute()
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
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.userBackground.eq(settings.userBackground),
                SensorSettings_Table.defaultBackground.eq(settings.defaultBackground),
                SensorSettings_Table.networkBackground.eq(settings.networkBackground),
                SensorSettings_Table.backgroundTimestamp.eq(settings.backgroundTimestamp),
                SensorSettings_Table.lastUpdated.eq(settings.lastUpdated),
                SensorSettings_Table.imageUrl.eq(settings.imageUrl))
            .where(SensorSettings_Table.id.eq(sensorId)).execute()
    }

    fun updateNetworkBackground(sensorId: String, networkBackground: String?, timestamp: Long? = null) {
        Timber.d("updateNetworkBackground $sensorId $networkBackground")
        val settings = getSensorSettingsOrCreate(sensorId)
        val updateTime = timestamp ?: (Date().time / 1000)
        settings.networkBackground = networkBackground
        settings.backgroundTimestamp = updateTime
        settings.lastUpdated = updateTime
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.networkBackground.eq(settings.networkBackground),
                SensorSettings_Table.backgroundTimestamp.eq(settings.backgroundTimestamp),
                SensorSettings_Table.lastUpdated.eq(settings.lastUpdated))
            .where(SensorSettings_Table.id.eq(sensorId)).execute()
    }

    fun setSensorOwner(sensorId: String, owner: String?, isNetworkSensor: Boolean?) {
        val settings = getSensorSettingsOrCreate(sensorId)
        settings.owner = owner
        settings.networkSensor = isNetworkSensor ?: settings.networkSensor
        if (owner == null) {
            settings.subscriptionName = null
        }
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.owner.eq(settings.owner),
                SensorSettings_Table.networkSensor.eq(settings.networkSensor),
                SensorSettings_Table.subscriptionName.eq(settings.subscriptionName))
            .where(SensorSettings_Table.id.eq(sensorId)).execute()
    }

    fun updateLastSync(sensorId: String, date: Date?) {
        val settings = getSensorSettingsOrCreate(sensorId)
        settings.lastSync = date
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.lastSync.eq(settings.lastSync))
            .where(SensorSettings_Table.id.eq(sensorId)).execute()
    }

    fun clearLastSync(sensorId: String) {
        val settings = getSensorSettingsOrCreate(sensorId)
        settings.lastSync = null
        settings.networkHistoryLastSync = null
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.lastSync.eq(settings.lastSync),
                SensorSettings_Table.networkHistoryLastSync.eq(settings.networkHistoryLastSync))
            .where(SensorSettings_Table.id.eq(sensorId)).execute()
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
            SQLite.update(SensorSettings::class.java)
                .set(SensorSettings_Table.firmware.eq(it.firmware))
                .where(SensorSettings_Table.id.eq(sensorId)).execute()
        }
    }

    fun updateUseDefaultSensorOrder(sensorId: String, enabled: Boolean, timestamp: Long) {
        getSensorSettings(sensorId)?.let { settings ->
            if (timestamp > settings.defaultDisplayOrderTimestamp) {
                settings.defaultDisplayOrder = enabled
                settings.defaultDisplayOrderTimestamp = timestamp
                SQLite.update(SensorSettings::class.java)
                    .set(SensorSettings_Table.defaultDisplayOrder.eq(settings.defaultDisplayOrder),
                        SensorSettings_Table.defaultDisplayOrderTimestamp.eq(settings.defaultDisplayOrderTimestamp))
                    .where(SensorSettings_Table.id.eq(sensorId)).execute()
            }
        }
    }

    fun newDisplayOrder(sensorId: String, displayOrder: String, timestamp: Long) {
        getSensorSettings(sensorId)?.let { settings ->
            if (timestamp > settings.displayOrderTimestamp) {
                settings.displayOrder = displayOrder
                settings.displayOrderTimestamp = timestamp
                SQLite.update(SensorSettings::class.java)
                    .set(SensorSettings_Table.displayOrder.eq(settings.displayOrder),
                        SensorSettings_Table.displayOrderTimestamp.eq(settings.displayOrderTimestamp))
                    .where(SensorSettings_Table.id.eq(sensorId)).execute()
            }
        }
    }

    fun newDescription(sensorId: String, description: String?, timestamp: Long) {
        getSensorSettings(sensorId)?.let { settings ->
            if (timestamp > settings.descriptionTimestamp) {
                settings.description = description
                settings.descriptionTimestamp = timestamp
                SQLite.update(SensorSettings::class.java)
                    .set(SensorSettings_Table.description.eq(settings.description),
                        SensorSettings_Table.descriptionTimestamp.eq(settings.descriptionTimestamp))
                    .where(SensorSettings_Table.id.eq(sensorId)).execute()
            }
        }
    }
}