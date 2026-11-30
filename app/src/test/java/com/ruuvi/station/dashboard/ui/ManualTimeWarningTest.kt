package com.ruuvi.station.dashboard.ui

import android.app.Application
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ManualTimeWarningTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun setUp() {
        ManualTimeWarning.reset()
    }

    @Test
    fun `warns on the first check when time is manual`() {
        assertTrue(ManualTimeWarning.shouldWarn(automatic = false))
    }

    @Test
    fun `does not warn when time is automatic`() {
        assertFalse(ManualTimeWarning.shouldWarn(automatic = true))
        assertFalse(ManualTimeWarning.shouldWarn(automatic = true))
    }

    @Test
    fun `does not repeat while time stays manual`() {
        assertTrue(ManualTimeWarning.shouldWarn(automatic = false))
        assertFalse(ManualTimeWarning.shouldWarn(automatic = false))
    }

    @Test
    fun `warns again when automatic time is turned off`() {
        assertTrue(ManualTimeWarning.shouldWarn(automatic = false))
        assertFalse(ManualTimeWarning.shouldWarn(automatic = true))
        assertTrue(ManualTimeWarning.shouldWarn(automatic = false))
    }

    @Test
    fun `manual time or manual time zone counts as manual`() {
        setAuto(time = true, zone = true)
        assertTrue(isAutomaticTimeEnabled(context))

        setAuto(time = false, zone = true)
        assertFalse(isAutomaticTimeEnabled(context))

        setAuto(time = true, zone = false)
        assertFalse(isAutomaticTimeEnabled(context))
    }

    private fun setAuto(time: Boolean, zone: Boolean) {
        Settings.Global.putInt(context.contentResolver, Settings.Global.AUTO_TIME, if (time) 1 else 0)
        Settings.Global.putInt(context.contentResolver, Settings.Global.AUTO_TIME_ZONE, if (zone) 1 else 0)
    }
}
