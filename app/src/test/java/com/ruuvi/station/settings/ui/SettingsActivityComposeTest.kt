package com.ruuvi.station.settings.ui

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Looper
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.core.view.WindowCompat
import androidx.lifecycle.MutableLiveData
import com.ruuvi.station.R
import com.ruuvi.station.app.domain.PowerManagerInterator
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.app.preferences.SharedPreferenceBooleanLiveData
import com.ruuvi.station.app.ui.DarkModeState
import com.ruuvi.station.feature.domain.RuntimeBehavior
import com.ruuvi.station.feature.provider.RuntimeFeatureFlagProvider
import com.ruuvi.station.network.domain.NetworkTokenRepository
import com.ruuvi.station.network.domain.RuuviNetworkRepository
import com.ruuvi.station.settings.domain.AppSettingsInteractor
import com.ruuvi.station.settings.domain.ResolutionSettingsTarget
import com.ruuvi.station.units.model.Accuracy
import com.ruuvi.station.units.model.UnitType.HumidityUnit
import com.ruuvi.station.units.model.UnitType.PressureUnit
import com.ruuvi.station.units.model.UnitType.TemperatureUnit
import com.ruuvi.station.util.BackgroundScanModes
import com.ruuvi.station.util.ui.UiTestApplication
import com.ruuvi.station.widgets.data.WidgetFontOffsets
import com.ruuvi.station.widgets.domain.WidgetFontSettingsInteractor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(application = UiTestApplication::class, sdk = [35], qualifiers = "en-rUS-notnight-mdpi")
class SettingsActivityComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var settingsListViewModel: AppSettingsListViewModel
    private lateinit var appearanceViewModel: AppearanceSettingsViewModel
    private lateinit var widgetFontInteractor: WidgetFontSettingsInteractor
    private var oldMode = AppCompatDelegate.MODE_NIGHT_UNSPECIFIED

    @Before
    fun setUp() {
        oldMode = AppCompatDelegate.getDefaultNightMode()
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)

        val interactor = mock<AppSettingsInteractor>()
        widgetFontInteractor = mock()
        whenever(widgetFontInteractor.getSimpleWidgetFontOffsets()).thenReturn(WidgetFontOffsets.DEFAULT)
        whenever(widgetFontInteractor.getComplexWidgetFontOffsets()).thenReturn(WidgetFontOffsets.DEFAULT)
        val preferences = mock<PreferencesRepository>()
        val runtimeBehavior = mock<RuntimeBehavior>()
        val developerSettings = SharedPreferenceBooleanLiveData(
            sharedPrefs = mock<SharedPreferences> {
                on { getBoolean("developer_settings", true) } doReturn true
            },
            key = "developer_settings",
            defValue = true,
        )

        whenever(preferences.getDeveloperSettingsLiveData()).thenReturn(developerSettings)
        whenever(interactor.getDataForwardingUrl()).thenReturn("")
        whenever(interactor.getDeviceId()).thenReturn("")
        whenever(interactor.getTemperatureUnitLiveData()).thenReturn(MutableLiveData(TemperatureUnit.Celsius))
        whenever(interactor.getHumidityUnitLiveData()).thenReturn(MutableLiveData(HumidityUnit.Relative))
        whenever(interactor.getPressureUnitLiveData()).thenReturn(MutableLiveData(PressureUnit.HectoPascal))
        whenever(interactor.getTemperatureAccuracyLiveData()).thenReturn(MutableLiveData(Accuracy.Accuracy2))
        whenever(interactor.getHumidityAccuracyLiveData()).thenReturn(MutableLiveData(Accuracy.Accuracy2))
        whenever(interactor.getPressureAccuracyLiveData()).thenReturn(MutableLiveData(Accuracy.Accuracy2))
        val accuracyLiveData = ResolutionSettingsTarget.entries.map { MutableLiveData(Accuracy.Accuracy2) }
        whenever(interactor.getAccuracyLiveData(any()))
            .thenReturn(accuracyLiveData.first(), *accuracyLiveData.drop(1).toTypedArray())
        whenever(interactor.getAccuracy(any())).thenReturn(Accuracy.Accuracy2)
        whenever(interactor.getAccuracyList()).thenReturn(Accuracy.entries.toTypedArray())
        whenever(interactor.getAllTemperatureUnits()).thenReturn(listOf(TemperatureUnit.Celsius))
        whenever(interactor.getAllHumidityUnits()).thenReturn(listOf(HumidityUnit.Relative))
        whenever(interactor.getAllPressureUnits()).thenReturn(listOf(PressureUnit.HectoPascal))
        whenever(interactor.getTemperatureUnit()).thenReturn(TemperatureUnit.Celsius)
        whenever(interactor.getHumidityUnit()).thenReturn(HumidityUnit.Relative)
        whenever(interactor.getPressureUnit()).thenReturn(PressureUnit.HectoPascal)
        whenever(interactor.getBackgroundScanMode()).thenReturn(BackgroundScanModes.DISABLED)
        whenever(interactor.shouldShowCloudMode()).thenReturn(true)
        whenever(interactor.getDarkMode()).thenReturn(DarkModeState.SYSTEM_THEME)
        whenever(runtimeBehavior.isFeatureEnabled(any())).thenReturn(true)

        settingsListViewModel = AppSettingsListViewModel(
            interactor,
            preferences,
            runtimeBehavior,
        )
        appearanceViewModel = AppearanceSettingsViewModel(interactor)

        (RuntimeEnvironment.getApplication() as UiTestApplication).apply {
            alertNotificationsSettingsViewModel = AlertNotificationsSettingsViewModel(interactor)
            appSettingsListViewModel = settingsListViewModel
            appearanceSettingsViewModel = this@SettingsActivityComposeTest.appearanceViewModel
            widgetFontSettingsViewModel = WidgetFontSettingsViewModel(widgetFontInteractor)
            backgroundScanSettingsViewModel = BackgroundScanSettingsViewModel(
                interactor,
                mock<PowerManagerInterator>(),
            )
            chartSettingsViewModel = ChartSettingsViewModel(interactor)
            cloudSettingsViewModel = CloudSettingsViewModel(interactor)
            dataForwardingSettingsViewModel = DataForwardingSettingsViewModel(interactor)
            developerSettingsViewModel = DeveloperSettingsViewModel(
                preferences,
                mock<RuuviNetworkRepository>(),
                mock<NetworkTokenRepository>(),
                mock<RuntimeFeatureFlagProvider>(),
            )
            globalUnitsAndResolutionViewModel = GlobalUnitsAndResolutionViewModel(interactor)
        }
    }

    @After
    fun tearDown() {
        AppCompatDelegate.setDefaultNightMode(oldMode)
    }

    @Test
    fun `root renders edge to edge and appearance navigation updates title`() {
        withActivity { activity ->
            val rootTitle = activity.getString(R.string.menu_app_settings)
            val appearanceTitle = activity.getString(R.string.settings_appearance)

            compose.onNodeWithText(rootTitle).assertIsDisplayed()
            compose.onNode(
                hasText(appearanceTitle) and hasClickAction(),
            ).performClick()
            compose.waitForIdle()

            compose.onNodeWithText(activity.getString(R.string.app_theme)).assertIsDisplayed()
            compose.onNodeWithText(appearanceTitle).assertIsDisplayed()

            activity.onBackPressedDispatcher.onBackPressed()
            compose.waitForIdle()
            compose.onNodeWithText(rootTitle).assertIsDisplayed()

            val icons = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            assertTrue(icons.isAppearanceLightStatusBars)
            assertTrue(icons.isAppearanceLightNavigationBars)
            assertEquals(Color.TRANSPARENT, activity.window.statusBarColor)
            assertEquals(Color.TRANSPARENT, activity.window.navigationBarColor)
            assertFalse(activity.window.isNavigationBarContrastEnforced)
        }
    }

    @Test
    fun `all settings destinations update title and return to root`() {
        val destinations = listOf(
            R.string.settings_alert_notifications to 1,
            R.string.settings_background_scan to 4,
            R.string.settings_global_units to 5,
            R.string.settings_resolution to 6,
            R.string.ruuvi_cloud to 7,
            R.string.settings_chart to 8,
            R.string.settings_data_forwarding to 9,
            R.string.settings_developer to 10,
        )

        destinations.forEach { (titleRes, listIndex) ->
            withActivity { activity ->
                val rootTitle = activity.getString(R.string.menu_app_settings)
                val title = activity.getString(titleRes)
                try {
                    compose.onNode(hasScrollToIndexAction()).performScrollToIndex(listIndex)
                    compose.onNode(
                        hasText(title) and hasClickAction(),
                    ).performClick()
                    compose.waitForIdle()
                    compose.onNodeWithText(title).assertIsDisplayed()

                    activity.onBackPressedDispatcher.onBackPressed()
                    compose.waitForIdle()
                    compose.onNodeWithText(rootTitle).assertIsDisplayed()
                } catch (error: AssertionError) {
                    throw AssertionError("Failed to navigate to $title", error)
                }
            }
        }
    }

    @Test
    fun `each widget font can be changed separately and reset`() {
        withActivity { activity ->
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
            compose.onNode(
                hasText(WidgetFontStrings.TITLE) and hasClickAction(),
            ).performClick()
            compose.waitForIdle()

            val simple = WidgetFontStrings.SIMPLE_WIDGET
            val complex = WidgetFontStrings.COMPLEX_WIDGET
            val value = WidgetFontStrings.VALUE
            val unit = WidgetFontStrings.UNIT
            compose.onNodeWithContentDescription(
                WidgetFontStrings.increase(simple, value),
            ).performScrollTo().performClick()
            compose.onNodeWithContentDescription(
                WidgetFontStrings.decrease(complex, unit),
            ).performScrollTo().performClick()

            compose.onNodeWithText("+1").assertExists()
            compose.onNodeWithText("\u22121").assertExists()
            verify(widgetFontInteractor).setSimpleWidgetFontOffsets(WidgetFontOffsets(value = 1))
            verify(widgetFontInteractor).setComplexWidgetFontOffsets(WidgetFontOffsets(unit = -1))

            compose.onNodeWithText(WidgetFontStrings.RESET)
                .performScrollTo().performClick()
            verify(widgetFontInteractor).setSimpleWidgetFontOffsets(WidgetFontOffsets.DEFAULT)
            verify(widgetFontInteractor).setComplexWidgetFontOffsets(WidgetFontOffsets.DEFAULT)
        }
    }

    @Test
    fun `dark theme configures dark status bar icons`() {
        // Use a dark system configuration rather than forcing AppCompat's night mode. Forcing it
        // against the notnight test configuration makes AppCompat recreate the activity while
        // Robolectric is still setting it up, which fails intermittently.
        RuntimeEnvironment.setQualifiers("+night")
        withActivity { activity ->
            val icons = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            assertFalse(icons.isAppearanceLightStatusBars)
            assertFalse(icons.isAppearanceLightNavigationBars)
        }
    }

    @Test
    fun `back from settings root finishes activity`() {
        withActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.isFinishing)
        }
    }

    @Test
    fun `start launches settings activity`() {
        val hostController = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            SettingsActivity.start(hostController.get())

            assertEquals(
                SettingsActivity::class.java.name,
                shadowOf(hostController.get()).nextStartedActivity.component?.className,
            )
        } finally {
            hostController.pause().stop().destroy()
        }
    }

    private fun withActivity(assertions: (SettingsActivity) -> Unit) {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java)
            .setup()
            .visible()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            assertions(controller.get())
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
