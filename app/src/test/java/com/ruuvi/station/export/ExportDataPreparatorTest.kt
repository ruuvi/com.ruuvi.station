package com.ruuvi.station.export

import android.content.Context
import com.raizlabs.android.dbflow.config.FlowManager
import com.ruuvi.station.R
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.tables.RuuviTagEntity
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.units.domain.UnitsConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.Date

class ExportDataPreparatorTest {
    private val context: Context = mock<Context>().also { context ->
        whenever(context.getString(any<Int>())).thenAnswer { "name-${it.getArgument<Int>(0)}" }
    }
    private val tagRepository: TagRepository = mock()
    private val historyRepository: SensorHistoryRepository = mock()
    private val settingsRepository: SensorSettingsRepository = mock()
    private val unitsConverter: UnitsConverter = mock()
    private val preparator = ExportDataPreparator(context, tagRepository, historyRepository, settingsRepository, unitsConverter)
    private lateinit var flowManager: MockedStatic<FlowManager>

    @Before fun setUp() {
        // DBFlow model classes look up their table names during class initialization.
        flowManager = mockStatic(FlowManager::class.java)
        listOf(RuuviTagEntity::class.java, SensorSettings::class.java, TagSensorReading::class.java).forEach { table ->
            flowManager.`when`<String> { FlowManager.getTableName(table) }.thenReturn(table.simpleName)
        }
    }

    @After fun tearDown() { flowManager.close() }

    @Test
    fun `mould risk index comes before temperature and every row keeps its columns`() {
        // Built before stubbing: their classes initialize through the mocked FlowManager.
        val tag = RuuviTagEntity(id = SENSOR, dataFormat = 5, temperature = 20.0, humidity = 80.0, pressure = 100_000.0)
        val settings = SensorSettings(id = SENSOR, humidityOffset = 4.0)
        val history = listOf(
            reading(temperature = 20.0, humidity = 86.0, pressure = 100_000.0),
            // No humidity, no pressure: their cells must stay, empty.
            reading(temperature = 20.0, humidity = null, pressure = null),
            // Outside the index's temperature range.
            reading(temperature = -5.0, humidity = 86.0, pressure = 100_000.0),
        )
        whenever(tagRepository.getTagById(SENSOR)).thenReturn(tag)
        whenever(settingsRepository.getSensorSettings(SENSOR)).thenReturn(settings)
        whenever(historyRepository.getHistory(any<String>(), any<Int>())).thenReturn(history)
        whenever(unitsConverter.getHumidityValue(any<Double>(), any<Double>(), anyOrNull())).thenReturn(1.0)

        val data = preparator.prepareExportData(SENSOR)!!

        val names = data.columns.map { it.name }
        val mouldColumn = names.indexOf("name-${R.string.mould_risk_index}")
        // Measurement master list: right before temperature (and after NOx index on Ruuvi Air).
        assertEquals(names.indexOfFirst { it.startsWith("name-${R.string.temperature} ") } - 1, mouldColumn)
        data.rows.forEach { assertEquals(names.size, it.size) }

        // 86% + 4% offset at 20 °C: 50 + 2.5 * (90 - 80) = 75.
        assertEquals(75.0, data.rows[0][mouldColumn])
        assertNull(data.rows[1][mouldColumn])
        assertNull(data.rows[2][mouldColumn])
        // The value after the pressure columns is still the movement counter.
        val movementColumn = names.indexOf("name-${R.string.movements}")
        assertEquals(7, data.rows[1][movementColumn])
    }

    private fun reading(temperature: Double?, humidity: Double?, pressure: Double?) = TagSensorReading(
        ruuviTagId = SENSOR,
        createdAt = Date(0),
        temperature = temperature,
        humidity = humidity,
        pressure = pressure,
        movementCounter = 7,
        dataFormat = 5,
    )

    private companion object {
        const val SENSOR = "AA:BB:CC:DD:EE:FF"
    }
}
