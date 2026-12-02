package com.ruuvi.station.dashboard.domain

import com.ruuvi.station.tagdetails.ui.SensorCardOpenType
import com.ruuvi.station.util.MacAddressUtils
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.util.Locale

/**
 * A sensor named by a link in an alert email,
 * `https://station.ruuvi.com/dashboard/<MAC>/<tab>`: the tab name after the MAC
 * (`measurements`, `history`, `alerts` or `settings`) is the tab the sensor card opens on.
 */
data class DashboardSensorLink(
    val sensorId: String,
    val openType: SensorCardOpenType,
) {
    companion object {
        private const val SCHEME = "https"

        // The host DashboardActivity's intent filter claims in AndroidManifest.xml.
        private const val HOST = "station.ruuvi.com"
        private const val DASHBOARD_SEGMENT = "dashboard"

        // The tabs a link can name after the MAC. A link only ever opens a tab.
        private val TABS = mapOf(
            "measurements" to SensorCardOpenType.CARD,
            "history" to SensorCardOpenType.HISTORY,
            "alerts" to SensorCardOpenType.ALERTS,
            "settings" to SensorCardOpenType.SETTINGS,
        )

        /**
         * Returns null for every other link, including a plain `/dashboard`.
         * The MAC may be percent-encoded and in either case; the query is ignored.
         * A link without a tab name, with one this version does not know, or with
         * anything after it opens the measurements, so a link for a later tab still
         * reaches the right sensor.
         */
        fun parse(link: String?): DashboardSensorLink? {
            val uri = try {
                URI(link ?: return null)
            } catch (e: URISyntaxException) {
                return null
            }
            if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
            if (!HOST.equals(uri.host, ignoreCase = true)) return null

            val segments = uri.rawPath.orEmpty()
                .split('/')
                .filter { it.isNotEmpty() }
                .map { URLDecoder.decode(it, Charsets.UTF_8.name()) }
            if (segments.firstOrNull() != DASHBOARD_SEGMENT) return null

            val mac = segments.getOrNull(1) ?: return null
            if (!MacAddressUtils.macIsValid(mac)) return null
            val tab = if (segments.size == 3) TABS[segments[2].lowercase(Locale.ROOT)] else null
            return DashboardSensorLink(mac.uppercase(Locale.ROOT), tab ?: SensorCardOpenType.CARD)
        }
    }
}
