package com.ruuvi.station.history

import android.os.SystemClock
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Server time per API origin. Wall-clock changes never move an established anchor. */
class HistoryClock(
    private val elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
    private val wallMillis: () -> Long = System::currentTimeMillis,
) {
    private data class Anchor(val serverMillis: Long, val elapsedMillis: Long)
    private val anchors = mutableMapOf<String, Anchor>()

    @Synchronized fun observe(endpoint: String, date: String?): Long? {
        if (date == null) return null
        val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT"); isLenient = false
        }
        val position = ParsePosition(0)
        val parsed = format.parse(date, position)?.time ?: return null
        if (position.index != date.length || parsed < 0 || parsed / 1000 > 253402300799L) return null
        // Date has whole-second precision. Anchoring at receipt deliberately ignores
        // transit time, keeping the estimate on the conservative side of server now.
        anchors[endpoint] = Anchor(parsed, elapsedMillis())
        return parsed
    }

    @Synchronized fun serverMillis(endpoint: String): Long? = anchors[endpoint]?.let {
        it.serverMillis + (elapsedMillis() - it.elapsedMillis).coerceAtLeast(0)
    }

    /** Offline previews can use the phone clock; network requests require an anchor. */
    fun nowMillis(endpoint: String): Long = serverMillis(endpoint) ?: wallMillis()

    /** Lets the app's ordinary requests to [endpoints] keep the anchor current, so expiry
     * does not wait for a history request. Other hosts never move it. */
    fun interceptor(vararg endpoints: String) = okhttp3.Interceptor { chain ->
        chain.proceed(chain.request()).also { response ->
            val origin = "${response.request.url.scheme}://${response.request.url.host}/"
            if (origin in endpoints) observe(origin, response.header("Date"))
        }
    }
}
