package com.ruuvi.station.dashboard.ui

import android.app.Application
import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.ruuvi.station.R
import android.os.Looper
import com.ruuvi.station.util.ui.RuuviToast
import com.ruuvi.station.util.ui.ToastDuration
import com.ruuvi.station.util.ui.resetToasts
import java.util.concurrent.TimeUnit
import org.robolectric.Shadows
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ManualTimeWarningTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()
    private val owner = TestLifecycleOwner()

    @Before
    fun setUp() {
        resetToasts()
        RuuviToast.cancel()
        ManualTimeWarning.reset()
    }

    @After
    fun tearDown() {
        RuuviToast.cancel()
        // The warning state lives for the process, so later test classes must not inherit it.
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
    fun `only manual time counts as manual, time zone is ignored`() {
        setAuto(time = true, zone = true)
        assertTrue(isAutomaticTimeEnabled(context))

        setAuto(time = false, zone = true)
        assertFalse(isAutomaticTimeEnabled(context))

        setAuto(time = true, zone = false)
        assertTrue(isAutomaticTimeEnabled(context))

        setAuto(time = false, zone = false)
        assertFalse(isAutomaticTimeEnabled(context))
    }

    @Test
    fun `ManualTimeToastEffect shows toast when time is manual on start`() {
        setAuto(time = false, zone = true)
        val message = context.getString(R.string.device_time_set_manually)

        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ManualTimeToastEffect()
            }
        }
        compose.waitForIdle()

        compose.runOnIdle { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START) }
        compose.runOnIdle { assertTrue(RuuviToast.isShowing(message)) }

        // Stopping lifecycle should hide toast
        compose.runOnIdle { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        compose.runOnIdle { assertFalse(RuuviToast.isShowing()) }
    }

    @Test
    fun `ManualTimeToastEffect waits for a toast that is already visible`() {
        setAuto(time = false, zone = true)
        val message = context.getString(R.string.device_time_set_manually)
        RuuviToast.show(context, "Sensor removed")

        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ManualTimeToastEffect()
            }
        }
        compose.waitForIdle()

        compose.runOnIdle { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START) }
        compose.runOnIdle {
            assertTrue(RuuviToast.isShowing("Sensor removed"))
            assertFalse(RuuviToast.isShowing(message))
        }

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(ToastDuration.Short.visibleMillis, TimeUnit.MILLISECONDS)
        compose.runOnIdle { assertTrue(RuuviToast.isShowing(message)) }
    }

    @Test
    fun `ManualTimeToastEffect does not show toast when time is automatic`() {
        setAuto(time = true, zone = true)
        val message = context.getString(R.string.device_time_set_manually)

        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ManualTimeToastEffect()
            }
        }
        compose.waitForIdle()

        compose.runOnIdle { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START) }
        compose.runOnIdle { assertFalse(RuuviToast.isShowing(message)) }
    }

    private fun setAuto(time: Boolean, zone: Boolean) {
        Settings.Global.putInt(context.contentResolver, Settings.Global.AUTO_TIME, if (time) 1 else 0)
        Settings.Global.putInt(context.contentResolver, Settings.Global.AUTO_TIME_ZONE, if (zone) 1 else 0)
    }

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply {
            handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }
        override val lifecycle: Lifecycle = registry
    }
}
