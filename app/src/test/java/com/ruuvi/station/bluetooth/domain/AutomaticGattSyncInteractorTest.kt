package com.ruuvi.station.bluetooth.domain

import android.app.Application
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.bluetooth.di.BluetoothScannerInjectionModule
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.bind
import org.kodein.di.direct
import org.kodein.di.instance
import org.kodein.di.singleton
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Date

class AutomaticGattSyncInteractorTest {
    private val gattInteractor = mock<BluetoothGattInteractor>()
    private val preferencesRepository = mock<PreferencesRepository>()
    private val automaticGattSyncInteractor = AutomaticGattSyncInteractor(
        { gattInteractor },
        preferencesRepository,
    )

    @Before
    fun setUp() {
        whenever(gattInteractor.isSyncInProgress(any())).thenReturn(false)
        whenever(gattInteractor.readLogs(any(), any(), any())).thenReturn(true)
        whenever(preferencesRepository.getLastAutomaticGattSyncAttempt(any())).thenReturn(0L)
    }

    @Test
    fun `syncs a present local Air sensor and records the attempt`() {
        val attemptTime = argumentCaptor<Long>()

        automaticGattSyncInteractor.syncIfEligible(
            sensorId = SENSOR_ID,
            lastSync = OLD_LAST_SYNC,
            isAir = true,
            networkSensor = false,
        )

        verify(gattInteractor).readLogs(SENSOR_ID, OLD_LAST_SYNC, manualSync = false)
        verify(preferencesRepository).setLastAutomaticGattSyncAttempt(eq(SENSOR_ID), attemptTime.capture())
        assertTrue(attemptTime.lastValue <= System.currentTimeMillis())
    }

    @Test
    fun `not found sensor remains eligible for immediate retry`() {
        whenever(gattInteractor.readLogs(eq(SENSOR_ID), any(), manualSync = eq(false))).thenReturn(false)

        repeat(2) {
            automaticGattSyncInteractor.syncIfEligible(
                sensorId = SENSOR_ID,
                lastSync = OLD_LAST_SYNC,
                isAir = true,
                networkSensor = false,
            )
        }

        verify(gattInteractor, times(2)).readLogs(SENSOR_ID, OLD_LAST_SYNC, manualSync = false)
        verify(preferencesRepository, never()).setLastAutomaticGattSyncAttempt(eq(SENSOR_ID), anyOrNull())
    }

    @Test
    fun `does not sync a recently attempted sensor`() {
        whenever(preferencesRepository.getLastAutomaticGattSyncAttempt(SENSOR_ID)).thenReturn(System.currentTimeMillis() - 4 * 60 * 1000L)

        automaticGattSyncInteractor.syncIfEligible(
            sensorId = SENSOR_ID,
            lastSync = OLD_LAST_SYNC,
            isAir = true,
            networkSensor = false,
        )

        verify(gattInteractor, never()).readLogs(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `does not sync non-Air cloud or active sensors`() {
        automaticGattSyncInteractor.syncIfEligible(
            sensorId = SENSOR_ID,
            lastSync = OLD_LAST_SYNC,
            isAir = false,
            networkSensor = false,
        )
        automaticGattSyncInteractor.syncIfEligible(
            sensorId = SENSOR_ID,
            lastSync = OLD_LAST_SYNC,
            isAir = true,
            networkSensor = true,
        )
        whenever(gattInteractor.isSyncInProgress(SENSOR_ID)).thenReturn(true)
        automaticGattSyncInteractor.syncIfEligible(
            sensorId = SENSOR_ID,
            lastSync = OLD_LAST_SYNC,
            isAir = true,
            networkSensor = false,
        )

        verify(gattInteractor, never()).readLogs(anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `cold first sync resolves GATT from root without retaining the binding dependency chain`() {
        val application = mock<TestApplication>()
        val di = DI {
            import(BluetoothScannerInjectionModule.module)
            bind<Application>() with singleton { application }
            bind<PreferencesRepository>() with singleton { preferencesRepository }
            bind<BluetoothGattInteractor>(overrides = true) with singleton {
                // Model the GATT -> Bluetooth -> listener -> automatic sync dependency.
                instance<AutomaticGattSyncInteractor>()
                gattInteractor
            }
        }
        whenever(application.di).thenReturn(di)

        val automaticSync = di.direct.instance<AutomaticGattSyncInteractor>()
        verify(gattInteractor, never()).isSyncInProgress(anyOrNull())

        automaticSync.syncIfEligible(
            sensorId = SENSOR_ID,
            lastSync = OLD_LAST_SYNC,
            isAir = true,
            networkSensor = false,
        )

        verify(gattInteractor).readLogs(SENSOR_ID, OLD_LAST_SYNC, manualSync = false)
    }

    private class TestApplication : Application(), DIAware {
        override lateinit var di: DI
    }

    private companion object {
        const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
        val OLD_LAST_SYNC = Date(System.currentTimeMillis() - 10 * 60 * 1000L)
    }
}
