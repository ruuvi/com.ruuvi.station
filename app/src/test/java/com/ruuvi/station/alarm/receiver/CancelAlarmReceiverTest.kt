package com.ruuvi.station.alarm.receiver

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Intent
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.ruuvi.station.alarm.domain.AlarmCheckInteractor
import com.ruuvi.station.database.domain.AlarmRepository
import com.ruuvi.station.database.tables.Alarm
import com.ruuvi.station.network.domain.RuuviNetworkInteractor
import kotlinx.coroutines.Job
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.bind
import org.kodein.di.singleton
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBroadcastPendingResult
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.TimeUnit

class CancelAlarmTestApplication : Application(), DIAware {
    val alarm: Alarm = mock()
    val alarmRepository: AlarmRepository = mock { on { getById(ALARM_ID) } doReturn alarm }
    val networkInteractor: RuuviNetworkInteractor = mock()
    val alarmCheckInteractor: AlarmCheckInteractor = mock()

    override val di = DI {
        bind<AlarmRepository>() with singleton { alarmRepository }
        bind<RuuviNetworkInteractor>() with singleton { networkInteractor }
        bind<AlarmCheckInteractor>() with singleton { alarmCheckInteractor }
    }

    companion object {
        const val ALARM_ID = 7
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = CancelAlarmTestApplication::class)
class CancelAlarmReceiverTest {
    private val app: CancelAlarmTestApplication = ApplicationProvider.getApplicationContext()

    @Test
    fun `broadcast finishes while the cloud request is still running`() {
        val request = Job()
        whenever(app.networkInteractor.signedIn).thenReturn(true)
        whenever(app.networkInteractor.setAlert(app.alarm)).thenReturn(request)

        val result = receive(cloudWaitMillis = 100)

        shadowOf(result).future.get(5, TimeUnit.SECONDS)
        verify(app.alarmRepository).disableAlarm(app.alarm)
        verify(app.alarmCheckInteractor).removeNotificationById(CancelAlarmTestApplication.ALARM_ID)
        assertTrue("the request must not be cancelled", request.isActive)
    }

    @Test
    fun `notification is removed before the cloud request completes`() {
        val request = Job()
        whenever(app.networkInteractor.signedIn).thenReturn(true)
        whenever(app.networkInteractor.setAlert(app.alarm)).thenReturn(request)

        val result = receive(cloudWaitMillis = 60_000)
        val finished = shadowOf(result).future

        try {
            verify(app.networkInteractor, timeout(5_000)).setAlert(app.alarm)
            verify(app.alarmCheckInteractor).removeNotificationById(CancelAlarmTestApplication.ALARM_ID)
            assertFalse(finished.isDone)
        } finally {
            request.complete()
        }

        finished.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun `broadcast finishes when no cloud request is needed`() {
        whenever(app.networkInteractor.signedIn).thenReturn(true)
        whenever(app.networkInteractor.setAlert(app.alarm)).thenReturn(null)

        val result = receive(cloudWaitMillis = 60_000)

        shadowOf(result).future.get(5, TimeUnit.SECONDS)
        verify(app.networkInteractor).setAlert(app.alarm)
        verify(app.alarmRepository).disableAlarm(app.alarm)
        verify(app.alarmCheckInteractor).removeNotificationById(CancelAlarmTestApplication.ALARM_ID)
    }

    @Test
    fun `signed out alert is disabled locally only`() {
        val result = receive(cloudWaitMillis = 60_000)

        shadowOf(result).future.get(5, TimeUnit.SECONDS)
        verify(app.alarmRepository).disableAlarm(app.alarm)
        verify(app.alarmCheckInteractor).removeNotificationById(CancelAlarmTestApplication.ALARM_ID)
        verify(app.networkInteractor, never()).setAlert(any())
    }

    private fun receive(cloudWaitMillis: Long): BroadcastReceiver.PendingResult {
        val result = ReflectionHelpers.callStaticMethod<BroadcastReceiver.PendingResult>(
            ShadowBroadcastPendingResult::class.java,
            "create",
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(String::class.java, null),
            ClassParameter.from(Bundle::class.java, null),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        val receiver = CancelAlarmReceiver().also { it.cloudWaitMillis = cloudWaitMillis }
        ReflectionHelpers.callInstanceMethod<Any?>(
            receiver,
            "setPendingResult",
            ClassParameter.from(BroadcastReceiver.PendingResult::class.java, result),
        )
        receiver.onReceive(
            app,
            Intent()
                .putExtra("alarmId", CancelAlarmTestApplication.ALARM_ID)
                .putExtra("notificationId", CancelAlarmTestApplication.ALARM_ID),
        )
        return result
    }
}
