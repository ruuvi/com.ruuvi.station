package com.ruuvi.station.history

import java.io.IOException
import timber.log.Timber

/** Bounded classifications and durations only. Never logs URLs, sensors, values, tokens or exception messages. */
internal object HistoryDiagnostics {
    fun failure(stage: String, error: Exception) {
        val category = when (error) {
            is HistoryFailure.Http -> "http_${error.status}"
            is HistoryFailure.Access -> "access"
            is HistoryFailure.Invalid -> "invalid_data"
            is IOException -> "io"
            is IllegalArgumentException -> "validation"
            else -> "internal"
        }
        Timber.w("History failure stage=%s category=%s", stage, category)
    }
    inline fun <T> measure(stage: String, block: () -> T): T {
        val start = System.nanoTime()
        try { return block() }
        catch (error: Exception) {
            if (error !is kotlinx.coroutines.CancellationException) failure(stage, error)
            throw error
        } finally { Timber.d("History timing stage=%s elapsedMs=%d", stage, (System.nanoTime() - start) / 1_000_000) }
    }
}
