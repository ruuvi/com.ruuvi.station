package com.ruuvi.station.dashboard.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ruuvi.station.R
import com.ruuvi.station.app.ui.components.HideToastWhenScreenStopsEffect
import com.ruuvi.station.util.ui.RuuviToast
import com.ruuvi.station.util.ui.ToastDuration

/** Whether the device sets both its date and time and its time zone automatically. */
internal fun isAutomaticTimeEnabled(context: Context): Boolean {
    val resolver = context.contentResolver
    // Missing settings count as automatic, the platform default, so no false warning is shown.
    return (Settings.Global.getInt(resolver, Settings.Global.AUTO_TIME, 1) != 0) &&
        (Settings.Global.getInt(resolver, Settings.Global.AUTO_TIME_ZONE, 1) != 0)
}

/**
 * Decides when to warn that the device time is set manually: on the first check after the app
 * starts, and whenever automatic time is turned off after that. It does not repeat while the
 * setting stays manual. Kept for the app process, so reopening the dashboard does not warn again.
 */
internal object ManualTimeWarning {
    private var lastAutomatic: Boolean? = null

    fun shouldWarn(automatic: Boolean): Boolean {
        val previous = lastAutomatic
        lastAutomatic = automatic
        return !automatic && (previous != false)
    }

    internal fun reset() {
        lastAutomatic = null
    }
}

/**
 * Shows a toast on the dashboard when the device date, time or time zone is set manually, since
 * measurement times are then unreliable. Checked each time the dashboard starts, which also
 * covers returning from the system settings.
 */
@Composable
internal fun ManualTimeToastEffect() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val message = stringResource(R.string.device_time_set_manually)
    val currentMessage by rememberUpdatedState(message)
    HideToastWhenScreenStopsEffect(message)

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if ((event == Lifecycle.Event.ON_START) &&
                ManualTimeWarning.shouldWarn(isAutomaticTimeEnabled(context))
            ) {
                RuuviToast.show(
                    context,
                    currentMessage,
                    duration = ToastDuration.ExtraLong,
                    followToNextScreen = false,
                )
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}
