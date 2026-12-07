package com.ruuvi.station.tag.domain

import com.ruuvi.station.alarm.domain.AlarmCheckInteractor
import com.ruuvi.station.alarm.domain.AlarmSensorStatus
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.dashboard.domain.SensorsSortingInteractor
import com.ruuvi.station.database.domain.TagRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class TagInteractorTest {
    private val tagRepository = mock<TagRepository>()
    private val preferencesRepository = mock<PreferencesRepository>()
    private val alarmCheckInteractor = mock<AlarmCheckInteractor>()
    private val sortingInteractor = SensorsSortingInteractor(preferencesRepository, mock())
    private var currentAccount = "first-account"
    private val interactor = TagInteractor(
        tagRepository = tagRepository,
        sensorHistoryRepository = mock(),
        sensorSettingsRepository = mock(),
        preferencesRepository = preferencesRepository,
        alarmCheckInteractor = alarmCheckInteractor,
        tagSettingsInteractor = mock(),
        sortingInteractor = sortingInteractor,
    )

    @Before
    fun setUp() {
        whenever(preferencesRepository.getUserEmail()) doAnswer { currentAccount }
        whenever(preferencesRepository.getSortedSensors()).thenReturn("")
        whenever(alarmCheckInteractor.getAlarmStatus(any())).thenReturn(AlarmSensorStatus.NoAlarms)
    }

    @Test
    fun `cache starts empty without querying sensors or alarms`() {
        assertTrue(interactor.getCachedTags().isEmpty())

        verifyNoInteractions(tagRepository)
        verifyNoInteractions(alarmCheckInteractor)
    }

    @Test
    fun `snapshot includes sorted sensors and computed alarm status without reloading`() {
        whenever(tagRepository.getFavoriteSensors()).thenReturn(listOf(SENSOR_A, SENSOR_B))
        whenever(preferencesRepository.getSortedSensors()).thenReturn("""["sensor-b","sensor-a"]""")
        whenever(alarmCheckInteractor.getAlarmStatus(SENSOR_B)).thenReturn(AlarmSensorStatus.NotTriggered(2))
        val expected = listOf(
            SENSOR_B.copy(alarmSensorStatus = AlarmSensorStatus.NotTriggered(2)),
            SENSOR_A.copy(alarmSensorStatus = AlarmSensorStatus.NoAlarms),
        )

        assertEquals(expected, interactor.getTags())
        assertEquals(expected, interactor.getCachedTags())

        verify(tagRepository, times(1)).getFavoriteSensors()
        verify(alarmCheckInteractor, times(1)).getAlarmStatus(SENSOR_A)
        verify(alarmCheckInteractor, times(1)).getAlarmStatus(SENSOR_B)
    }

    @Test
    fun `snapshot follows a changed dashboard order without reloading sensors`() {
        whenever(tagRepository.getFavoriteSensors()).thenReturn(listOf(SENSOR_A, SENSOR_B))
        interactor.getTags()
        whenever(preferencesRepository.getSortedSensors()).thenReturn("""["sensor-b","sensor-a"]""")

        assertEquals(
            listOf(SENSOR_B.id, SENSOR_A.id),
            interactor.getCachedTags().map { it.id },
        )
        verify(tagRepository, times(1)).getFavoriteSensors()
    }

    @Test
    fun `clearing a custom order restores the default order in the snapshot`() {
        whenever(tagRepository.getFavoriteSensors()).thenReturn(listOf(SENSOR_A, SENSOR_B))
        whenever(preferencesRepository.getSortedSensors()).thenReturn("""["sensor-b","sensor-a"]""")
        interactor.getTags()

        whenever(preferencesRepository.getSortedSensors()).thenReturn("")

        assertEquals(
            listOf(SENSOR_A.id, SENSOR_B.id),
            interactor.getCachedTags().map { it.id },
        )
        verify(tagRepository, times(1)).getFavoriteSensors()
    }

    @Test
    fun `a fresh read replaces the snapshot including an empty sensor list`() {
        whenever(tagRepository.getFavoriteSensors()).thenReturn(listOf(SENSOR_A, SENSOR_B),
            listOf(SENSOR_B),
            emptyList())

        interactor.getTags()
        assertEquals(listOf(SENSOR_A.id, SENSOR_B.id), interactor.getCachedTags().map { it.id })
        interactor.getTags()
        assertEquals(listOf(SENSOR_B.id), interactor.getCachedTags().map { it.id })
        interactor.getTags()
        assertTrue(interactor.getCachedTags().isEmpty())
    }

    @Test
    fun `another account cannot reuse the previous account snapshot`() {
        whenever(tagRepository.getFavoriteSensors()).thenReturn(listOf(SENSOR_A))
        interactor.getTags()

        currentAccount = "second-account"

        assertTrue(interactor.getCachedTags().isEmpty())
        verify(tagRepository, times(1)).getFavoriteSensors()

        whenever(tagRepository.getFavoriteSensors()).thenReturn(listOf(SENSOR_B))
        interactor.getTags()
        assertEquals(listOf(SENSOR_B.id), interactor.getCachedTags().map { it.id })
    }

    @Test
    fun `signing out prevents reuse of the signed in snapshot`() {
        whenever(tagRepository.getFavoriteSensors()).thenReturn(listOf(SENSOR_A))
        interactor.getTags()

        currentAccount = ""

        assertTrue(interactor.getCachedTags().isEmpty())
        verify(tagRepository, times(1)).getFavoriteSensors()
    }

    @Test
    fun `an account change during a read invalidates the startup snapshot`() {
        whenever(tagRepository.getFavoriteSensors()) doAnswer {
            currentAccount = "second-account"
            listOf(SENSOR_A)
        }

        interactor.getTags()

        assertTrue(interactor.getCachedTags().isEmpty())
    }

    private companion object {
        val SENSOR_A = ruuviTagPreview.copy(id = "sensor-a")
        val SENSOR_B = ruuviTagPreview.copy(id = "sensor-b")
    }
}
