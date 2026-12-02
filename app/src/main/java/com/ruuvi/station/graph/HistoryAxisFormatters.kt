package com.ruuvi.station.graph

import android.content.Context
import androidx.core.os.ConfigurationCompat
import com.github.mikephil.charting.components.AxisBase
import com.github.mikephil.charting.formatter.IAxisValueFormatter
import com.ruuvi.station.util.extensions.localizedDate
import java.text.DateFormat
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Chart formatters are used on the UI thread. Reuse them instead of constructing one per tick. */
internal class HistoryNumberAxisFormatter : IAxisValueFormatter {
    private var locale = Locale.getDefault(Locale.Category.FORMAT)
    private var format = DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(locale))
    override fun getFormattedValue(value: Double, axis: AxisBase?): String {
        val current = Locale.getDefault(Locale.Category.FORMAT)
        if (current != locale) {
            locale = current
            format = DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(locale))
        }
        return format.format(value)
    }
}

/** Keep the original locale/date rules; the cache is bounded and includes the displayed format. */
internal class HistoryDateAxisFormatter(
    private val context: Context, private val from: Long, private val visibleRange: () -> Double
) : IAxisValueFormatter {
    private data class Environment(val locale: Locale, val formatLocale: Locale, val appLocale: Locale?, val zone: TimeZone)
    private data class Label(val timestamp: Long, val mode: Int)
    private var environment: Environment? = null
    private lateinit var month: DateFormat
    private lateinit var time: DateFormat
    private lateinit var midnight: Calendar
    private val labels = linkedMapOf<Label, String>()
    override fun getFormattedValue(value: Double, axis: AxisBase?): String {
        val current = Environment(Locale.getDefault(), Locale.getDefault(Locale.Category.FORMAT), ConfigurationCompat.getLocales(context.resources.configuration)[0], TimeZone.getDefault())
        if (environment != current) {
            environment = current
            month = SimpleDateFormat("MMM yyyy", current.locale).apply { timeZone = current.zone }
            time = DateFormat.getTimeInstance(DateFormat.SHORT).apply { timeZone = current.zone }
            midnight = Calendar.getInstance(current.zone, current.formatLocale)
            labels.clear()
        }
        val range = visibleRange()
        val mode = when { range >= 60L * 86400_000 -> 2; range >= 2L * 86400_000 -> 1; else -> 0 }
        val timestamp = value.toLong() + from
        // Axis fitting samples arbitrary positions on every frame. Formatting the
        // same calendar date repeatedly is expensive even when the tick grid is unchanged.
        val localTime = timestamp + current.zone.getOffset(timestamp)
        val day = Math.floorDiv(localTime, 86_400_000L)
        val atMidnight = Math.floorMod(localTime, 86_400_000L) == 0L
        val key = when {
            mode != 0 -> Label(day, mode)
            atMidnight -> Label(day, 3)
            else -> Label(Math.floorDiv(timestamp, 60_000L), 0)
        }
        return labels[key] ?: run {
            val date = Date(timestamp)
            val text = when (mode) {
                2 -> month.format(date)
                1 -> date.localizedDate(context, includeYear = range > 365L * 86400_000)
                else -> {
                    midnight.time = date
                    midnight.set(Calendar.HOUR_OF_DAY, 0); midnight.set(Calendar.MINUTE, 0)
                    midnight.set(Calendar.SECOND, 0); midnight.set(Calendar.MILLISECOND, 0)
                    if (midnight.timeInMillis == date.time) date.localizedDate(context, includeYear = false)
                    else time.format(date).replace(" ", "")
                }
            }
            if (labels.size >= 96) labels.remove(labels.keys.first())
            labels[key] = text
            text
        }
    }
}
