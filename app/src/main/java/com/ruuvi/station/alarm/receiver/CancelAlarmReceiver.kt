package com.ruuvi.station.alarm.receiver

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ruuvi.station.alarm.domain.AlarmCheckInteractor
import com.ruuvi.station.database.domain.AlarmRepository
import com.ruuvi.station.network.domain.RuuviNetworkInteractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance

class CancelAlarmReceiver : BroadcastReceiver(), DIAware {

    override lateinit var di: DI
    private val alarmRepository: AlarmRepository by instance()
    private val networkInteractor: RuuviNetworkInteractor by instance()

    internal var cloudWaitMillis = CLOUD_WAIT_MILLIS

    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult = goAsync()
        di = (context.applicationContext as DIAware).di
        val alarmCheckInteractor: AlarmCheckInteractor by di.instance()

        val alarmId = intent.getIntExtra("alarmId", DEFAULT_ID)
        val notificationId = intent.getIntExtra("notificationId", DEFAULT_ID)

        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (alarmId != DEFAULT_ID) {
                    val alarm = alarmRepository.getById(alarmId)
                    if (alarm != null) {
                        alarmRepository.disableAlarm(alarm)
                        alarmCheckInteractor.removeNotificationById(notificationId)
                        if (networkInteractor.signedIn) {
                            // Only the wait is limited: the request keeps running. It is saved
                            // before it is sent, so if the process is killed first, the next
                            // sync retries it.
                            withTimeoutOrNull(cloudWaitMillis) {
                                networkInteractor.setAlert(alarm)?.join()
                            }
                        }
                        return@launch
                    }
                }
                alarmCheckInteractor.removeNotificationById(notificationId)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val DEFAULT_ID = -1

        // Android reports an ANR if the broadcast isn't finished in time: 10 s for foreground
        // broadcasts, which is how notification actions arrived in our tests, and longer for
        // background ones. A request on a slow connection can take longer than 10 s.
        internal const val CLOUD_WAIT_MILLIS = 5_000L

        fun createPendingIntent(context: Context, alarmId: Int): PendingIntent? {

            val cancelIntent = Intent(context, CancelAlarmReceiver::class.java)
            cancelIntent.putExtra("alarmId", alarmId)
            cancelIntent.putExtra("notificationId", alarmId)
            return PendingIntent.getBroadcast(context, alarmId, cancelIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }
}