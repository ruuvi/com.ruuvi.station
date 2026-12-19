package com.ruuvi.station.database.tables

import com.raizlabs.android.dbflow.annotation.*
import com.raizlabs.android.dbflow.structure.BaseModel
import com.raizlabs.android.dbflow.sql.language.SQLite
import com.ruuvi.station.database.domain.LocalDatabase
import com.ruuvi.station.network.data.response.SensorsDenseInfo
import java.util.*

@Table (
    database = LocalDatabase::class,
    useBooleanGetterSetters = false
)
data class SensorSettings(
    @Column
    @PrimaryKey
    var id: String = "",
    @Column
    var createDate: Date? = null,
    @Column
    var name: String? = null,
    @Column
    var defaultBackground: Int = 0,
    @Column
    var userBackground: String? = null,
    @Column
    var networkBackground: String? = null,
    @Column
    var imageUrl: String? = null,
    @Column
    var humidityOffset: Double? = null,
    @Column
    var humidityOffsetDate: Date? = null,
    @Column
    var temperatureOffset: Double? = null,
    @Column
    var temperatureOffsetDate: Date? = null,
    @Column
    var pressureOffset: Double? = null,
    @Column
    var pressureOffsetDate: Date? = null,
    @Column
    var owner: String? = null,
    @Column
    var subscriptionName: String? = null,
    @Column
    var maxHistoryDays: Int? = null,
    @Column
    var lastSync: Date? = null,
    @Column
    var networkLastSync: Date? = null,
    @Column
    var networkSensor: Boolean = false,
    @Column
    var firmware: String? = null,
    @Column
    var networkHistoryLastSync: Date? = null,
    @Column
    var canShare: Boolean? = null,
    @Column
    var defaultDisplayOrder: Boolean = true,
    @Column
    var displayOrder: String? = null,
    @Column
    var lastUpdated: Long = 0L,
    @Column
    var defaultDisplayOrderTimestamp: Long = 0L,
    @Column
    var displayOrderTimestamp: Long = 0L,
    @Column
    var description: String? = null,
    @Column
    var descriptionTimestamp: Long = 0L,
    @Column
    var backgroundTimestamp: Long = 0L,
): BaseModel() {
    val displayName get() = if (name.isNullOrEmpty()) id else name.toString()

    fun updateFromNetwork(sensor: SensorsDenseInfo) {
        name = sensor.name
        owner = sensor.owner.lowercase()
        canShare = sensor.canShare
        humidityOffset = sensor.offsetHumidity
        pressureOffset = sensor.offsetPressure
        temperatureOffset = sensor.offsetTemperature
        networkSensor = true
        subscriptionName = sensor.subscription.subscriptionName
        // The request-ordered allowance writer owns maxHistoryDays.
        lastUpdated = sensor.lastUpdated
        SQLite.update(SensorSettings::class.java)
            .set(SensorSettings_Table.name.eq(name),
                SensorSettings_Table.owner.eq(owner),
                SensorSettings_Table.canShare.eq(canShare),
                SensorSettings_Table.humidityOffset.eq(humidityOffset),
                SensorSettings_Table.pressureOffset.eq(pressureOffset),
                SensorSettings_Table.temperatureOffset.eq(temperatureOffset),
                SensorSettings_Table.networkSensor.eq(networkSensor),
                SensorSettings_Table.subscriptionName.eq(subscriptionName),
                SensorSettings_Table.lastUpdated.eq(lastUpdated))
            .where(SensorSettings_Table.id.eq(id)).execute()
    }

    fun updateImageUrlFromNetwork(picture: String) {
        imageUrl = picture.takeIf { it.isNotBlank() }
        SQLite.update(SensorSettings::class.java).set(SensorSettings_Table.imageUrl.eq(imageUrl))
            .where(SensorSettings_Table.id.eq(id)).execute()
    }
}