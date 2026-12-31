package com.ruuvi.station.dashboard.ui

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Geometry (mdpi, 1dp == 1px): each column is 100px wide, every item is 50px tall,
 * the grid viewport is 200px tall. In a single column item N spans y = N*50 .. N*50+50.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "mdpi")
class ItemStaggeredGridDragAndDropStateTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val items = mutableStateListOf<Int>()
    // The list moves are applied to; the grid shows [items], which follows it right away unless
    // the test defers that, like a screen whose list arrives frames after a move.
    private val sourceItems = mutableListOf<Int>()
    private var deferListUpdate = false
    private val moves = mutableListOf<Pair<Int, Int>>()
    private var doneCount = 0
    private lateinit var state: ItemStaggeredGridDragAndDropState
    private lateinit var gridState: LazyStaggeredGridState
    private lateinit var compositionScope: CoroutineScope

    /** [itemHeight] is per item (not per slot), so a card keeps its height when it is moved. */
    private fun setContent(
        columns: Int = 1,
        count: Int = 10,
        includeBottomInset: Boolean = false,
        itemHeight: (item: Int) -> Int = { 50 },
    ) {
        items.addAll(0 until count)
        sourceItems.addAll(0 until count)
        compose.setContent {
            gridState = rememberLazyStaggeredGridState()
            val scope = rememberCoroutineScope()
            compositionScope = scope
            val overscrollJob = remember { mutableStateOf<Job?>(null) }
            state = rememberDragDropStaggeredGridState(
                lazyListState = gridState,
                onMove = { from, to ->
                    moves += from to to
                    val tmp = sourceItems[from]
                    sourceItems[from] = sourceItems[to]
                    sourceItems[to] = tmp
                    if (!deferListUpdate) publishList()
                },
                onDoneDragging = { doneCount++ }
            )
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Fixed(columns),
                state = gridState,
                modifier = Modifier
                    .size(width = (100 * columns).dp, height = 200.dp)
                    .testTag(GRID)
                    .dragGestureHandler(scope, state, overscrollJob)
            ) {
                val order: List<Any> = items.toList()
                itemsIndexed(items, key = { index, item -> state.itemKey(index, item) }) { _, item ->
                    Box(
                        Modifier
                            .dragAndDropPlacement(state = state, key = item, order = order)
                            .testTag(itemTag(item))
                            .fillMaxWidth()
                            .height(itemHeight(item).dp)
                    )
                }
                if (includeBottomInset) {
                    item(key = DASHBOARD_BOTTOM_INSET_KEY) {
                        Box(Modifier.fillMaxWidth().height(50.dp))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Hands the grid the list the moves produced. */
    private fun publishList() {
        sourceItems.forEachIndexed { index, item -> if (items[index] != item) items[index] = item }
    }

    private fun onState(block: ItemStaggeredGridDragAndDropState.() -> Unit) {
        compose.runOnIdle { state.block() }
        compose.waitForIdle()
    }

    private fun scrollTo(index: Int, offset: Int = 0) {
        compose.runOnIdle { runBlocking { gridState.scrollToItem(index, offset) } }
        compose.waitForIdle()
    }

    // region drag start

    @Test
    fun `drag start on an item selects it`() {
        setContent()
        onState { onDragStart(Offset(50f, 75f)) }

        assertTrue(state.isDragInProgress)
        assertEquals(1, state.getCurrentIndexOfDraggedListItem())
        assertEquals(IntOffset.Zero, state.elementDisplacement)
    }

    @Test
    fun `drag start outside items selects nothing and later drags are ignored`() {
        setContent(count = 2)
        onState { onDragStart(Offset(50f, 150f)) }

        assertFalse(state.isDragInProgress)
        assertEquals(-1, state.getCurrentIndexOfDraggedListItem())
        assertNull(state.elementDisplacement)

        onState { onDrag(Offset(0f, -100f)) }
        assertTrue(moves.isEmpty())
    }

    @Test
    fun `drag without drag start does nothing`() {
        setContent()
        onState { onDrag(Offset(0f, 100f)) }

        assertTrue(moves.isEmpty())
        assertFalse(state.isDragInProgress)
    }

    @Test
    fun `bottom inset cannot start a drag or receive a dropped card`() {
        setContent(count = 1, includeBottomInset = true)
        onState { onDragStart(Offset(50f, 75f)) }
        assertFalse(state.isDragInProgress)

        onState { onDragStart(Offset(50f, 25f)) }
        onState { onDrag(Offset(0f, 60f)) }
        assertTrue(state.isDragInProgress)
        assertTrue(moves.isEmpty())
    }

    // endregion

    // region moving

    @Test
    fun `the dragged card can reorder after its slot scrolls out of view`() {
        setContent(count = 20)
        onState { onDragStart(Offset(50f, 25f)) }
        scrollTo(index = 6)

        onState { onDrag(Offset(0f, 10f)) }

        // Moved one neighbour at a time, so the cards in between shift up by one.
        assertEquals((0 until 6).map { it to it + 1 }, moves)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 0, 7), items.take(8))
    }

    @Test
    fun `a card dragged far from its scrolled-out slot keeps the other cards in order`() {
        setContent(columns = 2, count = 30)
        onState { onDragStart(Offset(50f, 25f)) }
        scrollTo(index = 16)
        // The card the finger (50, 35) will be over after the drag below.
        val target = compose.runOnIdle {
            gridState.layoutInfo.visibleItemsInfo.first {
                50 in it.offset.x until it.offset.x + it.size.width &&
                    35 in it.offset.y until it.offset.y + it.size.height
            }.index
        }
        assertTrue("target $target is far from the dragged card's slot", target > 10)

        onState { onDrag(Offset(0f, 10f)) }

        // Only the dragged card moved: no card from the target's slot was sent to the top.
        val expected = (1..target) + 0 + ((target + 1) until 30)
        assertEquals(expected, items.toList())
        assertEquals(target, state.getCurrentIndexOfDraggedListItem())
    }

    @Test
    fun `small drag only displaces the item`() {
        setContent()
        onState { onDragStart(Offset(50f, 25f)) }
        onState { onDrag(Offset(0f, 20f)) }

        assertTrue(moves.isEmpty())
        assertEquals(IntOffset(0, 20), state.elementDisplacement)
    }

    @Test
    fun `dragging the top item down keeps the grid scrolled to the top`() {
        setContent()
        onState { onDragStart(Offset(50f, 25f)) }
        onState { onDrag(Offset(0f, 60f)) }

        assertEquals(listOf(0 to 1), moves)
        assertEquals(listOf(1, 0), items.take(2))
        assertEquals(1, state.getCurrentIndexOfDraggedListItem())
        // Regression for #1756: the grid must not follow the dragged item's key.
        assertEquals(0, gridState.firstVisibleItemIndex)
        assertEquals(0, gridState.firstVisibleItemScrollOffset)
        // Dragged item now sits at y=50, finger moved 60 -> 10px displacement.
        assertEquals(IntOffset(0, 10), state.elementDisplacement)
    }

    @Test
    fun `dragging the first visible item down keeps a scrolled position`() {
        setContent()
        scrollTo(index = 2, offset = 10)
        // Item 2 now spans y = -10 .. 40, item 3 spans 40 .. 90.
        onState { onDragStart(Offset(50f, 20f)) }
        onState { onDrag(Offset(0f, 60f)) }

        assertEquals(listOf(2 to 3), moves)
        assertEquals(2, gridState.firstVisibleItemIndex)
        assertEquals(10, gridState.firstVisibleItemScrollOffset)
    }

    @Test
    fun `dragging an item up onto the first visible item keeps the scroll position`() {
        setContent()
        onState { onDragStart(Offset(50f, 75f)) }
        onState { onDrag(Offset(0f, -60f)) }

        assertEquals(listOf(1 to 0), moves)
        assertEquals(listOf(1, 0), items.take(2))
        assertEquals(0, gridState.firstVisibleItemIndex)
        assertEquals(0, gridState.firstVisibleItemScrollOffset)
    }

    @Test
    fun `dragging a middle item moves it without touching the scroll position`() {
        setContent()
        onState { onDragStart(Offset(50f, 75f)) }
        onState { onDrag(Offset(0f, 60f)) }

        assertEquals(listOf(1 to 2), moves)
        assertEquals(listOf(0, 2, 1), items.take(3))
        assertEquals(0, gridState.firstVisibleItemIndex)
    }

    @Test
    fun `consecutive drags move the item step by step`() {
        setContent()
        onState { onDragStart(Offset(50f, 25f)) }
        onState { onDrag(Offset(0f, 60f)) }
        onState { onDrag(Offset(0f, 50f)) }

        assertEquals(listOf(0 to 1, 1 to 2), moves)
        assertEquals(listOf(1, 2, 0), items.take(3))
        assertEquals(0, gridState.firstVisibleItemIndex)
    }

    @Test
    fun `dragging the first visible card in a scrolled uneven grid keeps the other column in place`() {
        // Regression for #1756: restoring a single index and offset reset the other column's
        // offset, so its top card jumped (e.g. from y = -15 to y = -45) when the first visible
        // card was dragged.
        // Uneven cards; the two that swap (3 and 6, both in the left column) are the same height so
        // the swap itself does not reflow any other card.
        val heights = listOf(70, 40, 55, 80, 45, 90, 80, 50, 75, 65, 85, 40, 70, 55, 60, 80)
        setContent(columns = 2, count = heights.size, itemHeight = { heights[it] })
        compose.runOnIdle { runBlocking { gridState.scrollBy(135f) } }
        compose.waitForIdle()

        val before = compose.runOnIdle { gridState.layoutInfo.visibleItemsInfo.toList() }
        val first = before.minBy { it.index }
        val otherColumnTop = before.filter { it.offset.x != first.offset.x }.minBy { it.offset.y }
        // The columns are scrolled by different amounts, which is what made the bug visible.
        assertTrue(first.offset.y != otherColumnTop.offset.y)
        val target = before.filter { it.offset.x == first.offset.x && it.index > first.index }.minBy { it.index }
        assertEquals(first.size.height, target.size.height)

        // Grab the card just above its bottom edge and drag until that edge passes the target's
        // bottom; the finger then rests inside the target.
        val start = Offset(first.offset.x + 10f, (first.offset.y + first.size.height - 2).toFloat())
        val distance = (target.offset.y + target.size.height - first.offset.y - first.size.height + 1).toFloat()
        onState { onDragStart(start) }
        onState { onDrag(Offset(0f, distance)) }

        assertEquals(listOf(first.index to target.index), moves)
        val after = compose.runOnIdle { gridState.layoutInfo.visibleItemsInfo.toList() }
        // Cards are matched by index: a swap leaves every other card's index unchanged.
        val otherColumnTopAfter = after.firstOrNull { it.index == otherColumnTop.index }
        assertEquals(otherColumnTop.offset, otherColumnTopAfter?.offset)
        // No card other than the two that swapped moves, in either column.
        val movedIndices = setOf(first.index, target.index)
        before.filter { it.index !in movedIndices }.forEach { card ->
            assertEquals("card ${card.index}", card.offset, after.firstOrNull { it.index == card.index }?.offset)
        }

        // Dropping the card brings back the real keys; the grid still does not move.
        onState { onDragInterrupted(false) }
        val dropped = compose.runOnIdle { gridState.layoutInfo.visibleItemsInfo.toList() }
        after.forEach { card ->
            assertEquals("card ${card.index} after drop", card.offset, dropped.firstOrNull { it.index == card.index }?.offset)
        }
        assertEquals(1, doneCount)
    }

    /**
     * Drags the first visible card onto its neighbour in the same column (down onto the next one,
     * or the next one up onto it) and returns where the other column's top card was before and
     * after, or null when this scroll position has no such pair.
     */
    private fun otherColumnTopAroundFirstCardDrag(scroll: Int, down: Boolean): Pair<IntOffset, IntOffset?>? {
        scrollTo(index = 0)
        compose.runOnIdle { runBlocking { gridState.scrollBy(scroll.toFloat()) } }
        compose.waitForIdle()
        moves.clear()

        val before = compose.runOnIdle { gridState.layoutInfo.visibleItemsInfo.toList() }
        val first = before.minByOrNull { it.index } ?: return null
        val otherColumn = before.filter { it.offset.x != first.offset.x }
        val otherColumnTop = otherColumn.minByOrNull { it.offset.y } ?: return null
        val next = before.filter { it.offset.x == first.offset.x && it.index > first.index }
            .minByOrNull { it.index } ?: return null
        // Only the case from the bug report: the columns are scrolled by different amounts.
        if (first.offset.y == otherColumnTop.offset.y) return null

        val (dragged, target) = if (down) first to next else next to first
        val start: Offset
        val distance: Float
        if (down) {
            // Grab just above the bottom edge; drag until it passes the target's bottom edge.
            start = Offset(dragged.offset.x + 10f, (dragged.offset.y + dragged.size.height - 2).toFloat())
            distance = (target.offset.y + target.size.height - dragged.offset.y - dragged.size.height + 1).toFloat()
        } else {
            // Grab just below the top edge; drag until it passes the target's top edge.
            start = Offset(dragged.offset.x + 10f, (dragged.offset.y + 2).toFloat())
            distance = (target.offset.y - dragged.offset.y - 1).toFloat()
        }
        // The grab point must be on screen for a real finger.
        if (start.y < 0) return null
        onState { onDragStart(start) }
        onState { onDrag(Offset(0f, distance)) }
        if (moves.isEmpty() && swapChangesColumn(dragged.index, target.index)) {
            // Skipped on purpose: the dragged card's slot would land in the other column.
            onState { onDragInterrupted(true) }
            return null
        }
        assertEquals("scroll $scroll", listOf(dragged.index to target.index), moves)

        val after = compose.runOnIdle { gridState.layoutInfo.visibleItemsInfo.toList() }
        onState { onDragInterrupted(true) }
        // Put the cards back for the next scroll position.
        compose.runOnIdle { sourceItems.sort(); items.sort() }
        compose.waitForIdle()
        return otherColumnTop.offset to after.firstOrNull { it.index == otherColumnTop.index }?.offset
    }

    @Test
    fun `dragging the first visible card never moves the other column at any scroll position`() {
        // Uneven cards, including swaps of cards with different heights, and scroll positions where
        // the first visible card is in either column.
        setContent(columns = 2, count = sweepHeights.size, itemHeight = { sweepHeights[it] })

        var checked = 0
        for (scroll in 15..400 step 15) {
            for (down in listOf(true, false)) {
                val (before, after) = otherColumnTopAroundFirstCardDrag(scroll, down) ?: continue
                assertEquals("scroll $scroll, ${if (down) "down" else "up"}", before, after)
                checked++
            }
        }
        assertTrue("expected many reproduced cases, got $checked", checked >= 20)
    }

    @Test
    fun `dragging into a neighbour column moves the item`() {
        setContent(columns = 2)
        // Item 0 at x 0..100, item 1 at x 100..200, both on the first row.
        onState { onDragStart(Offset(50f, 25f)) }
        onState { onDrag(Offset(90f, -1f)) }

        assertEquals(listOf(0 to 1), moves)
    }

    @Test
    fun `a swap that would put the dragged card in the other column is skipped`() {
        // Card 0 fills the left column to 160, short card 1 and card 2 sit in the right column.
        // Swapping 1 and 2 would leave both columns 160 tall, so card 1's slot would go to the
        // left column, away from the finger in the right one.
        val heights = listOf(160, 85, 160, 170, 160, 150)
        setContent(columns = 2, count = heights.size, itemHeight = { heights[it] })
        compose.runOnIdle {
            val info = gridState.layoutInfo.visibleItemsInfo.associateBy { it.index }
            assertEquals(1, info.getValue(1).lane)
            assertEquals(1, info.getValue(2).lane)
        }

        onState { onDragStart(Offset(150f, 40f)) }
        onState { onDrag(Offset(0f, 165f)) }

        assertTrue(moves.isEmpty())
        assertEquals(1, state.getCurrentIndexOfDraggedListItem())
    }

    @Test
    fun `barely entering a neighbour column does not move the item`() {
        setContent(columns = 2)
        onState { onDragStart(Offset(50f, 25f)) }
        onState { onDrag(Offset(50f, -1f)) }

        assertTrue(moves.isEmpty())
    }

    // endregion

    // region drag end

    @Test
    fun `finishing a drag resets state and reports done`() {
        setContent()
        onState { onDragStart(Offset(50f, 25f)) }
        onState { onDrag(Offset(0f, 60f)) }
        onState { onDragInterrupted(canceled = false) }

        assertEquals(1, doneCount)
        assertFalse(state.isDragInProgress)
        assertEquals(-1, state.getCurrentIndexOfDraggedListItem())
        assertNull(state.elementDisplacement)
        assertEquals(0f, state.checkForOverScroll())
    }

    @Test
    fun `cancelling a drag resets state without reporting done`() {
        setContent()
        onState { onDragStart(Offset(50f, 25f)) }
        onState { onDragInterrupted(canceled = true) }

        assertEquals(0, doneCount)
        assertFalse(state.isDragInProgress)
        assertEquals(-1, state.getCurrentIndexOfDraggedListItem())
    }

    // endregion

    // region overscroll

    @Test
    fun `no overscroll without a dragged item`() {
        setContent()
        assertEquals(0f, state.checkForOverScroll())
    }

    @Test
    fun `a tall card does not trigger overscroll with the finger in the middle`() {
        setContent(itemHeight = { 300 })
        onState { onDragStart(Offset(50f, 100f)) }
        assertEquals(0f, state.checkForOverScroll())
    }

    @Test
    fun `no overscroll while the item stays inside the viewport`() {
        setContent()
        onState { onDragStart(Offset(50f, 25f)) }
        onState { onDrag(Offset(0f, 20f)) }
        assertEquals(0f, state.checkForOverScroll())
    }

    @Test
    fun `dragging past the bottom edge asks to scroll down`() {
        setContent()
        onState { onDragStart(Offset(50f, 25f)) }
        onState { onDrag(Offset(0f, 180f)) }
        assertEquals(1f, state.checkForOverScroll())
    }

    @Test
    fun `dragging past the top edge asks to scroll up`() {
        setContent()
        scrollTo(index = 4)
        // Starts below the 36px top edge zone, so the zone keeps its full size.
        onState { onDragStart(Offset(50f, 50f)) }
        onState { onDrag(Offset(0f, -32f)) }
        assertEquals(-0.5f, state.checkForOverScroll())
        onState { onDrag(Offset(0f, -30f)) }
        assertEquals(-1f, state.checkForOverScroll())
    }

    @Test
    fun `a card picked up in the bottom edge zone does not scroll while dragged up`() {
        setContent(count = 30)
        onState { onDragStart(Offset(50f, 180f)) }
        onState { onDrag(Offset(0f, -5f)) }
        // Still inside the bottom zone, but moving away from the edge.
        assertEquals(0f, state.checkForOverScroll())
        onState { onDrag(Offset(0f, -20f)) }
        assertEquals(0f, state.checkForOverScroll())
    }

    @Test
    fun `a card picked up in the bottom edge zone scrolls once dragged toward the edge`() {
        setContent(count = 30)
        onState { onDragStart(Offset(50f, 180f)) }
        assertEquals(0f, state.checkForOverScroll())
        // The zone now runs from the start point (180) to the edge (200).
        onState { onDrag(Offset(0f, 10f)) }
        assertEquals(0.5f, state.checkForOverScroll())
        onState { onDrag(Offset(0f, 30f)) }
        assertEquals(1f, state.checkForOverScroll())
    }

    @Test
    fun `a card picked up in the top edge zone scrolls only once dragged toward the edge`() {
        setContent()
        scrollTo(index = 4)
        onState { onDragStart(Offset(50f, 20f)) }
        onState { onDrag(Offset(0f, 10f)) }
        assertEquals(0f, state.checkForOverScroll())
        // Back past the start point toward the top: the zone runs from 20 to 0.
        onState { onDrag(Offset(0f, -15f)) }
        assertEquals(-0.25f, state.checkForOverScroll())
    }

    // endregion

    // region gestures

    @Test
    fun `long press and drag reorders items and reports done`() {
        setContent()
        compose.onNodeWithTag(GRID).performTouchInput {
            down(Offset(50f, 25f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(6) { moveBy(Offset(0f, 10f)) }
            up()
        }
        compose.waitForIdle()

        assertEquals(listOf(0 to 1), moves)
        assertEquals(listOf(1, 0), items.take(2))
        assertEquals(1, doneCount)
        assertFalse(state.isDragInProgress)
        assertEquals(0, gridState.firstVisibleItemIndex)
    }

    @Test
    fun `dragging to the bottom edge auto scrolls the grid`() {
        setContent(count = 30)
        compose.onNodeWithTag(GRID).performTouchInput {
            down(Offset(50f, 125f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(20) { moveBy(Offset(0f, 10f)) }
            up()
        }
        compose.waitForIdle()

        assertTrue(moves.isNotEmpty())
        assertTrue(gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0)
        assertEquals(1, doneCount)
    }

    @Test
    fun `dragging a bottom row card up does not auto scroll the grid`() {
        setContent(count = 30)
        compose.onNodeWithTag(GRID).performTouchInput {
            down(Offset(50f, 185f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(4) { moveBy(Offset(0f, -10f)) }
            advanceEventTime(500)
            up()
        }
        compose.waitForIdle()

        assertEquals(0, gridState.firstVisibleItemIndex)
        assertEquals(0, gridState.firstVisibleItemScrollOffset)
    }

    @Test
    fun `a long first move after the long press drags the card instead of scrolling`() {
        setContent()
        compose.onNodeWithTag(GRID).performTouchInput {
            down(Offset(50f, 25f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(Offset(0f, 60f))
        }
        compose.waitForIdle()
        assertTrue(state.isDragInProgress)
        assertFalse(gridState.isScrollInProgress)

        compose.onNodeWithTag(GRID).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf(0 to 1), moves)
        assertEquals(1, doneCount)
    }

    @Test
    fun `a long first move up after the long press does not scroll the grid`() {
        setContent(count = 30)
        compose.onNodeWithTag(GRID).performTouchInput {
            down(Offset(50f, 125f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(Offset(0f, -60f))
        }
        compose.waitForIdle()
        assertTrue(state.isDragInProgress)
        assertEquals(0, gridState.firstVisibleItemScrollOffset)

        compose.onNodeWithTag(GRID).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf(2 to 1), moves)
    }

    @Test
    fun `a move past the long press time starts the drag when the timeout fires late`() {
        setContent()
        dispatchWhileTimersAreStalled(heldFor = 600)
        assertTrue(state.isDragInProgress)
        assertFalse(gridState.isScrollInProgress)
    }

    @Test
    fun `a move before the long press time still scrolls`() {
        setContent(count = 30)
        dispatchWhileTimersAreStalled(heldFor = 50)
        assertFalse(state.isDragInProgress)
        assertTrue(gridState.isScrollInProgress)
    }

    @Test
    fun `a batched move that crossed touch slop before timeout still scrolls`() {
        setContent(count = 30)
        dispatchWhileTimersAreStalled(heldFor = 600, sampleY = 80f)
        assertFalse(state.isDragInProgress)
        assertTrue(gridState.isScrollInProgress)
    }

    @Test
    fun `minor jitter before a delayed move keeps the long press`() {
        setContent()
        dispatchWhileTimersAreStalled(heldFor = 600, sampleY = 124f)
        assertTrue(state.isDragInProgress)
        assertFalse(gridState.isScrollInProgress)
    }

    @Test
    fun `releasing early or leaving the grid before timeout does not reorder cards`() {
        setContent()
        compose.onNodeWithTag(GRID).performTouchInput {
            down(Offset(50f, 25f))
            up()
            down(Offset(50f, 25f))
            moveBy(Offset(-200f, 0f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            up()
        }
        compose.waitForIdle()
        assertFalse(state.isDragInProgress)
        assertTrue(moves.isEmpty())
        assertEquals(0, doneCount)
    }

    /** Dispatch the move and its optional historical sample before the timer can run. */
    private fun dispatchWhileTimersAreStalled(heldFor: Long, sampleY: Float? = null) {
        compose.mainClock.autoAdvance = false
        val bounds = compose.onNodeWithTag(GRID).fetchSemanticsNode().positionInWindow
        compose.runOnUiThread {
            val view = compose.activity.window.decorView
            val downTime = SystemClock.uptimeMillis()
            fun send(action: Int, time: Long, y: Float) {
                val x = bounds.x + 50f
                val event = if (action == MotionEvent.ACTION_MOVE && sampleY != null) {
                    MotionEvent.obtain(downTime, downTime + 50, action, x, bounds.y + sampleY, 0).apply {
                        addBatch(time, x, bounds.y + y, 1f, 1f, 0)
                    }
                } else {
                    MotionEvent.obtain(downTime, time, action, x, bounds.y + y, 0)
                }
                view.dispatchTouchEvent(event)
                event.recycle()
            }
            send(MotionEvent.ACTION_DOWN, downTime, 125f)
            send(MotionEvent.ACTION_MOVE, downTime + heldFor, 65f)
        }
        compose.mainClock.advanceTimeBy(50)
    }

    @Test
    fun `quick drag without long press does not start reordering`() {
        setContent()
        compose.onNodeWithTag(GRID).performTouchInput {
            down(Offset(50f, 25f))
            repeat(6) { moveBy(Offset(0f, 10f)) }
            up()
        }
        compose.waitForIdle()

        assertTrue(moves.isEmpty())
        assertEquals(0, doneCount)
    }

    // endregion

    @Test
    fun `visible item lookup returns null for indexes outside the visible range`() {
        setContent()
        compose.runOnIdle {
            assertNull(gridState.getVisibleItemInfoFor(-1))
            assertNull(gridState.getVisibleItemInfoFor(100))
            assertEquals(2, gridState.getVisibleItemInfoFor(2)?.index)
            assertEquals(gridState, state.getLazyListState())
        }
    }

    // region placement

    private fun drawnPosition(item: Int): IntOffset =
        compose.onNodeWithTag(itemTag(item)).fetchSemanticsNode().positionInRoot.round()

    private fun slotPosition(item: Int): IntOffset = compose.runOnIdle {
        gridState.layoutInfo.visibleItemsInfo.first { it.index == items.indexOf(item) }.offset
    }

    @Test
    fun `cards moved by a reflow slide from where they were drawn`() {
        // Swapping the tall card 0 with the short card 3, both in the left column, reflows the
        // grid: card 2 moves from the right column to the left one, card 0 stays in the left one.
        setContent(columns = 2, count = reflowHeights.size, itemHeight = { reflowHeights[it] })
        val before = drawnPosition(2)
        assertEquals(IntOffset(100, 130), before)

        compose.mainClock.autoAdvance = false
        onState { onDragStart(Offset(50f, 30f)) }
        compose.mainClock.advanceTimeByFrame()
        onState { onDrag(Offset(0f, 130f)) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()

        assertEquals(listOf(0 to 3), moves)
        val target = slotPosition(2)
        assertTrue("card 2 changed column", target.x != before.x)
        // The first frame after the move still draws the card where it was.
        assertEquals(before, drawnPosition(2))

        compose.mainClock.advanceTimeBy(120)
        val midway = drawnPosition(2)
        assertTrue("card 2 is sliding, at $midway", midway != before && midway != target)

        compose.mainClock.advanceTimeBy(400)
        assertEquals(target, drawnPosition(2))
    }

    @Test
    fun `the dragged card stays under the finger when its slot moves`() {
        setContent(columns = 2, count = reflowHeights.size, itemHeight = { reflowHeights[it] })

        compose.mainClock.autoAdvance = false
        onState { onDragStart(Offset(50f, 30f)) }
        compose.mainClock.advanceTimeByFrame()
        onState { onDrag(Offset(0f, 130f)) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()

        assertEquals(listOf(0 to 3), moves)
        // Card 0 now sits in a slot further down, but is drawn where the finger took it.
        assertEquals(IntOffset(0, 125), slotPosition(0))
        assertEquals(IntOffset(0, 130), state.draggedItemPosition())

        compose.mainClock.advanceTimeBy(500)
        assertEquals(IntOffset(0, 130), state.draggedItemPosition())
    }

    @Test
    fun `cards that keep their place do not slide`() {
        setContent(columns = 2, count = reflowHeights.size, itemHeight = { reflowHeights[it] })
        val before = drawnPosition(1)

        compose.mainClock.autoAdvance = false
        onState { onDragStart(Offset(50f, 30f)) }
        compose.mainClock.advanceTimeByFrame()
        onState { onDrag(Offset(0f, 130f)) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()

        assertEquals(listOf(0 to 3), moves)
        assertEquals(before, slotPosition(1))
        assertEquals(before, drawnPosition(1))
    }

    @Test
    fun `the dragged card is matched by its own key, not by its slot`() {
        setContent()
        onState { onDragStart(Offset(50f, 25f)) }

        assertTrue(state.isDraggedItem(0))
        assertFalse(state.isDraggedItem(1))
        // Even when the list has not caught up with a move yet, the same card stays dragged.
        onState { onDrag(Offset(0f, 60f)) }
        assertTrue(state.isDraggedItem(0))
        assertFalse(state.isDraggedItem(1))

        onState { onDragInterrupted(false) }
        assertFalse(state.isDraggedItem(0))
    }

    @Test
    fun `a dropped card slides from under the finger into its slot`() {
        setContent()
        compose.mainClock.autoAdvance = false
        onState { onDragStart(Offset(50f, 25f)) }
        compose.mainClock.advanceTimeByFrame()
        onState { onDrag(Offset(0f, 30f)) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertEquals(IntOffset(0, 30), state.draggedItemPosition())

        onState { onDragInterrupted(false) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertEquals(IntOffset(0, 30), drawnPosition(0))

        compose.mainClock.advanceTimeBy(500)
        assertEquals(IntOffset(0, 0), drawnPosition(0))
    }

    @Test
    fun `cards are only placed by the reorder while reordering`() {
        setContent(columns = 2, count = reflowHeights.size, itemHeight = { reflowHeights[it] })
        // Idle, also while scrolling: no extra placement work per card.
        assertFalse(state.isReordering)
        compose.runOnIdle { runBlocking { gridState.scrollBy(10f) } }
        compose.waitForIdle()
        assertFalse(state.isReordering)
        compose.runOnIdle { runBlocking { gridState.scrollBy(-10f) } }
        compose.waitForIdle()

        compose.mainClock.autoAdvance = false
        onState { onDragStart(Offset(50f, 30f)) }
        assertTrue(state.isReordering)
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        // Lifted once placed, where the card is drawn.
        assertTrue(state.isDraggedItem(0))
        assertEquals(IntOffset(0, 0), state.draggedItemPosition())
        onState { onDrag(Offset(0f, 130f)) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertEquals(listOf(0 to 3), moves)

        onState { onDragInterrupted(false) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        // The dropped card is still sliding into its slot.
        assertTrue(state.isReordering)

        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertFalse(state.isReordering)
        // Back to plain placement: every card is where the grid puts it.
        listOf(0, 1, 2, 3).forEach { assertEquals("card $it", slotPosition(it), drawnPosition(it)) }
    }

    @Test
    fun `a scroll before the reordered list arrives does not use up the slide`() {
        setContent(columns = 2, count = reflowHeights.size, itemHeight = { reflowHeights[it] })
        deferListUpdate = true
        val before = drawnPosition(2)

        compose.mainClock.autoAdvance = false
        onState { onDragStart(Offset(50f, 30f)) }
        compose.mainClock.advanceTimeByFrame()
        onState { onDrag(Offset(0f, 130f)) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertEquals(listOf(0 to 3), moves)

        // The grid scrolls while the list still has the old order: card 2 moves with it.
        compose.runOnIdle { runBlocking { gridState.scrollBy(10f) } }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val scrolled = before - IntOffset(0, 10)
        assertEquals(scrolled, drawnPosition(2))

        compose.runOnIdle { publishList() }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val target = slotPosition(2)
        assertTrue("card 2 changed column", target.x != scrolled.x)
        // The reordered list starts the slide from where the card was drawn, after the scroll.
        assertEquals(scrolled, drawnPosition(2))

        compose.mainClock.advanceTimeBy(120)
        val midway = drawnPosition(2)
        assertTrue("card 2 is sliding, at $midway", midway != scrolled && midway != target)

        compose.mainClock.advanceTimeBy(400)
        assertEquals(target, drawnPosition(2))
        onState { onDragInterrupted(true) }
    }

    @Test
    fun `cards slide when the reordered list arrives some frames after a release`() {
        setContent(columns = 2, count = reflowHeights.size, itemHeight = { reflowHeights[it] })
        deferListUpdate = true
        val before = drawnPosition(2)

        compose.mainClock.autoAdvance = false
        onState { onDragStart(Offset(50f, 30f)) }
        compose.mainClock.advanceTimeByFrame()
        onState { onDrag(Offset(0f, 130f)) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertEquals(listOf(0 to 3), moves)

        // Released right after the swap; the list follows only several frames later.
        onState { onDragInterrupted(false) }
        repeat(6) { compose.mainClock.advanceTimeByFrame() }
        compose.waitForIdle()
        assertEquals(before, drawnPosition(2))

        compose.runOnIdle { publishList() }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val target = slotPosition(2)
        assertTrue("card 2 changed column", target.x != before.x)
        assertEquals(before, drawnPosition(2))

        compose.mainClock.advanceTimeBy(120)
        val midway = drawnPosition(2)
        assertTrue("card 2 is sliding, at $midway", midway != before && midway != target)

        compose.mainClock.advanceTimeBy(400)
        assertEquals(target, drawnPosition(2))
    }

    @Test
    fun `a drop settles if the reordered list never arrives`() {
        setContent()
        deferListUpdate = true
        compose.mainClock.autoAdvance = false

        onState { onDragStart(Offset(50f, 25f)) }
        compose.mainClock.advanceTimeByFrame()
        onState { onDrag(Offset(0f, 60f)) }
        assertEquals(listOf(0 to 1), moves)

        onState { onDragInterrupted(false) }
        assertTrue(state.isReordering)

        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()

        assertFalse(state.isReordering)
        assertEquals(1, doneCount)
        assertEquals(IntOffset.Zero, drawnPosition(0))

        compose.runOnIdle { publishList() }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertEquals(listOf(1, 0), items.take(2))
        assertEquals(slotPosition(0), drawnPosition(0))
    }

    @Test
    fun `auto scroll moves the grid a little every frame`() {
        setContent(count = 30)
        onState { onDragStart(Offset(50f, 25f)) }
        onState { onDrag(Offset(0f, 250f)) }
        assertEquals(1f, state.checkForOverScroll())

        compose.mainClock.autoAdvance = false
        val job = compose.runOnIdle { compositionScope.launch { state.autoScroll() } }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val firstSteps = compose.runOnIdle { gridState.firstVisibleItemScrollOffset + gridState.firstVisibleItemIndex * 50 }
        assertTrue("scrolled $firstSteps", firstSteps in 1 until 50)

        compose.mainClock.advanceTimeBy(1_000)
        val later = compose.runOnIdle { gridState.firstVisibleItemScrollOffset + gridState.firstVisibleItemIndex * 50 }
        assertTrue("kept scrolling: $later", later > firstSteps)

        onState { onDragInterrupted(true) }
        compose.mainClock.advanceTimeBy(100)
        assertTrue(job.isCompleted)
    }

    @Test
    fun `cards swapped during auto scroll slide instead of jumping`() {
        setContent(count = 30)
        compose.mainClock.autoAdvance = false
        // Card 2 (y = 100..150), held in the bottom edge zone over card 3.
        onState { onDragStart(Offset(50f, 125f)) }
        onState { onDrag(Offset(0f, 55f)) }
        compose.mainClock.advanceTimeBy(500)
        val dragged = 2
        val movesBefore = moves.size

        // Single column of 50px cards, so a card's place in the content is its drawn y plus
        // the scroll position. Sliding changes that by a few px a frame; a jump by a card height.
        fun contentY(): Map<Int, Int> = compose.runOnIdle {
            val scroll = gridState.firstVisibleItemIndex * 50 + gridState.firstVisibleItemScrollOffset
            gridState.layoutInfo.visibleItemsInfo.map { items[it.index] }
                .filter { it != dragged }
                .associateWith { scroll }
        }.mapValues { (item, scroll) -> drawnPosition(item).y + scroll }

        val job = compose.runOnIdle { compositionScope.launch { state.autoScroll() } }
        var previous = contentY()
        var largestStep = 0
        repeat(40) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            val current = contentY()
            current.forEach { (item, y) ->
                previous[item]?.let { largestStep = maxOf(largestStep, abs(y - it)) }
            }
            previous = current
        }
        onState { onDragInterrupted(true) }
        compose.mainClock.advanceTimeByFrame()

        assertTrue("cards were swapped while scrolling", moves.size > movesBefore)
        assertTrue("a card jumped by ${largestStep}px in one frame", largestStep < 25)
        assertTrue(job.isCompleted)
    }

    @Test
    fun `full speed auto scroll covers 640dp a second on an mdpi screen`() {
        assertEquals(640f, fullSpeedScrollInOneSecond(density = 1), 640f * 0.05f)
    }

    @Test
    @Config(qualifiers = "xhdpi")
    fun `full speed auto scroll covers 640dp a second on an xhdpi screen too`() {
        // 640dp is 1280px at 2x: the same physical speed, not the same number of pixels.
        assertEquals(1_280f, fullSpeedScrollInOneSecond(density = 2), 1_280f * 0.05f)
    }

    /** Pixels scrolled in one second with the finger held at the bottom edge. */
    private fun fullSpeedScrollInOneSecond(density: Int): Float {
        setContent(count = 60)
        val itemPx = 50 * density
        onState { onDragStart(Offset(50f * density, 25f * density)) }
        onState { onDrag(Offset(0f, 250f * density)) }
        assertEquals(1f, state.checkForOverScroll())
        fun scrolled() = compose.runOnIdle {
            gridState.firstVisibleItemIndex * itemPx + gridState.firstVisibleItemScrollOffset
        }

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { compositionScope.launch { state.autoScroll() } }
        // The first frame only starts the clock.
        compose.mainClock.advanceTimeByFrame()
        val start = scrolled()
        compose.mainClock.advanceTimeBy(1_000)
        val distance = scrolled() - start
        onState { onDragInterrupted(true) }
        compose.mainClock.advanceTimeByFrame()
        return distance.toFloat()
    }

    @Test
    fun `auto scroll stops when the finger leaves the edge`() {
        setContent(count = 30)
        onState { onDragStart(Offset(50f, 125f)) }
        onState { onDrag(Offset(0f, 65f)) }
        compose.mainClock.autoAdvance = false
        val job = compose.runOnIdle { compositionScope.launch { state.autoScroll() } }
        compose.mainClock.advanceTimeBy(64)
        val edgeScroll = compose.runOnIdle {
            gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
        }
        assertTrue(edgeScroll != (0 to 0))

        onState { onDrag(Offset(0f, -90f)) }
        compose.mainClock.advanceTimeBy(64)
        assertTrue(job.isCompleted)
        assertEquals(edgeScroll, compose.runOnIdle {
            gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
        })
    }

    // endregion

    /**
     * Whether swapping the cards in [from] and [to] would put the card from [from] in another
     * column, by laying the grid out from the top with the staggered grid's rule.
     */
    private fun swapChangesColumn(from: Int, to: Int): Boolean {
        fun lanes(order: List<Int>): List<Int> {
            val ends = IntArray(2)
            return order.map { item ->
                val lane = if (ends[0] <= ends[1]) 0 else 1
                ends[lane] += sweepHeights[item]
                lane
            }
        }
        val order = items.toList()
        val swapped = order.toMutableList().apply { this[from] = order[to]; this[to] = order[from] }
        return lanes(order)[from] != lanes(swapped)[to]
    }

    private companion object {
        // Card 0 and card 3 are in the left column; swapping them moves card 2 to the left one.
        val reflowHeights = listOf(145, 130, 70, 55, 100, 65, 130, 75)
        val sweepHeights = listOf(70, 40, 55, 80, 45, 90, 60, 50, 75, 65, 85, 40, 70, 55, 60, 80, 45, 95, 50, 70)
        const val GRID = "grid"
        fun itemTag(item: Int) = "item-$item"
    }
}
