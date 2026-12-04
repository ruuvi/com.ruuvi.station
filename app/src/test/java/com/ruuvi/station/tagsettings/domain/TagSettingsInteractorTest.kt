package com.ruuvi.station.tagsettings.domain

import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.image.ImageInteractor
import com.ruuvi.station.network.data.response.SensorSettings_defaultDisplayOrder
import com.ruuvi.station.network.data.response.SensorSettings_description
import com.ruuvi.station.network.domain.OperationStatus
import com.ruuvi.station.network.domain.RuuviNetworkInteractor
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class TagSettingsInteractorTest {
    private val tagRepository = mock<TagRepository>()
    private val sensorSettingsRepository = mock<SensorSettingsRepository>()
    private val networkInteractor = mock<RuuviNetworkInteractor>()
    private val imageInteractor = mock<ImageInteractor>()
    private val interactor = TagSettingsInteractor(
        tagRepository = tagRepository,
        preferencesRepository = mock<PreferencesRepository>(),
        sensorSettingsRepository = sensorSettingsRepository,
        networkInteractor = networkInteractor,
        imageInteractor = imageInteractor,
    )

    @Test
    fun `deleting an owned network sensor removes it locally then unclaims it`() {
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(SensorSettings(
            id = SENSOR_ID,
            networkSensor = true,
            owner = EMAIL,
        ))
        whenever(networkInteractor.getEmail()).thenReturn(EMAIL)

        interactor.deleteTagsAndRelatives(SENSOR_ID, deleteData = true)

        verify(tagRepository).deleteSensorAndRelatives(SENSOR_ID)
        verify(networkInteractor).unclaimSensor(SENSOR_ID, true)
        verify(networkInteractor, never()).unshareSensor(anyOrNull(), anyOrNull())
    }

    @Test
    fun `deleting a shared network sensor unshares it from the current user`() {
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(SensorSettings(
            id = SENSOR_ID,
            networkSensor = true,
            owner = "owner@example.com",
        ))
        whenever(networkInteractor.getEmail()).thenReturn(EMAIL)

        interactor.deleteTagsAndRelatives(SENSOR_ID, deleteData = false)

        verify(tagRepository).deleteSensorAndRelatives(SENSOR_ID)
        verify(networkInteractor).unshareSensor(EMAIL, SENSOR_ID)
        verify(networkInteractor, never()).unclaimSensor(anyOrNull(), anyOrNull())
    }

    @Test
    fun `local sensor settings changes are not sent to the network`() {
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(SensorSettings(id = SENSOR_ID))

        interactor.setUseDefaultSensorsOrder(SENSOR_ID, useDefault = false)

        verify(sensorSettingsRepository).updateUseDefaultSensorOrder(eq(SENSOR_ID), eq(false), any())
        verify(networkInteractor, never()).updateSensorSetting(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `network sensor display order change is persisted and queued with one timestamp`() {
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(SensorSettings(
            id = SENSOR_ID,
            networkSensor = true,
        ))

        interactor.setUseDefaultSensorsOrder(SENSOR_ID, useDefault = false)

        val localTimestamp = argumentCaptor<Long>()
        val networkTimestamp = argumentCaptor<Long>()
        verify(sensorSettingsRepository).updateUseDefaultSensorOrder(eq(SENSOR_ID), eq(false), localTimestamp.capture())
        verify(networkInteractor).updateSensorSetting(
            eq(SENSOR_ID),
            eq(SensorSettings_defaultDisplayOrder),
            eq("false"),
            networkTimestamp.capture(),
        )
        assertEquals(localTimestamp.lastValue, networkTimestamp.lastValue)
    }

    @Test
    fun `network description change is persisted and returns the network operation flow`() {
        val status = emptyFlow<OperationStatus>()
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(SensorSettings(
            id = SENSOR_ID,
            networkSensor = true,
        ))
        whenever(networkInteractor.updateSensorSettingWithStatus(eq(SENSOR_ID), eq(SensorSettings_description), eq("Kitchen"), any()))
            .thenReturn(status)

        val result = interactor.updateDescriptionWithStatus(SENSOR_ID, "Kitchen")

        assertSame(status, result)
        verify(sensorSettingsRepository).newDescription(eq(SENSOR_ID), eq("Kitchen"), any())
    }

    @Test
    fun `local description change is persisted without a network operation`() {
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(SensorSettings(id = SENSOR_ID))

        val result = interactor.updateDescriptionWithStatus(SENSOR_ID, null)

        assertNull(result)
        verify(sensorSettingsRepository).newDescription(eq(SENSOR_ID), eq(null), any())
        verify(networkInteractor, never()).updateSensorSettingWithStatus(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `setting a network background deletes the previous file and uploads the new one`() {
        whenever(sensorSettingsRepository.getSensorSettings(SENSOR_ID)).thenReturn(SensorSettings(
            id = SENSOR_ID,
            userBackground = OLD_IMAGE,
            networkSensor = true,
        ))

        interactor.setBackgroundImage(SENSOR_ID, NEW_IMAGE, uploadNow = true)

        verify(imageInteractor, times(1)).deleteFile(OLD_IMAGE)
        verify(sensorSettingsRepository, times(1)).updateSensorBackground(eq(SENSOR_ID), eq(NEW_IMAGE), eq(0), eq(null), any(), eq(null))
        verify(networkInteractor, times(1)).uploadImage(SENSOR_ID, NEW_IMAGE, true)
    }

    companion object {
        private const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
        private const val EMAIL = "user@example.com"
        private const val OLD_IMAGE = "file:///old.jpg"
        private const val NEW_IMAGE = "file:///new.jpg"
    }
}
