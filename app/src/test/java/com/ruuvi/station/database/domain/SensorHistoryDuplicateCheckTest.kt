package com.ruuvi.station.database.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorHistoryDuplicateCheckTest {
    private val stored = longArrayOf(10_000L, 20_000L, 30_000L)

    @Test
    fun `a point at a stored time is a duplicate`() {
        assertTrue(isNearAny(stored, 20_000L))
    }

    @Test
    fun `a point just after or before a stored point is a duplicate`() {
        assertTrue(isNearAny(stored, 21_499L))
        assertTrue(isNearAny(stored, 18_501L))
    }

    @Test
    fun `a point the full distance from every stored point is new`() {
        assertFalse(isNearAny(stored, 21_500L))
        assertFalse(isNearAny(stored, 25_000L))
        assertFalse(isNearAny(stored, 8_500L))
        assertFalse(isNearAny(stored, 31_500L))
    }

    @Test
    fun `nothing is a duplicate when nothing is stored`() {
        assertFalse(isNearAny(LongArray(0), 20_000L))
    }
}
