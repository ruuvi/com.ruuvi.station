package com.ruuvi.station.firebase.domain

import android.content.Context
import com.ruuvi.station.R
import com.ruuvi.station.alarm.domain.AlertNotificationInteractor
import com.ruuvi.station.database.domain.AlarmRepository
import com.ruuvi.station.firebase.data.AlertMessage
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.UnitType.TemperatureUnit
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class PushAlertInteractorTest {
    private val notificationInteractor = mock<AlertNotificationInteractor>()
    private val unitsConverter = mock<UnitsConverter>()
    private val alarmRepository = mock<AlarmRepository>()
    private val interactor = PushAlertInteractor(
        alertNotificationInteractor = notificationInteractor,
        unitsConverter = unitsConverter,
        alarmRepository = alarmRepository,
    )
    private val context = mock<Context>()

    @Test
    fun `dew point notification preserves a Fahrenheit threshold from the push payload`() {
        val message = alertMessage(
            currentValue = 51.0,
            thresholdValue = 50.0,
            alertUnit = TemperatureUnit.Fahrenheit.unitCode,
        )
        whenever(unitsConverter.getDisplayValue(50f)).thenReturn("50")
        whenever(unitsConverter.getTemperatureUnitString(TemperatureUnit.Fahrenheit)).thenReturn("°F")
        whenever(
            context.getString(R.string.alert_notification_dew_point_high_threshold, "50 °F"),
        ).thenReturn("Dew point is above 50 °F")

        val result = interactor.getDewPointMessage(message, context)

        assertEquals("Dew point is above 50 °F", result)
        verify(unitsConverter, never()).getTemperatureValue(anyOrNull(), anyOrNull())
    }

    private fun alertMessage(
        currentValue: Double,
        thresholdValue: Double,
        alertUnit: String,
    ) = AlertMessage(
        name = "Kitchen",
        id = "AA:BB:CC:DD:EE:FF",
        alertType = "dewpoint",
        triggerType = "high",
        currentValue = currentValue,
        thresholdValue = thresholdValue,
        alertUnit = alertUnit,
        alertData = "",
        showLocallyFormatted = true,
        title = "",
        body = "",
        subtitle = "",
    )
}
