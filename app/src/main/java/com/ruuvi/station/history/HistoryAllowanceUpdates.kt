package com.ruuvi.station.history

/** Orders the two allowance writers by request start, never by response completion.
 * Markers live only while an older request can still answer; no sensor/account ledger remains. */
object HistoryAllowanceUpdates {
    private val lock = Any()
    private var next = 0L
    private val active = sortedSetOf<Long>()
    private val applied = mutableMapOf<String, Long>()

    fun begin(): Request = synchronized(lock) { Request(++next).also { active.add(next) } }
    fun <T> withLock(block: () -> T): T = synchronized(lock, block)

    class Request internal constructor(private val revision: Long) : AutoCloseable {
        fun <T> apply(sensor: String, write: (Boolean) -> T): T = synchronized(lock) {
            check(revision in active)
            val fresh = revision >= (applied[sensor] ?: 0)
            val result = write(fresh)
            if (fresh) applied[sensor] = revision
            result
        }
        override fun close(): Unit = synchronized(lock) {
            active.remove(revision)
            val oldest = active.firstOrNull()
            if (oldest == null) applied.clear() else applied.entries.removeAll { it.value < oldest }
            Unit
        }
    }
}
