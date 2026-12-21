package com.ruuvi.station.alarm.domain

import android.content.Context
import com.raizlabs.android.dbflow.config.FlowManager
import com.ruuvi.station.R
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.tables.Alarm
import com.ruuvi.station.database.domain.AlarmRepository
import com.ruuvi.station.database.tables.FavouriteSensorQuery
import com.ruuvi.station.database.tables.RuuviTagEntity
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tag.domain.TagConverter
import com.ruuvi.station.tag.domain.VisibleMeasurementsOrderInteractor
import com.ruuvi.station.units.domain.MovementConverter
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.Accuracy
import com.ruuvi.station.units.model.UnitType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class MouldRiskAlertTest {
    private val preferences: PreferencesRepository = mock()
    private val settings: SensorSettingsRepository = mock()
    private val context: Context = mock()
    private lateinit var units: UnitsConverter
    private lateinit var converter: TagConverter
    private lateinit var checker: AlarmCheckInteractor
    private lateinit var alarms: AlarmsInteractor
    private lateinit var flowManager: MockedStatic<FlowManager>

    @Before fun setUp() {
        // FavouriteSensorQuery builds its SQL column list during class initialization.
        flowManager = mockStatic(FlowManager::class.java)
        flowManager.`when`<String> { FlowManager.getTableName(SensorSettings::class.java) }.thenReturn("SensorSettings")
        flowManager.`when`<String> { FlowManager.getTableName(RuuviTagEntity::class.java) }.thenReturn("RuuviTagEntity")
        whenever(context.getString(any<Int>())).thenReturn("")
        whenever(context.getString(any<Int>(), any())).thenAnswer { "${it.getArgument<Int>(0)}:${it.getArgument<Any>(1)}" }
        whenever(context.getString(any<Int>(), any(), any())).thenReturn("formatted")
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
        converter = TagConverter(units, MovementConverter(context), VisibleMeasurementsOrderInteractor(preferences, settings))
        checker = AlarmCheckInteractor(context, converter, mock(), mock(), preferences, units, mock())
        alarms = AlarmsInteractor(context, mock<TagRepository>(), mock(), units, mock(), checker)
    }

    @After fun tearDown() { flowManager.close() }

    @Test fun `alert covers the whole 0 to 100 scale in whole steps and stays on this device`() {
        val type = AlarmType.MOULD_INDEX
        assertEquals(0.0..100.0, type.possibleRange)
        assertEquals(0.0..100.0, type.extraRange)
        assertEquals(1.0, type.step, 0.0)
        assertEquals(0, type.roundPlaces)
        assertEquals(type, AlarmType.getByDbCode(19))
        // The backend has no mould risk alert yet: a null code keeps it out of cloud requests and sync.
        assertNull(type.networkCode)
        assertEquals(type, UnitType.MouldRisk.Index.alarmType)
    }

    @Test fun `manual limits keep two decimals while slider values are whole numbers`() {
        assertEquals("49.25", alarms.getDisplayValue(49.25f, AlarmType.MOULD_INDEX.roundPlaces))
        assertEquals("49.5", alarms.getDisplayValue(49.5f, AlarmType.MOULD_INDEX.roundPlaces))
        assertEquals("50", alarms.getDisplayValue(50f, AlarmType.MOULD_INDEX.roundPlaces))
    }

    @Test fun `alert is offered only while the index is a visible measurement`() {
        val visible = sensor(temperature = 20.0, humidity = 90.0, displayOrder = "[\"TEMPERATURE_C\",\"MOULD_INDEX\"]")
        val hidden = sensor(temperature = 20.0, humidity = 90.0, displayOrder = "[\"TEMPERATURE_C\",\"HUMIDITY_0\"]")
        val noHumidity = sensor(temperature = 20.0, humidity = null, displayOrder = "[\"TEMPERATURE_C\",\"MOULD_INDEX\"]")
        // Outside its temperature range the index is only temporarily unavailable: still offered.
        val cold = sensor(temperature = -5.0, humidity = 90.0, displayOrder = "[\"MOULD_INDEX\"]")

        assertTrue(AlarmType.MOULD_INDEX in alarms.getAvailableAlarmTypesForSensor(visible))
        assertFalse(AlarmType.MOULD_INDEX in alarms.getAvailableAlarmTypesForSensor(hidden))
        assertFalse(AlarmType.MOULD_INDEX in alarms.getAvailableAlarmTypesForSensor(noHumidity))
        assertTrue(AlarmType.MOULD_INDEX in alarms.getAvailableAlarmTypesForSensor(cold))
    }

    @Test fun `alert compares the calibrated unrounded score with its limits`() {
        val alarm = Alarm(min = 20.0, max = 60.25, type = AlarmType.MOULD_INDEX.value, enabled = true)

        // At 20 °C the score is 50 + 2.5 * (RH - 80).
        assertFalse(checker.checkAlarm(sensor(20.0, 84.0), alarm)) // 60.0: inside
        assertTrue(checker.checkAlarm(sensor(20.0, 84.2), alarm)) // 60.5: above 60.25, displayed as 61 or not
        assertTrue(checker.checkAlarm(sensor(20.0, 67.6), alarm)) // 19.0: below 20
        assertFalse(checker.checkAlarm(sensor(20.0, 68.0), alarm)) // exactly 20.0: not below
        // The humidity offset is applied before the score is calculated: 80 + 4.2 = 84.2.
        assertTrue(checker.checkAlarm(sensor(20.0, 80.0, humidityOffset = 4.2), alarm))
        assertFalse(checker.checkAlarm(sensor(20.0, 80.0), alarm))
    }

    @Test fun `an unavailable index never triggers the alert`() {
        val alarm = Alarm(min = 20.0, max = 30.0, type = AlarmType.MOULD_INDEX.value, enabled = true)

        // These would read as 0 or 100 if unavailable values were compared.
        assertFalse(checker.checkAlarm(sensor(-5.0, 100.0), alarm))
        assertFalse(checker.checkAlarm(sensor(50.0, 100.0), alarm))
        assertFalse(checker.checkAlarm(sensor(20.0, null), alarm))
    }

    @Test fun `notification names the limit that was crossed`() {
        val alarm = Alarm(min = 20.0, max = 60.25, type = AlarmType.MOULD_INDEX.value, enabled = true)

        val high = checker.AlarmChecker(sensor(20.0, 90.0), alarm).getMessage()
        val low = checker.AlarmChecker(sensor(20.0, 60.0), alarm).getMessage()

        assertEquals("${R.string.alert_notification_mould_risk_high_threshold}:60.25", high)
        assertEquals("${R.string.alert_notification_mould_risk_low_threshold}:20", low)
    }

    @Test fun `in cloud mode only alerts without a cloud code are checked on this device`() {
        val alarmRepository = mock<AlarmRepository>()
        val notifications = mock<AlertNotificationInteractor>()
        val localChecker = AlarmCheckInteractor(context, converter, mock(), alarmRepository, preferences, units, notifications)
        // Both triggered: at 20 °C and 90% the index is 75 and the temperature is above 10.
        val temperatureAlarm = Alarm(id = 1, ruuviTagId = "sensor", min = 0.0, max = 10.0,
            type = AlarmType.TEMPERATURE.value, enabled = true)
        val mouldAlarm = Alarm(id = 2, ruuviTagId = "sensor", min = 0.0, max = 50.0,
            type = AlarmType.MOULD_INDEX.value, enabled = true)
        whenever(alarmRepository.getForSensor("sensor")).thenReturn(listOf(temperatureAlarm, mouldAlarm))
        val tag = sensor(temperature = 20.0, humidity = 90.0)

        localChecker.checkAlarms(tag, localOnly = true)
        verify(notifications).notify(eq(2), any())
        verify(notifications, never()).notify(eq(1), any())

        localChecker.checkAlarms(tag, localOnly = false)
        verify(notifications).notify(eq(1), any())
    }

    private fun sensor(
        temperature: Double?,
        humidity: Double?,
        humidityOffset: Double = 0.0,
        displayOrder: String = "[\"MOULD_INDEX\"]",
    ): RuuviTag = converter.fromDatabase(
        FavouriteSensorQuery(
            id = "sensor",
            latestId = "sensor",
            dataFormat = 5,
            temperature = temperature,
            humidity = humidity,
            humidityOffset = humidityOffset,
            defaultDisplayOrder = false,
            displayOrder = displayOrder,
        )
    )
}
