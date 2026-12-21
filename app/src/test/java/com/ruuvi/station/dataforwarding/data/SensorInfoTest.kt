package com.ruuvi.station.dataforwarding.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.raizlabs.android.dbflow.config.FlowManager
import com.ruuvi.station.bluetooth.contract.LogReading
import com.ruuvi.station.database.tables.RuuviTagEntity
import com.ruuvi.station.database.tables.SensorSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SensorInfoTest {
    private val settings = SensorSettings(id = SENSOR_ID, name = "Sensor", temperatureOffset = 1.0)

    // The database tables need DBFlow to be ready when they load.
    @Before
    fun setUp() {
        FlowManager.init(ApplicationProvider.getApplicationContext<Application>())
    }

    @After
    fun tearDown() {
        FlowManager.destroy()
    }

    @Test
    fun `advertisement of Ruuvi Air forwards its air quality values`() {
        val json = SensorInfo(
            RuuviTagEntity(
                id = SENSOR_ID,
                temperature = 21.5,
                dataFormat = AIR_FORMAT,
                pm1 = 1.1,
                pm25 = 2.5,
                pm4 = 4.4,
                pm10 = 10.1,
                co2 = 690,
                voc = 59,
                nox = 2,
                luminosity = 120.25,
                dBaAvg = 41.2,
                dBaPeak = 63.4,
            ),
            settings,
        ).toJson()

        assertAirValues(json)
        assertEquals(22.5, json["temperature"].asDouble, 0.0)
    }

    @Test
    fun `history of Ruuvi Air forwards its air quality values and data format`() {
        val json = SensorInfo.fromGattLogReading(
            LogReading(
                date = Date(0),
                id = SENSOR_ID,
                dataFormat = AIR_FORMAT,
                temperature = 21.5,
                pm1 = 1.1,
                pm25 = 2.5,
                pm4 = 4.4,
                pm10 = 10.1,
                co2 = 690,
                voc = 59,
                nox = 2,
                luminosity = 120.25,
                dBaAvg = 41.2,
                dBaPeak = 63.4,
            ),
            settings,
        ).toJson()

        assertAirValues(json)
        assertEquals(22.5, json["temperature"].asDouble, 0.0)
    }

    @Test
    fun `legacy Ruuvi Air advertisement forwards only its available measurements`() {
        val json = SensorInfo(
            RuuviTagEntity(
                id = SENSOR_ID,
                dataFormat = 0x06,
                temperature = 21.5,
                humidity = 50.0,
                pressure = 101_325.0,
                pm25 = 2.5,
                co2 = 690,
                voc = 59,
                nox = 2,
                luminosity = 120.25,
            ),
            settings,
        ).toJson()

        assertEquals(0x06, json["dataFormat"].asInt)
        assertEquals(22.5, json["temperature"].asDouble, 0.0)
        assertEquals(50.0, json["humidity"].asDouble, 0.0)
        assertEquals(101_325.0, json["pressure"].asDouble, 0.0)
        assertEquals(2.5, json["pm25"].asDouble, 0.0)
        assertEquals(690, json["co2"].asInt)
        assertEquals(59, json["voc"].asInt)
        assertEquals(2, json["nox"].asInt)
        assertEquals(120.25, json["luminosity"].asDouble, 0.0)
        assertEquals(
            setOf("pm25", "co2", "voc", "nox", "luminosity"),
            json.keySet().intersect(AIR_FIELDS),
        )
    }

    @Test
    fun `RuuviTag requests have no air quality fields`() {
        val advertisement = SensorInfo(
            RuuviTagEntity(id = SENSOR_ID, temperature = 21.5, dataFormat = 5),
            settings,
        ).toJson()
        val history = SensorInfo.fromGattLogReading(
            LogReading(date = Date(0), id = SENSOR_ID, temperature = 21.5),
            settings,
        ).toJson()

        listOf(advertisement, history).forEach { json ->
            assertTrue(json.keySet().intersect(AIR_FIELDS).isEmpty())
        }
    }

    private fun SensorInfo.toJson(): JsonObject = Gson().toJsonTree(this).asJsonObject

    private fun assertAirValues(json: JsonObject) {
        assertEquals(AIR_FORMAT, json["dataFormat"].asInt)
        assertEquals(1.1, json["pm1"].asDouble, 0.0)
        assertEquals(2.5, json["pm25"].asDouble, 0.0)
        assertEquals(4.4, json["pm4"].asDouble, 0.0)
        assertEquals(10.1, json["pm10"].asDouble, 0.0)
        assertEquals(690, json["co2"].asInt)
        assertEquals(59, json["voc"].asInt)
        assertEquals(2, json["nox"].asInt)
        assertEquals(120.25, json["luminosity"].asDouble, 0.0)
        assertEquals(41.2, json["dBaAvg"].asDouble, 0.0)
        assertEquals(63.4, json["dBaPeak"].asDouble, 0.0)
    }

    private companion object {
        const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
        const val AIR_FORMAT = 0xE1
        val AIR_FIELDS = setOf(
            "pm1", "pm25", "pm4", "pm10", "co2", "voc", "nox", "luminosity", "dBaAvg", "dBaPeak",
        )
    }
}
