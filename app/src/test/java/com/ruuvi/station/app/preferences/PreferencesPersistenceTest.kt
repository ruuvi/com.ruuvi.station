package com.ruuvi.station.app.preferences

import android.app.Application
import android.content.Context
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.content.edit
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.ruuvi.station.app.ui.DarkModeState
import com.ruuvi.station.dashboard.DashboardTapAction
import com.ruuvi.station.dashboard.DashboardType
import com.ruuvi.station.units.model.Accuracy
import com.ruuvi.station.units.model.UnitType.HumidityUnit
import com.ruuvi.station.units.model.UnitType.PressureUnit
import com.ruuvi.station.units.model.UnitType.TemperatureUnit
import com.ruuvi.station.util.BackgroundScanModes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.reflect.KMutableProperty1

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PreferencesPersistenceTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val storage = PreferenceManager.getDefaultSharedPreferences(context)
    private val preferences = Preferences(context)

    @Test
    fun `persists scanning and data forwarding settings`() {
        assertPersisted(Preferences::backgroundScanInterval, 300, 120)
        assertPersisted(Preferences::backgroundScanMode, BackgroundScanModes.BACKGROUND, BackgroundScanModes.DISABLED)
        assertPersisted(Preferences::isFirstStart, true, false)
        assertPersisted(Preferences::isFirstGraphVisit, true, false)
        assertPersisted(Preferences::serviceWakelock, false, true)
        assertPersisted(Preferences::batterySaverEnabled, false, true)
        assertPersisted(Preferences::dataForwardingUrl, "", "https://example.com/measurements")
        assertPersisted(Preferences::dataForwardingLocationEnabled, false, true)
        assertPersisted(Preferences::dataForwardingDuringSyncEnabled, false, true)
        assertPersisted(Preferences::deviceId, "", "test-device")
        assertPersisted(Preferences::bluetoothPermissionRequested, false, true)
        assertPersisted(Preferences::dontShowGattSync, false, true)
    }

    @Test
    fun `uses the default scan mode when the stored mode is unknown`() {
        storage.edit { putInt("pref_background_scan_mode", -1) }

        assertEquals(BackgroundScanModes.BACKGROUND, preferences.backgroundScanMode)
    }

    @Test
    fun `round trips every supported measurement unit and falls back for unknown codes`() {
        for (unit in listOf(TemperatureUnit.Celsius, TemperatureUnit.Fahrenheit, TemperatureUnit.Kelvin)) {
            preferences.temperatureUnit = unit
            assertEquals(unit, preferences.temperatureUnit)
        }
        for (unit in listOf(HumidityUnit.Relative, HumidityUnit.Absolute, HumidityUnit.DewPoint)) {
            preferences.humidityUnit = unit
            assertEquals(unit, preferences.humidityUnit)
        }
        for (unit in listOf(PressureUnit.Pascal, PressureUnit.HectoPascal, PressureUnit.MmHg, PressureUnit.InchHg)) {
            preferences.pressureUnit = unit
            assertEquals(unit, preferences.pressureUnit)
        }

        storage.edit {
            putString("pref_temperature_unit", "unknown")
            putInt("pref_humidity_unit", -1)
            putInt("pref_pressure_unit", -1)
        }

        assertEquals(TemperatureUnit.Celsius, preferences.temperatureUnit)
        assertEquals(HumidityUnit.Relative, preferences.humidityUnit)
        assertEquals(PressureUnit.HectoPascal, preferences.pressureUnit)
    }

    @Test
    fun `persists unit and precision update timestamps`() {
        assertPersisted(Preferences::temperatureUnitLastUpdated, 0L, 101L)
        assertPersisted(Preferences::humidityUnitLastUpdated, 0L, 102L)
        assertPersisted(Preferences::pressureUnitLastUpdated, 0L, 103L)
        assertPersisted(Preferences::temperatureAccuracyLastUpdated, 0L, 104L)
        assertPersisted(Preferences::humidityAccuracyLastUpdated, 0L, 105L)
        assertPersisted(Preferences::pressureAccuracyLastUpdated, 0L, 106L)
        assertPersisted(Preferences::relativeHumidityAccuracyLastUpdated, 0L, 107L)
        assertPersisted(Preferences::absoluteHumidityAccuracyLastUpdated, 0L, 108L)
        assertPersisted(Preferences::dewPointAccuracyLastUpdated, 0L, 109L)
        assertPersisted(Preferences::pmAccuracyLastUpdated, 0L, 110L)
        assertPersisted(Preferences::accelerationAccuracyLastUpdated, 0L, 111L)
        assertPersisted(Preferences::voltageAccuracyLastUpdated, 0L, 112L)
    }

    @Test
    fun `persists measurement precision and recovers from invalid stored precision`() {
        assertEquals(Accuracy.Accuracy2, preferences.temperatureAccuracy)
        for (accuracy in listOf(Accuracy.Accuracy0, Accuracy.Accuracy1, Accuracy.Accuracy2)) {
            preferences.temperatureAccuracy = accuracy
            assertEquals(accuracy, preferences.temperatureAccuracy)
        }
        assertPersisted(Preferences::pressureAccuracy, Accuracy.Accuracy2, Accuracy.Accuracy0)
        assertPersisted(Preferences::pmAccuracy, Accuracy.Accuracy1, Accuracy.Accuracy2)
        assertPersisted(Preferences::accelerationAccuracy, Accuracy.Accuracy2, Accuracy.Accuracy1)
        assertPersisted(Preferences::voltageAccuracy, Accuracy.Accuracy2, Accuracy.Accuracy1)

        storage.edit {
            putInt("pref_accuracy_temperature", -1)
            putInt("pref_accuracy_pm", -1)
        }
        assertEquals(Accuracy.Accuracy2, preferences.temperatureAccuracy)
        assertEquals(Accuracy.Accuracy1, preferences.pmAccuracy)
    }

    @Test
    fun `humidity precision inherits the legacy value and supports per-measurement overrides`() {
        storage.edit { putInt("pref_accuracy_humidity", Accuracy.Accuracy1.code) }

        assertEquals(Accuracy.Accuracy1, preferences.humidityAccuracy)
        assertEquals(Accuracy.Accuracy1, preferences.relativeHumidityAccuracy)
        assertEquals(Accuracy.Accuracy1, preferences.absoluteHumidityAccuracy)
        assertEquals(Accuracy.Accuracy1, preferences.dewPointAccuracy)

        assertPersisted(Preferences::relativeHumidityAccuracy, Accuracy.Accuracy1, Accuracy.Accuracy0)
        assertPersisted(Preferences::absoluteHumidityAccuracy, Accuracy.Accuracy1, Accuracy.Accuracy2)
        assertPersisted(Preferences::dewPointAccuracy, Accuracy.Accuracy1, Accuracy.Accuracy2)
        assertEquals(Accuracy.Accuracy1, preferences.humidityAccuracy)

        preferences.humidityAccuracy = Accuracy.Accuracy0

        assertEquals(Accuracy.Accuracy0, preferences.humidityAccuracy)
        assertEquals(Accuracy.Accuracy0, preferences.relativeHumidityAccuracy)
        assertEquals(Accuracy.Accuracy0, preferences.absoluteHumidityAccuracy)
        assertEquals(Accuracy.Accuracy0, preferences.dewPointAccuracy)
    }

    @Test
    fun `uses the legacy chart period in days until an hourly period is saved`() {
        assertEquals(240, preferences.graphViewPeriodHours)
        preferences.graphViewPeriodDays = 2
        assertEquals(2, preferences.graphViewPeriodDays)
        assertPersisted(Preferences::graphViewPeriodHours, 48, 36)
        preferences.graphViewPeriodDays = 3
        assertEquals(36, preferences.graphViewPeriodHours)
    }

    @Test
    fun `chart size reads legacy settings and clamps the saved level`() {
        assertEquals(1, preferences.chartSizeLevel)
        assertFalse(preferences.increasedChartSize)

        storage.edit { putBoolean("pref_increased_chart_size", true) }
        assertEquals(2, preferences.chartSizeLevel)
        assertTrue(preferences.increasedChartSize)

        storage.edit { putInt("pref_chart_size_level", 20) }
        assertEquals(3, preferences.chartSizeLevel)

        preferences.chartSizeLevel = 20
        assertEquals(3, storage.getInt("pref_chart_size_level", 0))
        assertTrue(storage.getBoolean("pref_increased_chart_size", false))

        preferences.chartSizeLevel = 0
        assertEquals(1, preferences.chartSizeLevel)
        assertFalse(storage.getBoolean("pref_increased_chart_size", true))

        preferences.increasedChartSize = true
        assertEquals(2, preferences.chartSizeLevel)
        preferences.increasedChartSize = false
        assertEquals(1, preferences.chartSizeLevel)
    }

    @Test
    fun `persists chart and dashboard display options`() {
        assertPersisted(Preferences::graphPointInterval, 1, 5)
        assertPersisted(Preferences::graphShowAllPoint, false, true)
        assertPersisted(Preferences::graphShowAllPointLastUpdated, 0L, 100L)
        assertPersisted(Preferences::graphDrawDots, false, true)
        assertPersisted(Preferences::graphDrawDotsLastUpdated, 0L, 200L)
        assertPersisted(Preferences::showChartStats, true, false)
        assertPersisted(Preferences::newChartsUI, false, true)
        assertPersisted(Preferences::visibleMeasurements, false, true)
        assertPersisted(Preferences::dashboardType, DashboardType.IMAGE_VIEW, DashboardType.SIMPLE_VIEW)
        assertPersisted(Preferences::dashboardTypeLastUpdated, 0L, 300L)
        assertPersisted(Preferences::dashboardTapAction, DashboardTapAction.OPEN_CARD, DashboardTapAction.SHOW_CHART)
        assertPersisted(Preferences::dashboardTapActionLastUpdated, 0L, 400L)
        assertPersisted(Preferences::sortedSensors, "", "sensor-b,sensor-a")
        assertPersisted(Preferences::sensorsOrderLastUpdated, 0L, 500L)
        assertPersisted(Preferences::bannerDisabledForVersion, "", "1.2.3")
    }

    @Test
    fun `persists theme choices and uses the system theme for an unknown choice`() {
        assertEquals(DarkModeState.SYSTEM_THEME, preferences.darkMode)
        for (theme in DarkModeState.entries) {
            preferences.darkMode = theme
            assertEquals(theme, preferences.darkMode)
        }

        storage.edit { putInt("pref_darkmode", Int.MIN_VALUE) }
        assertEquals(DarkModeState.SYSTEM_THEME, preferences.darkMode)
    }

    @Test
    fun `persists account and subscription settings`() {
        assertPersisted(Preferences::networkEmail, "", "test@example.com")
        assertPersisted(Preferences::networkToken, "", "test-network-token")
        assertPersisted(Preferences::signedInOnce, false, true)
        assertPersisted(Preferences::lastSyncDate, Long.MIN_VALUE, 100L)
        assertPersisted(Preferences::cloudModeEnabled, false, true)
        assertPersisted(Preferences::cloudModeEnabledLastUpdated, 0L, 200L)
        assertPersisted(Preferences::useDevServer, false, true)
        assertPersisted(Preferences::registeredToken, "", "test-device-token")
        assertPersisted(Preferences::registeredTokenLanguage, "", "fi")
        assertPersisted(Preferences::deviceTokenRefreshDate, Long.MIN_VALUE, 300L)
        assertPersisted(Preferences::subscriptionRefreshDate, Long.MIN_VALUE, 400L)
        assertPersisted(Preferences::subscriptionMaxSharesPerSensor, 0, 3)
        assertPersisted(Preferences::subscriptionMaxSharesTotal, 0, 8)
    }

    @Test
    fun `persists app and notification preferences`() {
        assertPersisted(Preferences::experimentalFeatures, false, true)
        assertPersisted(Preferences::developerSettings, false, true)
        assertPersisted(Preferences::requestForReviewDate, 0L, 100L)
        assertPersisted(Preferences::requestForAppUpdateDate, 0L, 200L)
        assertPersisted(Preferences::acceptTerms, false, true)
        assertPersisted(Preferences::firebaseConsent, false, true)
        assertPersisted(Preferences::limitLocalAlerts, true, false)
        assertPersisted(Preferences::useWebShare, false, true)
        assertPersisted(Preferences::disableEmailNotifications, false, true)
        assertPersisted(Preferences::disableEmailNotificationsLastUpdated, 0L, 300L)
        assertPersisted(Preferences::disablePushNotifications, false, true)
        assertPersisted(Preferences::disablePushNotificationsLastUpdated, 0L, 400L)
        assertPersisted(Preferences::disableTelegramNotifications, false, true)
        assertPersisted(Preferences::disableTelegramNotificationsLastUpdated, 0L, 500L)
        assertPersisted(Preferences::tipsAllowed, false, true)
        assertPersisted(Preferences::tipsAllowedLastUpdated, 0L, 600L)
        assertPersisted(Preferences::marketingConsent, false, true)
    }

    @Test
    fun `clears the automatic sync attempt for only the requested sensor`() {
        assertEquals(0L, preferences.getLastAutomaticGattSyncAttempt("sensor-a"))
        preferences.setLastAutomaticGattSyncAttempt("sensor-a", 100L)
        preferences.setLastAutomaticGattSyncAttempt("sensor-b", 200L)
        assertEquals(100L, preferences.getLastAutomaticGattSyncAttempt("sensor-a"))

        preferences.clearLastAutomaticGattSyncAttempt("sensor-a")

        assertEquals(0L, preferences.getLastAutomaticGattSyncAttempt("sensor-a"))
        assertEquals(200L, preferences.getLastAutomaticGattSyncAttempt("sensor-b"))
    }

    @Test
    fun `marketing prompt history normalizes emails and ignores blank accounts`() {
        preferences.setMarketingConsentPromptLastShown(" Test@Example.com ", 100L)
        preferences.setMarketingConsentPromptLastShown(" ", 200L)

        assertEquals(100L, preferences.getMarketingConsentPromptLastShown("test@example.com"))
        assertEquals(0L, preferences.getMarketingConsentPromptLastShown(" "))
        assertEquals(1, storage.all.size)
    }

    @Test
    fun `resetting subscription shares clears limits and refresh state`() {
        preferences.subscriptionMaxSharesPerSensor = 3
        preferences.subscriptionMaxSharesTotal = 8
        preferences.subscriptionRefreshDate = 100L
        preferences.registeredToken = "test-device-token"
        storage.edit { putInt("pref_subscription_usedSharesTotal", 2) }

        preferences.resetSubscriptionShareSettings()

        assertEquals(0, preferences.subscriptionMaxSharesPerSensor)
        assertEquals(0, preferences.subscriptionMaxSharesTotal)
        assertEquals(Long.MIN_VALUE, preferences.subscriptionRefreshDate)
        assertFalse(storage.contains("pref_subscription_usedSharesTotal"))
        assertEquals("test-device-token", preferences.registeredToken)
    }

    @Test
    fun `resetting app settings restores synced defaults and retains the account`() {
        preferences.humidityUnit = HumidityUnit.Absolute
        preferences.humidityUnitLastUpdated = 100L
        preferences.humidityAccuracy = Accuracy.Accuracy0
        preferences.graphDrawDots = true
        preferences.dashboardType = DashboardType.SIMPLE_VIEW
        preferences.disablePushNotifications = true
        preferences.networkEmail = "test@example.com"
        preferences.networkToken = "test-network-token"
        preferences.chartSizeLevel = 3

        preferences.resetAppSettings()

        assertEquals(HumidityUnit.Relative, preferences.humidityUnit)
        assertEquals(0L, preferences.humidityUnitLastUpdated)
        assertEquals(Accuracy.Accuracy2, preferences.relativeHumidityAccuracy)
        assertFalse(preferences.graphDrawDots)
        assertEquals(DashboardType.IMAGE_VIEW, preferences.dashboardType)
        assertFalse(preferences.disablePushNotifications)
        assertEquals("test@example.com", preferences.networkEmail)
        assertEquals("test-network-token", preferences.networkToken)
        assertEquals(3, preferences.chartSizeLevel)
    }

    @Test
    fun `account and feature LiveData emit saved changes`() {
        assertObserved(preferences.getUserEmailLiveData(), Preferences::networkEmail, "", "test@example.com")
        assertObserved(preferences.getLastSyncDateLiveData(), Preferences::lastSyncDate, Long.MIN_VALUE, 100L)
        assertObserved(preferences.getExperimentalFeaturesLiveData(), Preferences::experimentalFeatures, false, true)
        assertObserved(preferences.getDeveloperSettingsLiveData(), Preferences::developerSettings, false, true)
        assertObserved(preferences.getMarketingConsentLiveData(), Preferences::marketingConsent, false, true)
    }

    private fun <T> assertPersisted(property: KMutableProperty1<Preferences, T>, default: T, saved: T) {
        assertEquals("${property.name} default", default, property.get(preferences))
        property.set(preferences, saved)
        assertEquals("${property.name} saved value", saved, property.get(Preferences(context)))
    }

    private fun <T> assertObserved(
        liveData: LiveData<T>,
        property: KMutableProperty1<Preferences, T>,
        default: T,
        saved: T,
    ) {
        val values = mutableListOf<T>()
        val observer = Observer<T> { values.add(it) }
        liveData.observeForever(observer)
        try {
            property.set(preferences, saved)
            assertEquals(property.name, listOf(default, saved), values)
        } finally {
            liveData.removeObserver(observer)
        }
    }
}
