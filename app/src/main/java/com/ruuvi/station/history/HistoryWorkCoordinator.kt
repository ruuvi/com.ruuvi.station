package com.ruuvi.station.history

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore

/** History requests share a budget; latest measurements and metadata never wait here. */
class HistoryWorkCoordinator {
    private val foreground = MutableStateFlow(0)
    private val lock = Any()
    private val backgroundSlots = Semaphore(3)

    suspend fun <T> foreground(block: suspend () -> T): T {
        synchronized(lock) { foreground.value++ }
        try { return block() }
        finally { synchronized(lock) { foreground.value-- } }
    }

    suspend fun <T> background(block: suspend () -> T): T {
        while (true) {
            foreground.first { it == 0 }
            backgroundSlots.acquire()
            if (synchronized(lock) { foreground.value == 0 }) break
            backgroundSlots.release()
        }
        // An already-started request may finish; subsequent pages yield to the graph.
        try { return block() } finally { backgroundSlots.release() }
    }

    companion object { val shared = HistoryWorkCoordinator() }
}
