package com.ruuvi.station.tag.domain

import com.ruuvi.station.graph.model.toMouldRiskEntries
import com.ruuvi.station.vico.model.SegmentType
import android.content.Context
import androidx.compose.ui.graphics.Color
import com.raizlabs.android.dbflow.config.FlowManager
import com.ruuvi.station.R
import com.ruuvi.station.alarm.domain.AlarmType
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.tables.FavouriteSensorQuery
import com.ruuvi.station.database.tables.RuuviTagEntity
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.graph.model.mouldRiskHistory
import com.ruuvi.station.graph.model.preciseValue
import com.ruuvi.station.graph.model.startsSegment
import com.ruuvi.station.network.domain.NetworkDataSyncInteractor
import com.ruuvi.station.network.domain.RuuviNetworkInteractor
import com.ruuvi.station.tagdetails.ui.SensorCardViewModel
import com.ruuvi.station.tagdetails.ui.SensorCardViewModelArguments
import com.ruuvi.station.tagsettings.domain.TagSettingsInteractor
import com.ruuvi.station.tagdetails.domain.TagDetailsInteractor
import com.ruuvi.station.units.domain.MovementConverter
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.domain.aqi.AQI
import com.ruuvi.station.units.domain.score.QualityCalculator
import com.ruuvi.station.units.domain.score.QualityRange
import com.ruuvi.station.units.model.Accuracy
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.units.model.mouldRiskPresentation
import com.ruuvi.station.units.model.toIndexPresentation
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.mockito.kotlin.*
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Date

class MouldRiskIntegrationTest {
    private val preferences: PreferencesRepository = mock()
    private val settings: SensorSettingsRepository = mock()
    private val context: Context = mock()
    private lateinit var units: UnitsConverter
    private lateinit var order: VisibleMeasurementsOrderInteractor
    private lateinit var converter: TagConverter
    private lateinit var flowManager: MockedStatic<FlowManager>

    @Before fun setUp() {
        // FavouriteSensorQuery builds its SQL column list during class initialization.
        flowManager = mockStatic(FlowManager::class.java)
        flowManager.`when`<String> { FlowManager.getTableName(SensorSettings::class.java) }.thenReturn("SensorSettings")
        flowManager.`when`<String> { FlowManager.getTableName(RuuviTagEntity::class.java) }.thenReturn("RuuviTagEntity")
        whenever(context.getString(any<Int>())).thenReturn("")
        whenever(context.getString(any<Int>(), any(), any())).thenReturn("formatted")
        whenever(context.getString(any<Int>(), any())).thenReturn("formatted")
        whenever(context.getText(any<Int>())).thenReturn("")
        whenever(preferences.getTemperatureUnit()).thenReturn(UnitType.TemperatureUnit.Celsius)
        whenever(preferences.getHumidityUnit()).thenReturn(UnitType.HumidityUnit.Relative)
        whenever(preferences.getPressureUnit()).thenReturn(UnitType.PressureUnit.HectoPascal)
        whenever(preferences.getTemperatureAccuracy()).thenReturn(Accuracy.Accuracy2)
        whenever(preferences.getRelativeHumidityAccuracy()).thenReturn(Accuracy.Accuracy2)
        whenever(preferences.getAbsoluteHumidityAccuracy()).thenReturn(Accuracy.Accuracy2)
        whenever(preferences.getDewPointAccuracy()).thenReturn(Accuracy.Accuracy2)
        whenever(preferences.getVoltageAccuracy()).thenReturn(Accuracy.Accuracy2)
        units = UnitsConverter(context, preferences)
        order = VisibleMeasurementsOrderInteractor(preferences, settings)
        converter = TagConverter(units, MovementConverter(context), order)
    }

    @After fun tearDown() { flowManager.close() }

    @Test fun `both sensor families require both input fields and remain opt in`() {
        for (format in listOf(5, 0xE1)) {
            for (temperature in listOf(null, 20.0)) for (humidity in listOf(null, 80.0)) {
                val entity = FavouriteSensorQuery(dataFormat = format, temperature = temperature, humidity = humidity)
                val possible = order.getPossibleDisplayOptions(entity)
                assertEquals(temperature != null && humidity != null, UnitType.MouldRisk.Index in possible)
                assertFalse(UnitType.MouldRisk.Index in order.getDefaultDisplayOrder(entity))
                if (UnitType.MouldRisk.Index in possible) {
                    // Measurement master list: after the air quality values, right before temperature.
                    assertEquals(possible.indexOf(UnitType.TemperatureUnit.Celsius) - 1, possible.indexOf(UnitType.MouldRisk.Index))
                    if (format == 0xE1) {
                        assertEquals(possible.indexOf(UnitType.NOX.NoxIndex) + 1, possible.indexOf(UnitType.MouldRisk.Index))
                    }
                }
                assertEquals(temperature != null && humidity != null, UnitType.MouldRisk.Index in
                    order.getPossibleDisplayOptions(RuuviTagEntity(dataFormat = format, temperature = temperature, humidity = humidity)))
            }
        }
    }

    @Test fun `calibrated live and historical values agree independently of visible input units`() {
        val entity = FavouriteSensorQuery(id = "sensor", latestId = "sensor", temperature = 18.0, humidity = 75.0,
            temperatureOffset = 2.0, humidityOffset = 5.0, defaultDisplayOrder = false, displayOrder = "[\"MOULD_INDEX\"]")
        val historyRepository: SensorHistoryRepository = mock()
        whenever(preferences.isShowAllGraphPoint()).thenReturn(true)
        whenever(settings.getSensorSettings("sensor")).thenReturn(SensorSettings(temperatureOffset = 2.0, humidityOffset = 5.0))
        whenever(historyRepository.getHistory("sensor", 48)).thenReturn(listOf(TagSensorReading(temperature = 18.0, humidity = 75.0)))
        val details = TagDetailsInteractor(mock(), historyRepository, settings, units, preferences)
        val historical = mouldRiskHistory(details.getTagReadings("sensor", 48)).segments.single().values.single()
        for (unit in UnitType.TemperatureUnit.getUnits()) {
            whenever(preferences.getTemperatureUnit()).thenReturn(unit)
            val sensor = converter.fromDatabase(entity)
            val value = sensor.valuesToDisplay.single()
            assertEquals(UnitType.MouldRisk.Index, value.unitType)
            assertEquals(50.0, value.value, 0.0)
            assertEquals(historical, value.value, 0.0)
            assertEquals("50", value.valueWithoutUnit)
            assertEquals("/100", value.unitString)
            assertEquals(20.0, sensor.latestMeasurement!!.temperature!!.original, 0.0)
            assertEquals(80.0, sensor.latestMeasurement!!.humidity!!.original, 0.0)
        }
    }

    @Test fun `missing inputs preserve custom position and produce neutral unavailable presentation`() {
        val entity = FavouriteSensorQuery(temperature = null, humidity = 80.0, defaultDisplayOrder = false,
            displayOrder = "[\"MOULD_INDEX\",\"HUMIDITY_0\"]")
        val sensor = converter.fromDatabase(entity)
        assertEquals(UnitType.MouldRisk.Index, sensor.displayOrder.first())
        val value = sensor.valuesToDisplay.first()
        assertFalse(value.isAvailable)
        assertEquals("—", value.valueWithoutUnit)
        assertEquals("/100", value.unitString)
        assertEquals(R.string.mould_risk_missing_input, value.unavailableReason)
        assertNull(QualityCalculator.calc(value))
        assertNull(value.mouldRiskPresentation().score)
        assertEquals(Color.Gray, value.mouldRiskPresentation().color)
        assertEquals(QualityRange.MouldVeryLow, QualityCalculator.calc(units.getMouldRiskEnvironmentValue(20.0, 40.0)))
    }

    @Test fun `saved and synced measurement codes round trip without introducing defaults`() {
        assertEquals("MOULD_INDEX", UnitType.MouldRisk.Index.getCode())
        val json = "[\"HUMIDITY_0\",\"MOULD_INDEX\",\"TEMPERATURE_F\"]"
        val expected = listOf(UnitType.HumidityUnit.Relative, UnitType.MouldRisk.Index, UnitType.TemperatureUnit.Fahrenheit)
        assertEquals(expected, order.getUserDefinedOrder(json, emptyList()))
        assertEquals(expected, VisibleMeasurementsOrderInteractor(preferences, settings).getUserDefinedOrder(json, emptyList()))
        assertEquals(AlarmType.MOULD_INDEX, UnitType.MouldRisk.Index.alarmType)
        assertNull(UnitType.getByCode("MOULD_UNKNOWN"))
    }

    @Test fun `shared index presentation preserves air quality scores labels and colours`() {
        for (aqi in listOf(AQI.getAQI(null, null), AQI.getAQI(0.0, 420), AQI.getAQI(60.0, 2300))) {
            val presentation = aqi.toIndexPresentation()
            assertEquals(aqi.score, presentation.score)
            assertEquals(aqi.scoreString, presentation.scoreString)
            assertEquals(aqi.color, presentation.color)
            assertEquals(aqi.descriptionRes, presentation.description)
            assertEquals(100, presentation.maximum)
        }
    }

    @Test fun `mould presentation maps all five categories to the agreed colours and labels`() {
        val cases = listOf(
            Triple(60.0, Color(0xFF4BC8B9), R.string.mould_risk_very_low),
            Triple(65.0, Color(0xFF96CC48), R.string.mould_risk_low),
            Triple(70.0, Color(0xFFF7E13E), R.string.mould_risk_elevated),
            Triple(80.0, Color(0xFFF79C21), R.string.mould_risk_high),
            Triple(90.0, Color(0xFFED5021), R.string.mould_risk_very_high)
        )
        cases.forEach { (rh, color, label) ->
            val presentation = units.getMouldRiskEnvironmentValue(20.0, rh).mouldRiskPresentation()
            assertEquals(color, presentation.color)
            assertEquals(label, presentation.description)
        }
    }

    @Test fun `invalid live inputs keep the selected measurement unavailable`() {
        for ((temperature, humidity) in listOf(Double.NaN to 80.0, 20.0 to Double.NaN, 50.0 to 80.0, 20.0 to 105.5)) {
            val sensor = converter.fromDatabase(FavouriteSensorQuery(id = "sensor", latestId = "sensor",
                temperature = temperature, humidity = humidity, defaultDisplayOrder = false,
                displayOrder = "[\"MOULD_INDEX\"]"))
            assertFalse(sensor.valuesToDisplay.single().isAvailable)
            assertNull(sensor.valuesToDisplay.single().mouldRiskPresentation().score)
        }
    }

    @Test fun `both history renderers preserve calibrated scores and gaps for all sampling and display preferences`() = runBlocking<Unit> {
        val readings = listOf(
            TagSensorReading(createdAt = Date(0), temperature = 8.0, humidity = 78.0),
            TagSensorReading(createdAt = Date(1000), temperature = 8.0, humidity = null),
            TagSensorReading(createdAt = Date(2000), temperature = 8.0, humidity = 78.0),
            TagSensorReading(createdAt = Date(3000), temperature = 8.0, humidity = 83.0)
        )
        val historyRepository: SensorHistoryRepository = mock()
        val tagRepository: TagRepository = mock()
        whenever(preferences.getGraphViewPeriodHours()).thenReturn(48)
        whenever(preferences.getGraphPointInterval()).thenReturn(5)
        whenever(settings.getSensorSettings("sensor")).thenReturn(SensorSettings(temperatureOffset = 2.0, humidityOffset = 2.0))
        whenever(historyRepository.getHistory("sensor", 48)).thenReturn(readings)
        // Both graph paths keep where the index is unavailable, with the sensor's calibration.
        whenever(historyRepository.getCompositeHistory("sensor", 48, 5, SensorHistoryRepository.MouldRiskCalibration(temperatureOffset = 2.0, humidityOffset = 2.0))).thenReturn(readings)
        val entity = FavouriteSensorQuery(id = "sensor", latestId = "sensor", temperature = 8.0, humidity = 83.0,
            temperatureOffset = 2.0, humidityOffset = 2.0, defaultDisplayOrder = false, displayOrder = "[\"MOULD_INDEX\"]")
        val details = TagDetailsInteractor(tagRepository, historyRepository, settings, units, preferences)
        // The sheet graph also downloads cloud history: none here, so it shows local history only.
        val network: NetworkDataSyncInteractor = mock { onBlocking { syncSensorHistory(any()) } doReturn false }
        val model = SensorCardViewModel(SensorCardViewModelArguments(), mock(), details, network, mock(),
            preferences, mock(), historyRepository, mock(), mock(), mock(), mock(), units)
        for (allPoints in listOf(true, false)) {
            whenever(preferences.isShowAllGraphPoint()).thenReturn(allPoints)
            for (unit in UnitType.TemperatureUnit.getUnits()) {
                whenever(preferences.getTemperatureUnit()).thenReturn(unit)
                val sensor = converter.fromDatabase(entity)
                whenever(tagRepository.getFavoriteSensorById("sensor")).thenReturn(sensor)
                val popup = withTimeout(5000) { model.getChartData("sensor", UnitType.MouldRisk.Index, 48).first() }
                val fullGraph = withTimeout(5000) { model.historyUpdater("sensor").first() }.single()
                val entries = fullGraph.data!!
                assertEquals(popup.segments.filter { it.segmentType != SegmentType.Dotted }.flatMap { it.values }, entries.map { it.preciseValue })
                assertEquals(listOf(true, true, false), entries.map { it.startsSegment })
                assertEquals(listOf(0f, 2000f, 3000f), entries.map { it.x })
                assertEquals(sensor.valuesToDisplay.single().value, entries.last().preciseValue, 0.0)
                assertEquals(0.0, popup.minValue, 0.0)
                assertEquals(100.0, popup.maxValue, 0.0)
                assertNull(fullGraph.limits)
                assertTrue(fullGraph.latestValueAvailable)
            }
        }
        verify(historyRepository, atLeastOnce()).getHistory("sensor", 48)
        verify(historyRepository, atLeastOnce()).getCompositeHistory("sensor", 48, 5, SensorHistoryRepository.MouldRiskCalibration(temperatureOffset = 2.0, humidityOffset = 2.0))
    }

    @Test fun `gaps in readings are bridged with a dotted line but an unavailable index is not`() {
        val hour = 3_600_000L
        val history = mouldRiskHistory(listOf(
            TagSensorReading(createdAt = Date(0), temperature = 20.0, humidity = 80.0),
            TagSensorReading(createdAt = Date(1000), temperature = 20.0, humidity = 84.0),
            // More than an hour without readings.
            TagSensorReading(createdAt = Date(1000 + hour + 1), temperature = 20.0, humidity = 88.0),
            TagSensorReading(createdAt = Date(2000 + hour), temperature = 20.0, humidity = 88.0),
            // Index unavailable: a hard break.
            TagSensorReading(createdAt = Date(3000 + hour), temperature = 20.0, humidity = null),
            TagSensorReading(createdAt = Date(4000 + hour), temperature = 20.0, humidity = 80.0),
        ))

        assertEquals(listOf(SegmentType.Solid, SegmentType.Dotted, SegmentType.Solid, SegmentType.Single),
            history.segments.map { it.segmentType })
        val bridge = history.segments[1]
        assertEquals(listOf(1000L, 1000 + hour + 1), bridge.timestamps)
        assertEquals(listOf(60.0, 70.0), bridge.values)

        // The full graph keeps both sides of the bridge in one data set, so its gap is dashed.
        val entries = history.toMouldRiskEntries(0)
        assertEquals(listOf(true, false, false, false, true), entries.map { it.startsSegment })
        assertEquals(listOf(50.0, 60.0, 70.0, 70.0, 50.0), entries.map { it.preciseValue })
    }

    @Test fun `display order sync sends the mould code unchanged through the existing settings field`() {
        val network: RuuviNetworkInteractor = mock()
        whenever(settings.getSensorSettings("sensor")).thenReturn(SensorSettings(networkSensor = true))
        val interactor = TagSettingsInteractor(mock(), preferences, settings, network, mock())
        val json = "[\"HUMIDITY_0\",\"MOULD_INDEX\",\"TEMPERATURE_F\"]"
        interactor.newDisplayOrder("sensor", json)
        val timestamp = argumentCaptor<Long>()
        verify(settings).newDisplayOrder(eq("sensor"), eq(json), timestamp.capture())
        verify(network).updateSensorSetting("sensor", "displayOrder", json, timestamp.firstValue)
    }

    @Test fun `unavailable latest history never reuses an old score or drops the selected graph`() = runBlocking<Unit> {
        val details: TagDetailsInteractor = mock()
        val sensor = converter.fromDatabase(FavouriteSensorQuery(id = "sensor", defaultDisplayOrder = false,
            displayOrder = "[\"MOULD_INDEX\"]"))
        whenever(details.getTagById("sensor")).thenReturn(sensor)
        val model = SensorCardViewModel(SensorCardViewModelArguments(), mock(), details, mock(), mock(),
            preferences, mock(), mock(), mock(), mock(), mock(), mock(), units)
        val unavailable = TagSensorReading(createdAt = Date(1000), temperature = 20.0, humidity = null)
        for (readings in listOf(
            listOf(TagSensorReading(createdAt = Date(0), temperature = 20.0, humidity = 60.0), unavailable),
            listOf(unavailable)
        )) {
            // The graph shows the index, so its sampled history keeps where it is unavailable.
            whenever(details.getTagReadings("sensor", keepMouldRiskBreaks = true)).thenReturn(readings)
            val chart = withTimeout(5000) { model.historyUpdater("sensor").first() }.single()
            assertEquals(UnitType.MouldRisk.Index, chart.unitType)
            assertFalse(chart.latestValueAvailable)
            assertEquals(readings.size - 1, chart.data!!.size)
        }
    }
}
