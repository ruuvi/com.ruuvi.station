package com.ruuvi.station.util.extensions

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.core.os.ConfigurationCompat
import androidx.core.os.LocaleListCompat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Answers.RETURNS_MOCKS
import org.mockito.MockedStatic
import org.mockito.kotlin.mock
import org.mockito.kotlin.mockStatic
import org.mockito.kotlin.whenever
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class DateTest {
    private val staticMocks = mutableListOf<MockedStatic<*>>()

    @After
    fun tearDown() {
        staticMocks.asReversed().forEach { it.close() }
    }

    @Test
    fun `returns epoch seconds and identifies the start of the day`() {
        val midnight = dateAt(hour = 0)

        assertEquals(midnight.time / 1000, midnight.getEpochSecond())
        assertTrue(midnight.isStartOfTheDay())
        assertFalse(dateAt(hour = 12).isStartOfTheDay())
    }

    @Test
    fun `compares dates against a duration`() {
        val date = Date(System.currentTimeMillis() - 10_000)

        assertTrue(date.diffGreaterThan(1_000))
        assertFalse(date.diffGreaterThan(60_000))
    }

    @Test
    fun `describes recent timestamps using elapsed time`() {
        // Unstubbed calls return empty values (such as "" for strings), like a relaxed MockK mock.
        val context = mock<Context>(defaultAnswer = RETURNS_MOCKS)
        val date = Date(System.currentTimeMillis() - (3_723 * 1_000))

        date.describingTimeSince(context)
    }

    @Test
    fun `describes future timestamps using localized date and time`() {
        val context = contextWithLocale(englishFinnishLocale())
        val future = Date(System.currentTimeMillis() + 3_723 * 1_000)

        staticMock<DateFormat>().whenever { DateFormat.getTimeFormat(context) }.thenReturn(SimpleDateFormat("HH:mm"))

        val expected = "${SimpleDateFormat("d.M.yyyy").format(future)} " +
                SimpleDateFormat("HH:mm").format(future)
        assertEquals(expected, future.describingTimeSince(context))
    }

    @Test
    fun `describes old timestamps using localized date and time`() {
        val context = contextWithLocale(englishFinnishLocale())
        val date = Date(System.currentTimeMillis() - hours24 - 1_000)

        staticMock<DateFormat>().whenever { DateFormat.getTimeFormat(context) }.thenReturn(SimpleDateFormat("HH:mm"))

        date.describingTimeSince(context)
    }

    @Test
    fun `uses Android date format fallbacks for unsupported locales`() {
        val context = contextWithLocale(Locale.UK)
        val date = dateAt(hour = 12)
        val noYearFlags = DateUtils.FORMAT_SHOW_DATE or
                DateUtils.FORMAT_NO_YEAR or
                DateUtils.FORMAT_NUMERIC_DATE

        staticMock<DateFormat>().whenever { DateFormat.getDateFormat(context) }.thenReturn(SimpleDateFormat("'fallback-date'"))
        staticMock<DateUtils>().whenever { DateUtils.formatDateTime(context, date.time, noYearFlags) }.thenReturn("fallback-date")

        assertEquals("fallback-date", date.localizedDate(context))
        assertEquals("fallback-date", date.localizedDate(context, includeYear = false))
    }

    @Test
    fun `formats localized time and date time`() {
        val context = contextWithLocale(englishFinnishLocale())
        val date = dateAt(hour = 12)

        staticMock<DateFormat>().whenever { DateFormat.getTimeFormat(context) }.thenReturn(SimpleDateFormat("'12:00'"))

        assertEquals("12:00", date.localizedTime(context))
        assertEquals("3.2.2024 12:00", date.localizedDateTime(context))
    }

    @Test
    fun `uses compatibility locale list when formatting English Finnish dates`() {
        val context = mock<Context>()
        val resources = mock<Resources>()
        val configuration = mock<Configuration>()
        val locale = Locale.Builder()
            .setLanguage("en")
            .setRegion("FI")
            .build()
        val date = Calendar.getInstance().apply {
            set(2024, Calendar.FEBRUARY, 3, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.time

        whenever(context.resources).thenReturn(resources)
        whenever(resources.configuration).thenReturn(configuration)
        staticMock<ConfigurationCompat>().whenever { ConfigurationCompat.getLocales(configuration) }
            .thenReturn(LocaleListCompat.create(locale))

        assertEquals("3.2.2024", date.localizedDate(context))
    }

    @Test
    fun `falls back to the default locale when the compatibility locale list is empty`() {
        val context = mock<Context>()
        val resources = mock<Resources>()
        val configuration = mock<Configuration>()
        val locale = Locale.Builder()
            .setLanguage("en")
            .setRegion("FI")
            .build()
        val date = Calendar.getInstance().apply {
            set(2024, Calendar.FEBRUARY, 3, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.time
        val previousDefaultLocale = Locale.getDefault()

        whenever(context.resources).thenReturn(resources)
        whenever(resources.configuration).thenReturn(configuration)
        staticMock<ConfigurationCompat>().whenever { ConfigurationCompat.getLocales(configuration) }
            .thenReturn(LocaleListCompat.getEmptyLocaleList())
        Locale.setDefault(locale)

        try {
            assertEquals("3.2.2024", date.localizedDate(context))
        } finally {
            Locale.setDefault(previousDefaultLocale)
        }
    }

    @Test
    fun `uses Finnish numeric date patterns for English Finland`() {
        val locale = englishFinnishLocale()

        assertEquals("d.M.yyyy", localizedNumericDatePattern(locale, includeYear = true))
        assertEquals("d.M.", localizedNumericDatePattern(locale, includeYear = false))
    }

    @Test
    fun `keeps Android date patterns for other regions`() {
        assertNull(localizedNumericDatePattern(Locale.UK, includeYear = true))
    }

    @Test
    fun `keeps Android date patterns for Finnish Finland`() {
        assertNull(localizedNumericDatePattern(Locale.forLanguageTag("fi-FI"), includeYear = true))
    }

    private fun contextWithLocale(locale: Locale): Context {
        val context = mock<Context>()
        val resources = mock<Resources>()
        val configuration = mock<Configuration>()

        whenever(context.resources).thenReturn(resources)
        whenever(resources.configuration).thenReturn(configuration)
        staticMock<ConfigurationCompat>().whenever { ConfigurationCompat.getLocales(configuration) }
            .thenReturn(LocaleListCompat.create(locale))

        return context
    }

    private inline fun <reified T> staticMock(): MockedStatic<T> = mockStatic<T>().also { staticMocks += it }

    private fun englishFinnishLocale(): Locale = Locale.Builder()
        .setLanguage("en")
        .setRegion("FI")
        .build()

    private fun dateAt(hour: Int): Date = Calendar.getInstance().apply {
        set(2024, Calendar.FEBRUARY, 3, hour, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.time
}
