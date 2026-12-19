package com.ruuvi.station.app.preferences

import android.content.Context
import android.content.SharedPreferences
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.text.util.LocalePreferences
import androidx.lifecycle.Observer
import androidx.preference.PreferenceManager
import com.ruuvi.station.units.model.UnitType.TemperatureUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.mockito.Answers.CALLS_REAL_METHODS
import org.mockito.MockedStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.mockStatic
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class PreferencesTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val staticMocks = mutableListOf<MockedStatic<*>>()

    @After
    fun tearDown() {
        staticMocks.asReversed().forEach { it.close() }
    }

    @Test fun `graph defaults to ten days and preserves explicitly selected All`() {
        val saved = mock<SharedPreferences>()
        whenever(saved.getInt(any(), any())).thenAnswer { it.getArgument<Int>(1) }
        val preferences = preferencesUsing(saved)
        assertEquals(240, preferences.graphViewPeriodHours)
        whenever(saved.getInt(eq("pref_graph_view_period_hours"), any())).thenReturn(0)
        assertEquals(0, preferences.graphViewPeriodHours)
    }

    @Test
    fun `uses the OS Fahrenheit preference as the default temperature unit`() {
        assertEquals(
            TemperatureUnit.Fahrenheit.unitCode,
            Preferences.defaultTemperatureUnitCode(
                LocalePreferences.TemperatureUnit.FAHRENHEIT
            )
        )
    }

    @Test
    fun `uses the OS Celsius preference as the default temperature unit`() {
        assertEquals(
            TemperatureUnit.Celsius.unitCode,
            Preferences.defaultTemperatureUnitCode(
                LocalePreferences.TemperatureUnit.CELSIUS
            )
        )
    }

    @Test
    fun `uses the OS Kelvin preference as the default temperature unit`() {
        assertEquals(
            TemperatureUnit.Kelvin.unitCode,
            Preferences.defaultTemperatureUnitCode(
                LocalePreferences.TemperatureUnit.KELVIN
            )
        )
    }

    @Test
    fun `refreshes the OS temperature default when LiveData becomes active again`() {
        var osDefault = TemperatureUnit.Celsius.unitCode
        val preferences = mock<SharedPreferences>()
        whenever(preferences.getString(eq("temperature"), any())) doAnswer { invocation -> invocation.getArgument<String>(1) }
        val liveData = SharedPreferenceStringLiveData(
            preferences,
            "temperature",
            osDefault
        ) { osDefault }
        val values = mutableListOf<String>()
        val observer = Observer<String> { values.add(it) }

        liveData.observeForever(observer)
        liveData.removeObserver(observer)
        osDefault = TemperatureUnit.Fahrenheit.unitCode
        liveData.observeForever(observer)

        assertEquals(
            listOf(TemperatureUnit.Celsius.unitCode, TemperatureUnit.Fahrenheit.unitCode),
            values
        )
        liveData.removeObserver(observer)
    }

    @Test
    fun `uses the OS temperature default when no app unit is saved`() {
        val sharedPreferences = mock<SharedPreferences>()
        whenever(sharedPreferences.getString(eq("pref_temperature_unit"), anyOrNull())) doAnswer { invocation ->
            invocation.getArgument<String>(1)
        }
        val preferences = preferencesUsing(sharedPreferences)
        val values = mutableListOf<String>()
        val observer = Observer<String> { values.add(it) }
        val liveData = preferences.getTemperatureUnitCodeLiveData()

        liveData.observeForever(observer)

        assertEquals(listOf(Preferences.defaultTemperatureUnitCode()), values)
        liveData.removeObserver(observer)
    }

    @Test
    fun `uses the saved temperature unit instead of the OS default`() {
        val sharedPreferences = mock<SharedPreferences>()
        whenever(sharedPreferences.getString(eq("pref_temperature_unit"), anyOrNull()))
            .thenReturn(TemperatureUnit.Kelvin.unitCode)
        val preferences = preferencesUsing(sharedPreferences)
        val values = mutableListOf<String>()
        val observer = Observer<String> { values.add(it) }
        val liveData = preferences.getTemperatureUnitCodeLiveData()

        liveData.observeForever(observer)

        assertEquals(listOf(TemperatureUnit.Kelvin.unitCode), values)
        liveData.removeObserver(observer)
    }

    @Test
    fun `stores marketing consent prompt history separately for each account`() {
        val sharedPreferences = inMemoryPreferences()
        val preferences = preferencesUsing(sharedPreferences)

        preferences.setMarketingConsentPromptLastShown("first@example.com", 1_000L)
        preferences.setMarketingConsentPromptLastShown("second@example.com", 2_000L)

        assertEquals(1_000L, preferences.getMarketingConsentPromptLastShown("first@example.com"))
        assertEquals(2_000L, preferences.getMarketingConsentPromptLastShown("second@example.com"))
    }

    @Test
    fun `migrates the legacy marketing consent prompt history to the active account`() {
        val sharedPreferences = inMemoryPreferences(
            mapOf("pref_marketing_consent_prompt_last_shown" to 1_000L)
        )
        val preferences = preferencesUsing(sharedPreferences)

        assertEquals(1_000L, preferences.getMarketingConsentPromptLastShown("first@example.com"))
        assertEquals(0L, preferences.getMarketingConsentPromptLastShown("second@example.com"))
    }

    @Test
    fun `dashboard card timeout defaults to sixty minutes`() {
        val sharedPreferences = mock<SharedPreferences>()
        whenever(sharedPreferences.getLong(eq("pref_dashboard_card_timeout_seconds"), any())) doAnswer { invocation ->
            invocation.getArgument<Long>(1)
        }

        assertEquals(3_600L, preferencesUsing(sharedPreferences).dashboardCardTimeoutSeconds)
    }

    @Test
    fun `dashboard card timeout reads the saved long value`() {
        val sharedPreferences = mock<SharedPreferences>()
        whenever(sharedPreferences.getLong(eq("pref_dashboard_card_timeout_seconds"), any())).thenReturn(Long.MAX_VALUE)

        assertEquals(Long.MAX_VALUE, preferencesUsing(sharedPreferences).dashboardCardTimeoutSeconds)
    }

    @Test
    fun `dashboard card timeout persists the minimum and large custom values`() {
        val sharedPreferences = mock<SharedPreferences>()
        val editor = mock<SharedPreferences.Editor>()
        whenever(sharedPreferences.edit()).thenReturn(editor)
        val preferences = preferencesUsing(sharedPreferences)

        for (seconds in listOf(1L, 137L, Long.MAX_VALUE)) {
            preferences.dashboardCardTimeoutSeconds = seconds

            verify(editor).putLong("pref_dashboard_card_timeout_seconds", seconds)
        }
        verify(editor, times(3)).apply()
    }

    @Test
    fun `dashboard card timeout refuses values below one second`() {
        val sharedPreferences = mock<SharedPreferences>()
        val preferences = preferencesUsing(sharedPreferences)

        for (seconds in listOf(0L, -1L)) {
            assertThrows(IllegalArgumentException::class.java) {
                preferences.dashboardCardTimeoutSeconds = seconds
            }
        }
        verify(sharedPreferences, never()).edit()
    }

    @Test
    fun `looks up the OS temperature default once per locale`() {
        var lookups = 0
        val lookup = { lookups++; TemperatureUnit.Fahrenheit.unitCode }
        val locale = java.util.Locale.forLanguageTag("en-US-u-mu-fahrenhe")

        repeat(1_000) {
            assertEquals(
                TemperatureUnit.Fahrenheit.unitCode,
                Preferences.localeDefaultTemperatureUnitCode(locale, lookup),
            )
        }
        assertEquals(1, lookups)

        // A different locale (or OS temperature preference) is looked up again.
        val celsius = Preferences.localeDefaultTemperatureUnitCode(java.util.Locale.forLanguageTag("fi-FI")) {
            lookups++
            TemperatureUnit.Celsius.unitCode
        }
        assertEquals(TemperatureUnit.Celsius.unitCode, celsius)
        assertEquals(2, lookups)
    }

    @Test
    fun `a saved temperature unit is read without looking up the OS default`() {
        val sharedPreferences = mock<SharedPreferences>()
        whenever(sharedPreferences.getString(eq("pref_temperature_unit"), anyOrNull())).thenReturn(TemperatureUnit.Kelvin.unitCode)
        // Unstubbed calls run the real code, as with MockK's mockkStatic.
        val localePreferences = mockStatic<LocalePreferences>(CALLS_REAL_METHODS).also { staticMocks += it }
        val preferences = preferencesUsing(sharedPreferences)

        assertEquals(TemperatureUnit.Kelvin, preferences.temperatureUnit)
        verify(sharedPreferences).getString("pref_temperature_unit", null)
        localePreferences.verify({ LocalePreferences.getTemperatureUnit() }, never())
    }

    private fun preferencesUsing(sharedPreferences: SharedPreferences): Preferences {
        val context = mock<Context>()
        staticMock<PreferenceManager>()
            .whenever { PreferenceManager.getDefaultSharedPreferences(context) }
            .thenReturn(sharedPreferences)
        return Preferences(context)
    }

    private inline fun <reified T> staticMock(): MockedStatic<T> = mockStatic<T>().also { staticMocks += it }

    private fun inMemoryPreferences(
        initialValues: Map<String, Long> = emptyMap()
    ): SharedPreferences {
        val values = initialValues.toMutableMap<String, Long>()
        val editor = mock<SharedPreferences.Editor>()
        val preferences = mock<SharedPreferences>()

        whenever(preferences.contains(any())) doAnswer { invocation -> values.containsKey(invocation.getArgument(0)) }
        whenever(preferences.getLong(any(), any())) doAnswer { invocation ->
            values[invocation.getArgument(0)] ?: invocation.getArgument(1)
        }
        whenever(preferences.edit()).thenReturn(editor)
        whenever(editor.putLong(any(), any())) doAnswer { invocation ->
            values[invocation.getArgument(0)] = invocation.getArgument(1)
            editor
        }
        whenever(editor.remove(any())) doAnswer { invocation ->
            values.remove(invocation.getArgument(0))
            editor
        }
        return preferences
    }
}
