package com.ruuvi.station.dataforwarding.data

import com.ruuvi.station.bluetooth.contract.LogReading
import com.ruuvi.station.database.tables.RuuviTagEntity
import com.ruuvi.station.database.tables.SensorSettings
import java.util.*

data class SensorInfo(
    var id: String? = null,
    var rssi: Int? = null,
    var name: String? = null,
    var temperature: Double? = null,
    var temperatureOffset: Double = 0.0,
    var humidity: Double? = null,
    var humidityOffset: Double = 0.0,
    var pressure: Double? = null,
    var pressureOffset: Double = 0.0,
    var favorite: Boolean = false,
    var accelX: Double? = null,
    var accelY: Double? = null,
    var accelZ: Double? = null,
    var voltage: Double? = null,
    var updateAt: Date? = null,
    var dataFormat: Int? = null,
    var txPower: Double? = null,
    var movementCounter: Int? = null,
    var measurementSequenceNumber: Int? = null,
    var createDate: Date? = null,
    var connectable: Boolean = false,
    // Ruuvi Air only: null for other sensors, and Gson leaves null fields out of the request.
    var pm1: Double? = null,
    var pm25: Double? = null,
    var pm4: Double? = null,
    var pm10: Double? = null,
    var co2: Int? = null,
    var voc: Int? = null,
    var nox: Int? = null,
    var luminosity: Double? = null,
    var dBaAvg: Double? = null,
    var dBaPeak: Double? = null,
) {
    constructor(tagEntity: RuuviTagEntity, sensorSettings: SensorSettings) :
            this(
                id = tagEntity.id,
                rssi = tagEntity.rssi,
                name = sensorSettings.displayName,
                temperature = tagEntity.temperature?.let { it + (sensorSettings.temperatureOffset ?: 0.0)},
                temperatureOffset = sensorSettings.temperatureOffset ?: 0.0,
                humidity = tagEntity.humidity?.let {it + (sensorSettings.humidityOffset ?: 0.0)},
                humidityOffset = sensorSettings.humidityOffset ?: 0.0,
                pressure = tagEntity.pressure?.let {it + (sensorSettings.pressureOffset ?: 0.0)},
                pressureOffset = sensorSettings.pressureOffset ?: 0.0,
                favorite = tagEntity.favorite,
                accelX = tagEntity.accelX,
                accelY = tagEntity.accelY,
                accelZ = tagEntity.accelZ,
                voltage = tagEntity.voltage,
                updateAt = tagEntity.updateAt,
                dataFormat = tagEntity.dataFormat,
                txPower = tagEntity.txPower,
                movementCounter = tagEntity.movementCounter,
                measurementSequenceNumber = tagEntity.measurementSequenceNumber,
                createDate = sensorSettings.createDate,
                connectable = tagEntity.connectable,
                pm1 = tagEntity.pm1,
                pm25 = tagEntity.pm25,
                pm4 = tagEntity.pm4,
                pm10 = tagEntity.pm10,
                co2 = tagEntity.co2,
                voc = tagEntity.voc,
                nox = tagEntity.nox,
                luminosity = tagEntity.luminosity,
                dBaAvg = tagEntity.dBaAvg,
                dBaPeak = tagEntity.dBaPeak,
            )

    companion object {
        fun fromGattLogReading(logReading: LogReading, sensorSettings: SensorSettings): SensorInfo {
            return SensorInfo(
                id = logReading.id,
                name = sensorSettings.displayName,
                temperature = logReading.temperature?.let { it + (sensorSettings.temperatureOffset ?: 0.0)},
                temperatureOffset = sensorSettings.temperatureOffset ?: 0.0,
                humidity = logReading.humidity?.let {it + (sensorSettings.humidityOffset ?: 0.0)},
                humidityOffset = sensorSettings.humidityOffset ?: 0.0,
                pressure = logReading.pressure?.let {it + (sensorSettings.pressureOffset ?: 0.0)},
                pressureOffset = sensorSettings.pressureOffset ?: 0.0,
                favorite = true,
                updateAt = logReading.date,
                dataFormat = logReading.dataFormat,
                createDate = sensorSettings.createDate,
                connectable = true,
                pm1 = logReading.pm1,
                pm25 = logReading.pm25,
                pm4 = logReading.pm4,
                pm10 = logReading.pm10,
                co2 = logReading.co2,
                voc = logReading.voc,
                nox = logReading.nox,
                luminosity = logReading.luminosity,
                dBaAvg = logReading.dBaAvg,
                dBaPeak = logReading.dBaPeak,
            )
        }
    }
}