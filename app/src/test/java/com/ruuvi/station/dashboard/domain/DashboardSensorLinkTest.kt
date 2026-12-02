package com.ruuvi.station.dashboard.domain

import com.ruuvi.station.tagdetails.ui.SensorCardOpenType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DashboardSensorLinkTest {
    private val card = DashboardSensorLink(MAC, SensorCardOpenType.CARD)
    private val alerts = DashboardSensorLink(MAC, SensorCardOpenType.ALERTS)
    private val history = DashboardSensorLink(MAC, SensorCardOpenType.HISTORY)
    private val settings = DashboardSensorLink(MAC, SensorCardOpenType.SETTINGS)

    @Test
    fun `measurements link opens the card`() {
        assertEquals(card, DashboardSensorLink.parse("$DASHBOARD/$MAC/measurements"))
        assertEquals(card, DashboardSensorLink.parse("$DASHBOARD/AA%3ABB%3ACC%3ADD%3AEE%3AFF/measurements?env=dev"))
    }

    @Test
    fun `link without a tab name opens the card`() {
        assertEquals(card, DashboardSensorLink.parse("$DASHBOARD/$MAC"))
    }

    @Test
    fun `alerts link opens the alerts`() {
        assertEquals(alerts, DashboardSensorLink.parse("$DASHBOARD/$MAC/alerts"))
    }

    @Test
    fun `history and settings links open those tabs`() {
        assertEquals(history, DashboardSensorLink.parse("$DASHBOARD/$MAC/history"))
        assertEquals(settings, DashboardSensorLink.parse("$DASHBOARD/$MAC/settings"))
        assertEquals(history, DashboardSensorLink.parse("$DASHBOARD/AA%3ABB%3ACC%3ADD%3AEE%3AFF/history?env=dev"))
    }

    @Test
    fun `tab name is matched without regard to case`() {
        assertEquals(alerts, DashboardSensorLink.parse("$DASHBOARD/$MAC/Alerts"))
        assertEquals(history, DashboardSensorLink.parse("$DASHBOARD/$MAC/HISTORY"))
        assertEquals(settings, DashboardSensorLink.parse("$DASHBOARD/$MAC/Settings/"))
    }

    @Test
    fun `percent-encoded MAC is decoded`() {
        assertEquals(card, DashboardSensorLink.parse("$DASHBOARD/AA%3ABB%3ACC%3ADD%3AEE%3AFF"))
        assertEquals(alerts, DashboardSensorLink.parse("$DASHBOARD/AA%3aBB%3aCC%3aDD%3aEE%3aFF/alerts"))
    }

    @Test
    fun `lowercase MAC is returned in upper case`() {
        assertEquals(card, DashboardSensorLink.parse("$DASHBOARD/aa:bb:cc:dd:ee:ff"))
        assertEquals(alerts, DashboardSensorLink.parse("$DASHBOARD/aa%3Abb%3Acc%3Add%3Aee%3Aff/alerts"))
    }

    @Test
    fun `trailing slash is accepted`() {
        assertEquals(card, DashboardSensorLink.parse("$DASHBOARD/$MAC/"))
        assertEquals(alerts, DashboardSensorLink.parse("$DASHBOARD/$MAC/alerts/"))
    }

    @Test
    fun `query and fragment are ignored`() {
        assertEquals(card, DashboardSensorLink.parse("$DASHBOARD/$MAC?env=dev"))
        assertEquals(alerts, DashboardSensorLink.parse("$DASHBOARD/$MAC/alerts?env=dev&tab=history#top"))
    }

    @Test
    fun `host and scheme are matched without regard to case`() {
        assertEquals(card, DashboardSensorLink.parse("HTTPS://Station.Ruuvi.com/dashboard/$MAC"))
    }

    @Test
    fun `plain dashboard link names no sensor`() {
        assertNull(DashboardSensorLink.parse(DASHBOARD))
        assertNull(DashboardSensorLink.parse("$DASHBOARD/"))
        assertNull(DashboardSensorLink.parse("$DASHBOARD?env=dev"))
    }

    @Test
    fun `unknown tab name or anything after it opens the card`() {
        assertEquals(card, DashboardSensorLink.parse("$DASHBOARD/$MAC/share"))
        assertEquals(card, DashboardSensorLink.parse("$DASHBOARD/$MAC/remove"))
        assertEquals(card, DashboardSensorLink.parse("$DASHBOARD/$MAC/alerts/extra"))
        assertEquals(card, DashboardSensorLink.parse("$DASHBOARD/$MAC/settings/remove"))
    }

    @Test
    fun `segment that is not a MAC names no sensor`() {
        assertNull(DashboardSensorLink.parse("$DASHBOARD/alerts"))
        assertNull(DashboardSensorLink.parse("$DASHBOARD/AA:BB:CC:DD:EE"))
        assertNull(DashboardSensorLink.parse("$DASHBOARD/AA:BB:CC:DD:EE:GG"))
        assertNull(DashboardSensorLink.parse("$DASHBOARD/AABBCCDDEEFF"))
        assertNull(DashboardSensorLink.parse("$DASHBOARD/alerts/$MAC"))
        assertNull(DashboardSensorLink.parse("$DASHBOARD/$MAC%2Falerts"))
    }

    @Test
    fun `other paths name no sensor`() {
        assertNull(DashboardSensorLink.parse("https://station.ruuvi.com/$MAC"))
        assertNull(DashboardSensorLink.parse("https://station.ruuvi.com/verify/$MAC"))
        assertNull(DashboardSensorLink.parse("https://station.ruuvi.com/dashboards/$MAC"))
        assertNull(DashboardSensorLink.parse("https://station.ruuvi.com/Dashboard/$MAC"))
        assertNull(DashboardSensorLink.parse("https://station.ruuvi.com/shares/dashboard/$MAC"))
    }

    @Test
    fun `other hosts and schemes name no sensor`() {
        assertNull(DashboardSensorLink.parse("https://devstation.ruuvi.com/dashboard/$MAC"))
        assertNull(DashboardSensorLink.parse("https://station.ruuvi.com.example.org/dashboard/$MAC"))
        assertNull(DashboardSensorLink.parse("http://station.ruuvi.com/dashboard/$MAC"))
        assertNull(DashboardSensorLink.parse("ruuvi-station://widget/1/$MAC"))
        assertNull(DashboardSensorLink.parse("/dashboard/$MAC"))
    }

    @Test
    fun `missing or malformed link names no sensor`() {
        assertNull(DashboardSensorLink.parse(null))
        assertNull(DashboardSensorLink.parse(""))
        assertNull(DashboardSensorLink.parse("not a link"))
        assertNull(DashboardSensorLink.parse("$DASHBOARD/AA:BB:CC:DD:EE:%ZZ"))
        assertNull(DashboardSensorLink.parse("mailto:support@ruuvi.com"))
    }

    private companion object {
        const val MAC = "AA:BB:CC:DD:EE:FF"
        const val DASHBOARD = "https://station.ruuvi.com/dashboard"
    }
}
