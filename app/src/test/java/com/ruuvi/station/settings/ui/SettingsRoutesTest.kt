package com.ruuvi.station.settings.ui

import android.content.Context
import com.ruuvi.station.R
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class SettingsRoutesTest {

    private lateinit var mockContext: Context

    @Before
    fun setUp() {
        mockContext = mock()
        whenever(mockContext.getString(R.string.settings_appearance)).thenReturn("Appearance")
        whenever(mockContext.getString(R.string.menu_app_settings)).thenReturn("App settings")
        whenever(mockContext.getString(R.string.settings_global_units)).thenReturn("Units")
        whenever(mockContext.getString(R.string.settings_resolution)).thenReturn("Resolution")
        whenever(mockContext.getString(R.string.settings_temperature)).thenReturn("Temperature unit")
        whenever(mockContext.getString(R.string.settings_humidity)).thenReturn("Humidity unit")
        whenever(mockContext.getString(R.string.settings_pressure)).thenReturn("Pressure unit")
        whenever(mockContext.getString(R.string.settings_background_scan)).thenReturn("Background scan")
        whenever(mockContext.getString(R.string.settings_chart)).thenReturn("Chart settings")
        whenever(mockContext.getString(R.string.ruuvi_cloud)).thenReturn("Ruuvi Cloud")
        whenever(mockContext.getString(R.string.settings_data_forwarding)).thenReturn("Data forwarding")
        whenever(mockContext.getString(R.string.settings_alert_notifications)).thenReturn("Alert notifications")
        whenever(mockContext.getString(R.string.settings_developer)).thenReturn("Developer settings")
    }

    @Test
    fun `getTitleByRoute returns correct title for all routes`() {
        assertEquals("Appearance", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.APPEARANCE))
        assertEquals("Widget font settings", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.WIDGET_FONTS))
        assertEquals("App settings", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.LIST))
        assertEquals("Units", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.GLOBAL_UNITS))
        assertEquals("Units", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.GLOBAL_UNIT_SELECT))
        assertEquals("Resolution", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.RESOLUTION))
        assertEquals("Resolution", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.RESOLUTION_SELECT))
        assertEquals("Temperature unit", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.TEMPERATURE))
        assertEquals("Humidity unit", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.HUMIDITY))
        assertEquals("Pressure unit", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.PRESSURE))
        assertEquals("Background scan", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.BACKGROUNDSCAN))
        assertEquals("Chart settings", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.CHARTS))
        assertEquals("Ruuvi Cloud", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.CLOUD))
        assertEquals("Data forwarding", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.DATAFORWARDING))
        assertEquals("Alert notifications", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.ALERT_NOTIFICATIONS))
        assertEquals("Developer settings", SettingsRoutes.getTitleByRoute(mockContext, SettingsRoutes.DEVELOPER))
        assertEquals("App settings", SettingsRoutes.getTitleByRoute(mockContext, "unknown_route"))
    }

    @Test
    fun `globalUnitSelectRoute formats path correctly`() {
        assertEquals("global_unit_select/temperature", SettingsRoutes.globalUnitSelectRoute("temperature"))
    }

    @Test
    fun `resolutionSelectRoute formats path correctly`() {
        assertEquals("resolution_select/humidity", SettingsRoutes.resolutionSelectRoute("humidity"))
    }
}
