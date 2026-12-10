package com.ruuvi.station.database.domain

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.raizlabs.android.dbflow.config.FlowConfig
import com.raizlabs.android.dbflow.config.FlowManager
import com.ruuvi.station.database.tables.SensorSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

/** The sync's and the history download's timestamps, against a real SQLite database. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SensorSettingsSyncTimestampsTest {
    private val repository = SensorSettingsRepository()

    @Before
    fun setUp() {
        FlowManager.init(FlowConfig.Builder(ApplicationProvider.getApplicationContext()).build())
    }

    @After
    fun tearDown() {
        FlowManager.destroy()
    }

    @Test
    fun `each timestamp is stored in its own column and leaves the rest of the row alone`() {
        SensorSettings(SENSOR_ID, Date(0L), name = "Sensor").insert()

        repository.updateNetworkHistoryLastSync(SENSOR_ID, Date(10_000L))
        repository.updateNetworkLastSync(SENSOR_ID, Date(30_000L))

        val stored = repository.getSensorSettings(SENSOR_ID)!!
        assertEquals(Date(10_000L), stored.networkHistoryLastSync)
        assertEquals(Date(30_000L), stored.networkLastSync)
        assertEquals("Sensor", stored.name)
    }

    @Test
    fun `timestamps of a deleted sensor do not create its settings again`() {
        repository.updateNetworkLastSync(SENSOR_ID, Date(30_000L))
        repository.updateNetworkHistoryLastSync(SENSOR_ID, Date(10_000L))

        assertNull(repository.getSensorSettings(SENSOR_ID))
    }

    private companion object {
        const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
    }
}
