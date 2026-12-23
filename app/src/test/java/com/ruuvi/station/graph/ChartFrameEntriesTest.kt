package com.ruuvi.station.graph

import com.github.mikephil.charting.data.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChartFrameEntriesTest {
    private fun xs(entries: List<Entry>) = entries.map { it.x }

    @Test
    fun `older entries before the fresh ones are kept`() {
        val older = listOf(Entry(0f, 1f), Entry(10f, 2f), Entry(20f, 3f))
        val fresh = mutableListOf(Entry(15f, 4f), Entry(25f, 5f))

        assertEquals(listOf(0f, 10f, 15f, 25f), xs(withOlderEntries(older, fresh)))
    }

    @Test
    fun `fresh entries replace older ones at the same time`() {
        val older = listOf(Entry(0f, 1f), Entry(10f, 2f))
        val fresh = mutableListOf(Entry(0f, 9f), Entry(10f, 9f))

        assertSame(fresh, withOlderEntries(older, fresh))
    }

    @Test
    fun `without older entries the fresh list is used as it is`() {
        val fresh = mutableListOf(Entry(5f, 1f))

        assertSame(fresh, withOlderEntries(null, fresh))
        assertSame(fresh, withOlderEntries(emptyList(), fresh))
    }

    @Test
    fun `older entries stay when all readings have left the period`() {
        val older = listOf(Entry(0f, 1f), Entry(10f, 2f))

        assertEquals(listOf(0f, 10f), xs(withOlderEntries(older, mutableListOf())))
    }
}
