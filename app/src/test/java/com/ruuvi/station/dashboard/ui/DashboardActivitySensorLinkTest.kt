package com.ruuvi.station.dashboard.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.IntentCompat
import com.ruuvi.station.dashboard.domain.DashboardSensorLink
import com.ruuvi.station.tagdetails.ui.SensorCardActivity
import com.ruuvi.station.tagdetails.ui.SensorCardOpenType
import com.ruuvi.station.util.ui.UiTestApplication
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** Alert email links: which intents open a sensor card from the dashboard, and that each does so once. */
@RunWith(RobolectricTestRunner::class)
@Config(application = UiTestApplication::class, sdk = [35], qualifiers = "en-rUS-notnight-mdpi")
class DashboardActivitySensorLinkTest {
    private val viewModel = mockk<DashboardActivityViewModel>(relaxed = true)

    @Before
    fun setUp() {
        every { viewModel.findLinkedSensor(any()) } returns null
        every {
            viewModel.findLinkedSensor(CARD_LINK)
        } returns DashboardSensorLink(SENSOR_ID, SensorCardOpenType.CARD)
        every {
            viewModel.findLinkedSensor(ALERTS_LINK)
        } returns DashboardSensorLink(SENSOR_ID, SensorCardOpenType.ALERTS)
        (RuntimeEnvironment.getApplication() as UiTestApplication).dashboardViewModel = viewModel
    }

    @Test
    fun `sensor link opens the sensor card when the dashboard is created`() {
        val dashboard = dashboard(viewIntent(CARD_LINK)).create()

        assertOpened(dashboard, SensorCardOpenType.CARD)
    }

    @Test
    fun `alerts link opens the sensor alerts when the dashboard is created`() {
        val dashboard = dashboard(viewIntent(ALERTS_LINK)).create()

        assertOpened(dashboard, SensorCardOpenType.ALERTS)
    }

    @Test
    fun `link reaching a running dashboard opens the sensor card`() {
        val dashboard = dashboard(Intent()).create()
        assertNothingOpened(dashboard)

        dashboard.newIntent(viewIntent(ALERTS_LINK))
        assertOpened(dashboard, SensorCardOpenType.ALERTS)

        dashboard.newIntent(viewIntent(CARD_LINK))
        assertOpened(dashboard, SensorCardOpenType.CARD)
    }

    @Test
    fun `recreated dashboard does not open the sensor card again`() {
        val dashboard = dashboard(viewIntent(CARD_LINK)).create(Bundle())

        assertNothingOpened(dashboard)
        verify(exactly = 0) { viewModel.findLinkedSensor(any()) }
    }

    @Test
    fun `link to a sensor that is not in the app stays on the dashboard`() {
        val dashboard = dashboard(viewIntent(UNKNOWN_SENSOR_LINK)).create()

        assertNothingOpened(dashboard)
        verify(exactly = 1) { viewModel.findLinkedSensor(UNKNOWN_SENSOR_LINK) }
    }

    @Test
    fun `plain dashboard link stays on the dashboard`() {
        val dashboard = dashboard(viewIntent(DASHBOARD_LINK)).create()

        assertNothingOpened(dashboard)
    }

    @Test
    fun `intent that is not a view action is not read as a link`() {
        val dashboard = dashboard(Intent(Intent.ACTION_MAIN, Uri.parse(CARD_LINK))).create()
        dashboard.newIntent(Intent(Intent.ACTION_SEND, Uri.parse(CARD_LINK)))

        assertNothingOpened(dashboard)
        verify(exactly = 0) { viewModel.findLinkedSensor(any()) }
    }

    private fun dashboard(intent: Intent): ActivityController<DashboardActivity> =
        Robolectric.buildActivity(DashboardActivity::class.java, intent)

    private fun viewIntent(link: String) = Intent(Intent.ACTION_VIEW, Uri.parse(link))

    private fun assertOpened(
        dashboard: ActivityController<DashboardActivity>,
        openType: SensorCardOpenType,
    ) {
        val shadow = shadowOf(dashboard.get())
        val started = shadow.nextStartedActivity
        assertEquals(SensorCardActivity::class.java.name, started.component?.className)
        assertEquals(SENSOR_ID, started.getStringExtra(SensorCardActivity.ARGUMENT_SENSOR_ID))
        assertEquals(
            openType,
            IntentCompat.getSerializableExtra(
                started,
                SensorCardActivity.ARGUMENT_OPEN_TYPE,
                SensorCardOpenType::class.java,
            ),
        )
        assertNull(shadow.nextStartedActivity)
    }

    private fun assertNothingOpened(dashboard: ActivityController<DashboardActivity>) {
        assertNull(shadowOf(dashboard.get()).nextStartedActivity)
    }

    private companion object {
        const val SENSOR_ID = "AA:BB:CC:DD:EE:FF"
        const val DASHBOARD_LINK = "https://station.ruuvi.com/dashboard"
        const val CARD_LINK = "$DASHBOARD_LINK/AA%3ABB%3ACC%3ADD%3AEE%3AFF?env=dev"
        const val ALERTS_LINK = "$DASHBOARD_LINK/AA%3ABB%3ACC%3ADD%3AEE%3AFF/alerts?env=dev"
        const val UNKNOWN_SENSOR_LINK = "$DASHBOARD_LINK/11:22:33:44:55:66"
    }
}
