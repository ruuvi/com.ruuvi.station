package com.ruuvi.station.dashboard.ui

import android.view.MotionEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridItemInfo
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridLayoutInfo
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

fun Modifier.dragGestureHandler(
    scope: CoroutineScope,
    itemStaggeredGridDragAndDropState: ItemStaggeredGridDragAndDropState,
    overscrollJob: MutableState<Job?>
): Modifier = this.pointerInput(Unit) {
    detectCardDragAfterLongPress(
        onDrag = { offset ->
            itemStaggeredGridDragAndDropState.onDrag(offset)
            handleOverscrollJob(overscrollJob, scope, itemStaggeredGridDragAndDropState)
        },
        onDragStart = { offset ->
            itemStaggeredGridDragAndDropState.onDragStart(offset)
                      },
        onDragEnd = {
            overscrollJob.value?.cancel()
            itemStaggeredGridDragAndDropState.onDragInterrupted(false)
        },
        onDragCancel = {
            overscrollJob.value?.cancel()
            itemStaggeredGridDragAndDropState.onDragInterrupted(true)
        },
    )
}

/**
 * Detects a drag that starts with a long press, like detectDragGesturesAfterLongPress, but never
 * loses it to the grid's own scrolling.
 *
 * This modifier wraps the grid, so in the main pass the grid sees each move first. If the first
 * move after the long press is longer than the touch slop (a quick finger, or moves batched while
 * the main thread was busy), the grid takes it as a scroll or a pull to refresh and the card is
 * dropped at once. After the long press the moves are therefore taken in the initial pass, which
 * runs from the outside in, before the grid gets them.
 */
private suspend fun PointerInputScope.detectCardDragAfterLongPress(
    onDragStart: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onDrag: (Offset) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    val longPress = awaitCardLongPress(down) ?: return@awaitEachGesture
    try {
        onDragStart(longPress.position)
        longPress.lateMove?.let { onDrag(it.position - longPress.position) }
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id }
            event.changes.forEach { it.consume() }
            if (change == null) {
                onDragCancel()
                break
            }
            if (change.changedToUpIgnoreConsumed()) {
                onDragEnd()
                break
            }
            onDrag(change.positionChangeIgnoreConsumed())
        }
    } catch (e: CancellationException) {
        onDragCancel()
        throw e
    }
}

/** A long press at [position]; [lateMove] is a move that already belongs to the drag after it. */
private class CardLongPress(val position: Offset, val lateMove: PointerInputChange? = null)

/**
 * Waits for a long press, or returns null when the finger is lifted or something else, such as
 * scrolling, takes the gesture first.
 *
 * The timeout can fire late when the main thread is busy. A move whose own time is past the
 * timeout then arrives first and would start a scroll, although the finger was held long enough,
 * so the time of the events is checked as well.
 */
private suspend fun AwaitPointerEventScope.awaitCardLongPress(
    down: PointerInputChange,
): CardLongPress? {
    val timeout = viewConfiguration.longPressTimeoutMillis
    val deadline = down.uptimeMillis + timeout
    var position = down.position
    var finished = false
    var lateMove: PointerInputChange? = null
    withTimeoutOrNull(timeout) {
        while (!finished) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id }
            if (
                change == null ||
                change.changedToUpIgnoreConsumed() ||
                change.isOutOfBounds(size, extendedTouchPadding)
            ) {
                finished = true
                break
            }
            // Samples batched into this event tell whether the finger was still until the timeout.
            val heldStill = change.historical.none {
                it.uptimeMillis < deadline &&
                    (it.position - down.position).getDistance() > viewConfiguration.touchSlop
            }
            if (change.uptimeMillis >= deadline && heldStill) {
                event.changes.forEach { it.consume() }
                lateMove = change
                break
            }
            if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) {
                finished = true
                break
            }
            position = change.position
            // The system reports a firm press as a long press before the timeout.
            if (event.classification == MotionEvent.CLASSIFICATION_DEEP_PRESS) break
        }
    }
    return if (finished) null else CardLongPress(position, lateMove)
}

private fun handleOverscrollJob(
    overscrollJob: MutableState<Job?>,
    scope: CoroutineScope,
    itemStaggeredGridDragAndDropState: ItemStaggeredGridDragAndDropState
) {
    if (overscrollJob.value?.isActive == true) return
    if (itemStaggeredGridDragAndDropState.checkForOverScroll() == 0f) return
    overscrollJob.value = scope.launch {
        itemStaggeredGridDragAndDropState.autoScroll()
    }
}

@Composable
fun rememberDragDropStaggeredGridState(
    lazyListState: LazyStaggeredGridState = rememberLazyStaggeredGridState(),
    onMove: (Int, Int) -> Unit,
    onDoneDragging: () -> Unit): ItemStaggeredGridDragAndDropState {
    val animationScope = rememberCoroutineScope()
    val maxAutoScrollPxPerSecond = with(LocalDensity.current) { MAX_AUTO_SCROLL_SPEED.toPx() }
    return remember {
        ItemStaggeredGridDragAndDropState(
            lazyListState,
            onMove,
            onDoneDragging,
            animationScope,
            maxAutoScrollPxPerSecond,
        )
    }
}

/**
 * Places one dashboard card while cards are being reordered. Put it on the card's outermost
 * layout, after any zIndex, and give it the card's own key (the sensor id), not the grid key.
 *
 * [order] is the own keys of all cards in the order the grid shows them now, the same list
 * object for every card of one list (remember it per list). It tells a placement that shows a
 * reordered list apart from one that only scrolls.
 *
 * The dragged card is drawn under the finger. Every other card slides from where it was drawn to
 * its new place whenever a move rearranges the grid, instead of jumping there.
 *
 * Only while cards are being reordered: a layout modifier's placement runs again every time the
 * grid places the card, so without a drag or a slide the card is left as it is, and scrolling
 * does no extra work per card. Call it from composition, so the card follows that change.
 */
fun Modifier.dragAndDropPlacement(
    state: ItemStaggeredGridDragAndDropState,
    key: Any,
    order: List<Any>,
): Modifier {
    if (!state.isReordering) return this
    return this.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            // Read the grid's placement and apply the offset in the same pass, so the frame that
            // moves a card already draws it at its old position.
            coordinates?.let { state.onItemPlaced(key, it.positionInParent().round(), order) }
            placeable.place(state.itemOffset(key))
        }
    }
}

class ItemStaggeredGridDragAndDropState(
    private val lazyListState: LazyStaggeredGridState,
    private val onMove: (Int, Int) -> Unit,
    private val onDoneDragging: () -> Unit,
    private val animationScope: CoroutineScope,
    /** The fastest auto-scroll, at the very edge, in px per second ([MAX_AUTO_SCROLL_SPEED]). */
    private val maxAutoScrollPxPerSecond: Float,
) {
    private var draggedDistance by mutableStateOf(Offset.Zero)
    private var dragStartPoint by mutableStateOf(Offset.Zero)
    private var initiallyDraggedElement by mutableStateOf<LazyStaggeredGridItemInfo?>(null)
    private var currentIndexOfDraggedItem by mutableIntStateOf(-1)

    var isDragInProgress by mutableStateOf(false)
        private set

    // Slides started and not finished yet; a card is only drawn away from its place during one.
    private var runningSlides by mutableIntStateOf(0)
    // From a drop until the reordered list is placed and every card has started its slide.
    private var settling by mutableStateOf(false)

    /**
     * Whether cards are being reordered: dragged, waiting for the reordered list, or sliding to
     * their places. [dragAndDropPlacement] only places cards then.
     */
    val isReordering: Boolean
        get() = isDragInProgress || settling || keepSlotKeys || runningSlides > 0

    // Card placement, keyed by the card's own key. Plain fields: they are written and read during
    // placement of the same frame, so they must not trigger recomposition.
    private val placements = mutableMapOf<Any, ItemPlacement>()
    // Where each card was drawn just before the latest move, until the grid places it in the
    // reordered list.
    private val positionsBeforeMove = mutableMapOf<Any, IntOffset>()
    // The order the cards were last placed in.
    private var placedOrder: List<Any>? = null
    /**
     * The order the cards were placed in when a move was made, until the grid places them in a
     * different one: the reordered list. The list a screen shows can arrive frames after a move (a
     * ViewModel flow, for example), and the grid can place the cards in the old order meanwhile,
     * when it scrolls: those placements must not use up the positions the cards slide from.
     */
    private var orderBeforeMove: List<Any>? = null
    /**
     * Keeps slot keys after a drop until the reordered list is placed. With real keys back first,
     * the grid would follow a moved first visible card to its new index and scroll away.
     */
    private var keepSlotKeys by mutableStateOf(false)
    // The dropped card slides from under the finger even before the reordered list arrives.
    private var droppedKey: Any? = null
    // Drops what is left of positionsBeforeMove once a released drag has been laid out.
    private var dropCleanupJob: Job? = null
    /**
     * The own key of the dragged card. The card is matched by this key, not by its slot: the list
     * a screen shows can update a frame after a move (a ViewModel flow, for example), and matching
     * by slot would then treat the wrong card as dragged for that frame, so it would flash.
     */
    var draggedKey by mutableStateOf<Any?>(null)
        private set
    private var draggedOrigin: IntOffset? = null
    /**
     * The card a drag started on, until the grid places it: cards are not placed while nothing is
     * being reordered, so where the card is drawn is only known after that placement. It is then
     * lifted ([draggedKey]) and moves can start.
     */
    private var cardToLift: Any? = null

    val draggedItemWidth: Int
        get() = initiallyDraggedElement?.size?.width ?: 0

    fun draggedItemPosition(): IntOffset =
        (draggedOrigin ?: IntOffset.Zero) + draggedDistance.round()

    // Retrieve the currently dragged element's info
    private val currentElement: LazyStaggeredGridItemInfo?
        get() = currentIndexOfDraggedItem.let { currentIndex ->
            lazyListState.getVisibleItemInfoFor(absoluteIndex = currentIndex)
        }

    // Calculate the displacement of the dragged element
    val elementDisplacement: IntOffset?
        get() = currentIndexOfDraggedItem
            .let { currentIndex -> lazyListState.getVisibleItemInfoFor(absoluteIndex = currentIndex) }
            ?.let { item ->
                (initiallyDraggedElement?.offset ?: IntOffset.Zero) + IntOffset(draggedDistance.x.toInt(), draggedDistance.y.toInt()) - item.offset
            }

    // Functions for handling drag gestures
    fun onDragStart(offset: Offset) {
        val item = lazyListState.layoutInfo.visibleItemsInfo
            .firstOrNull { it.key != DASHBOARD_BOTTOM_INSET_KEY && it.pointInside(offset) }
            ?: return

        dropCleanupJob?.cancel()
        dropCleanupJob = null
        droppedKey = null
        // Placements from an earlier drag are out of date: cards are not placed in between.
        if (!isReordering) placements.clear()
        dragStartPoint = offset
        currentIndexOfDraggedItem = item.index
        initiallyDraggedElement = item
        val placement = placements[item.key]
        val position = placement?.position
        if (position != null) {
            // Still placed from a slide or a drag that has just ended: lift it where it is drawn.
            draggedOrigin = position + placement.currentOffset()
            draggedKey = item.key
            cardToLift = null
        } else {
            draggedOrigin = null
            cardToLift = item.key
        }
        // After placements are read: it can end the reordering, and they would then be cleared.
        keepSlotKeys = false
        settling = false
        isDragInProgress = true
    }

    fun onDrag(offset: Offset) {
        if (!isDragInProgress) return
        draggedDistance += offset
        moveToHoveredItem()
    }

    private fun moveToHoveredItem() {
        val initial = initiallyDraggedElement ?: return
        // Not placed yet since the drag started: where the cards are drawn is not known.
        if (draggedOrigin == null) return
        val fingerOffset = dragStartPoint + draggedDistance
        val hoveredElement = currentElement
        val targetItem = lazyListState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
            item.index != currentIndexOfDraggedItem &&
                item.key != DASHBOARD_BOTTOM_INSET_KEY &&
                item.pointInside(fingerOffset)
        } ?: return

        if (hoveredElement != null) {
            val startOffset = initial.offset + draggedDistance.round()
            val endY = startOffset.y + initial.size.height
            val acrossColumns = hoveredElement.offset.x != targetItem.offset.x
            if (acrossColumns && abs(targetItem.offset.x - startOffset.x) >= targetItem.size.width * 0.2f) {
                return
            }
            val overlapsTarget = when {
                startOffset.y > hoveredElement.offset.y -> endY > targetItem.offset.y + targetItem.size.height
                startOffset.y < hoveredElement.offset.y -> startOffset.y < targetItem.offset.y
                else -> acrossColumns
            }
            if (!overlapsTarget) return
        }
        if (!landsInColumnOf(targetItem)) return

        // Slot keys keep the grid anchored while the reordered list is applied.
        rememberPositionsBeforeMove()
        if (hoveredElement != null) {
            move(currentIndexOfDraggedItem, targetItem.index)
        } else {
            shiftDraggedItemTo(targetItem.index)
        }
        currentIndexOfDraggedItem = targetItem.index
    }

    /** Swaps slots [from] and [to]; the cards slide once the grid places them in the new order. */
    private fun move(from: Int, to: Int) {
        if (orderBeforeMove == null) orderBeforeMove = placedOrder
        onMove(from, to)
    }

    /**
     * Moves the dragged card to [to] when its own slot has scrolled out of view (auto-scroll
     * carried the finger far from it), shifting the cards in between by one slot.
     *
     * [onMove] swaps two slots, which is right for the neighbouring cards a drag on screen reaches.
     * The slot under the finger can then be many slots away, and a single swap would send the card
     * there to the dragged card's old slot at the other end of the list. Swapping one neighbour at
     * a time instead moves only the dragged card and keeps every other card in its order.
     */
    private fun shiftDraggedItemTo(to: Int) {
        val from = currentIndexOfDraggedItem
        val step = if (to > from) 1 else -1
        var index = from
        while (index != to) {
            move(index, index + step)
            index += step
        }
    }

    /**
     * Whether swapping the dragged card with [target] would put the dragged card in the column of
     * [target], the one under the finger.
     *
     * A staggered grid puts each item into the column that is shortest at that point. Swapping
     * cards of different heights changes those column heights, so the dragged card's new slot,
     * the empty space left for it, can land in the other column, away from the finger. The swap is
     * then skipped until the finger reaches a card where it lands in the right column. The layout
     * is predicted with the grid's own rule (shortest column first, the leftmost on a tie) from
     * the visible items; when a needed slot is not visible the swap is allowed.
     */
    private fun landsInColumnOf(target: LazyStaggeredGridItemInfo): Boolean {
        val from = currentIndexOfDraggedItem
        val to = target.index
        val layoutInfo = lazyListState.layoutInfo
        val items = layoutInfo.visibleItemsInfo.filter { it.key != DASHBOARD_BOTTOM_INSET_KEY }
        val laneCount = (items.maxOfOrNull { it.lane } ?: 0) + 1
        if (laneCount < 2) return true
        val byIndex = items.associateBy { it.index }
        val first = minOf(from, to)
        val spacing = layoutInfo.mainAxisItemSpacing

        val laneEnds = IntArray(laneCount) { lane ->
            val inLane = items.filter { it.lane == lane }
            val before = inLane.filter { it.index < first }
            when {
                before.isNotEmpty() -> before.maxOf { it.offset.y + it.size.height } + spacing
                inLane.isNotEmpty() -> inLane.minOf { it.offset.y }
                else -> items.minOf { it.offset.y }
            }
        }
        for (index in first..maxOf(from, to)) {
            val slotContent = when (index) {
                from -> to
                to -> from
                else -> index
            }
            val height = byIndex[slotContent]?.size?.height ?: return true
            if (byIndex[index] == null) return true
            val lane = laneEnds.indices.minBy { laneEnds[it] }
            if (index == to) return lane == target.lane
            laneEnds[lane] += height + spacing
        }
        return true
    }

    /**
     * Key for the item at [index] whose own key is [key]. Use it as the grid's item key.
     *
     * A lazy grid keeps its scroll position anchored to the first visible item's key, so moving
     * that item would make the grid scroll to follow it. Restoring the position afterwards is not
     * enough for a staggered grid: each column keeps its own first item and offset, and the public
     * scroll API can only set one offset and rebuild the columns from one item, so the other
     * columns would still jump when cards have uneven heights. While a drag is in progress items
     * are therefore keyed by slot: a move only changes which content two slots show, and every
     * column stays exactly where it is. Real keys return when the drag ends and the reordered list
     * has been placed; the last anchor key is then not found, so the grid again keeps its position.
     */
    fun itemKey(index: Int, key: Any): Any =
        if (isDragInProgress || keepSlotKeys) "$DRAG_SLOT_KEY_PREFIX$index" else key

    private companion object {
        // Lazy layout keys must be storable in a Bundle, so slot keys are strings; the prefix
        // cannot clash with sensor ids (MAC addresses).
        const val DRAG_SLOT_KEY_PREFIX = "dashboard-drag-slot:"
    }

    /**
     * A move swaps which cards the slots show, and cards of different heights make the staggered
     * grid reflow, so cards can land far from where they were, even in another column. Remember
     * where each card is drawn now, so it can slide from there once it is placed again.
     *
     * A card last placed in an older layout is still used if the grid has only scrolled since
     * then: its position is moved by the scroll. Auto-scroll checks for a move right after each
     * scroll step, when the grid already has the scrolled layout but has not placed the cards in it
     * yet; skipping them would leave every card moved by that move without a slide, so it would
     * jump. A card placed in a layout that has changed in other ways is skipped.
     */
    private fun rememberPositionsBeforeMove() {
        positionsBeforeMove.clear()
        val currentLayoutInfo = lazyListState.layoutInfo
        val shifts = mutableMapOf<LazyStaggeredGridLayoutInfo, IntOffset?>()
        placements.forEach { (key, placement) ->
            val placedIn = placement.layoutInfo ?: return@forEach
            val shift = shifts.getOrPut(placedIn) { scrollShift(placedIn, currentLayoutInfo) }
                ?: return@forEach
            val position = placement.position ?: return@forEach
            positionsBeforeMove[key] = position + shift + placement.currentOffset()
        }
    }

    /**
     * How far the grid has scrolled from [placedIn] to [current], or null if [current] is not just
     * [placedIn] scrolled: the slots both show must all have moved by the same amount.
     */
    private fun scrollShift(
        placedIn: LazyStaggeredGridLayoutInfo,
        current: LazyStaggeredGridLayoutInfo,
    ): IntOffset? {
        if (placedIn === current) return IntOffset.Zero
        val offsetsBefore = placedIn.visibleItemsInfo.associate { it.key to it.offset }
        var shift: IntOffset? = null
        for (item in current.visibleItemsInfo) {
            val before = offsetsBefore[item.key] ?: continue
            val moved = item.offset - before
            if (shift == null) shift = moved else if (moved != shift) return null
        }
        return shift
    }

    internal fun onItemPlaced(key: Any, position: IntOffset, order: List<Any>) {
        placedOrder = order
        val waitingFor = orderBeforeMove
        val reordered = waitingFor == null || (order !== waitingFor && order != waitingFor)
        if (reordered && waitingFor != null) {
            orderBeforeMove = null
            if (!isDragInProgress) keepSlotKeys = false
        }

        val placement = placements.getOrPut(key) { ItemPlacement() }
        placement.position = position
        placement.layoutInfo = lazyListState.layoutInfo
        if (key == cardToLift && isDragInProgress) {
            draggedOrigin = position + placement.currentOffset()
            draggedKey = key
            cardToLift = null
        }
        val before = positionsBeforeMove[key] ?: return
        // The dragged card follows the finger instead.
        if (key == draggedKey) {
            positionsBeforeMove.remove(key)
            return
        }
        val dropped = key == droppedKey
        if (dropped) droppedKey = null
        if (!reordered && !dropped) {
            // Placed again in the old order, after a scroll for example: the card moves with the
            // grid, so keep its position for the reorder in step with where it is drawn now.
            positionsBeforeMove[key] = position + placement.currentOffset()
            return
        }
        slideFrom(placement, before - position)
        if (reordered) {
            positionsBeforeMove.remove(key)
        } else {
            // The dropped card now slides into its old slot; it still moves once the list follows.
            positionsBeforeMove[key] = before
        }
    }

    private fun slideFrom(placement: ItemPlacement, delta: IntOffset) {
        // Also retarget a running slide when a reversed move puts the card back where it is
        // drawn, or the old offset would push it away from its new place.
        if (delta != IntOffset.Zero || placement.currentOffset() != IntOffset.Zero) {
            runningSlides++
            placement.slideFrom(delta, animationScope) { runningSlides-- }
        }
    }

    /** Whether the card whose own key is [key] is the one being dragged. */
    fun isDraggedItem(key: Any): Boolean = key == draggedKey

    internal fun itemOffset(key: Any): IntOffset {
        val placement = placements[key] ?: return IntOffset.Zero
        return placement.currentOffset()
    }

    // Handle interrupted drag gesture
    fun onDragInterrupted(canceled: Boolean) {
        if (!isDragInProgress) return
        isDragInProgress = false
        // Keep the positions remembered by the last move: a release right after a swap comes
        // before the grid has placed the cards in the new order, and clearing them here would make
        // those cards jump to their new places instead of sliding there.
        // Let the dropped card slide from under the finger into its slot instead of jumping there.
        val dropped = draggedKey
        if (dropped != null && currentElement != null) {
            positionsBeforeMove[dropped] = draggedItemPosition()
            droppedKey = dropped
        }
        keepSlotKeys = orderBeforeMove != null
        clearPositionsBeforeMoveAfterLayout()
        draggedKey = null
        draggedOrigin = null
        cardToLift = null
        dragStartPoint = Offset.Unspecified
        draggedDistance = Offset.Zero
        currentIndexOfDraggedItem = -1
        initiallyDraggedElement = null
        if (!canceled) onDoneDragging.invoke()
    }

    /**
     * Forgets the remembered positions once the grid has placed the cards in the reordered list
     * after a drop. Every visible card is placed within a frame or two of that list; what is left
     * then belongs to cards that are no longer visible, and would make them slide from a stale
     * position when they are scrolled back into view. A reordered list that never arrives is
     * given up on after [DROP_REORDER_TIMEOUT_FRAMES].
     */
    private fun clearPositionsBeforeMoveAfterLayout() {
        dropCleanupJob?.cancel()
        if (positionsBeforeMove.isEmpty() && orderBeforeMove == null) {
            settling = false
            return
        }
        settling = true
        dropCleanupJob = animationScope.launch {
            var waited = 0
            while (orderBeforeMove != null && waited < DROP_REORDER_TIMEOUT_FRAMES) {
                withFrameNanos { }
                waited++
            }
            repeat(DROP_CLEANUP_FRAMES) {
                if (positionsBeforeMove.isEmpty()) return@repeat
                withFrameNanos { }
            }
            positionsBeforeMove.clear()
            orderBeforeMove = null
            droppedKey = null
            keepSlotKeys = false
            settling = false
        }
    }

    fun LazyStaggeredGridItemInfo.pointInside(offset: Offset): Boolean {
        return offset.x >= this.offset.x && offset.x < (this.offset.x + this.size.width) &&
                offset.y >= this.offset.y && offset.y < (this.offset.y + this.size.height)
    }

    /** Scroll while the pointer is near an edge, even if it is held still. */
    suspend fun autoScroll() {
        var previousFrame = withFrameNanos { it }
        while (isDragInProgress) {
            val frame = withFrameNanos { it }
            val elapsed = (frame - previousFrame).coerceAtMost(32_000_000L)
            previousFrame = frame
            val edgeFraction = checkForOverScroll()
            if (edgeFraction == 0f) return
            val step = edgeFraction * maxAutoScrollPxPerSecond * (elapsed / 1_000_000_000f)
            if (lazyListState.scrollBy(step) == 0f) return
            moveToHoveredItem()
        }
    }

    /**
     * How fast to auto-scroll, from -1 (full speed up) to 1 (full speed down), or 0 for none,
     * depending on how deep the finger is in the edge zone at the top or bottom of the grid.
     *
     * A drag that starts inside an edge zone, such as on a card in the bottom row, only scrolls
     * once the finger moves toward that edge: the zone then begins where the drag started, so
     * dragging away from the edge never scrolls, and the speed ramps up from 0 at the start point
     * instead of jumping to the speed of that depth.
     */
    fun checkForOverScroll(): Float {
        if (!isDragInProgress) return 0f
        val viewportEnd = lazyListState.layoutInfo.viewportEndOffset.toFloat()
        val edgeSize = viewportEnd * AUTO_SCROLL_EDGE_FRACTION
        if (edgeSize <= 0f) return 0f

        val startY = dragStartPoint.y
        val fingerY = startY + draggedDistance.y
        val topZoneEnd = minOf(edgeSize, startY)
        val bottomZoneStart = maxOf(viewportEnd - edgeSize, startY)
        return when {
            fingerY < topZoneEnd ->
                ((fingerY - topZoneEnd) / topZoneEnd.coerceAtLeast(1f)).coerceAtLeast(-1f)
            fingerY > bottomZoneStart ->
                ((fingerY - bottomZoneStart) / (viewportEnd - bottomZoneStart).coerceAtLeast(1f))
                    .coerceAtMost(1f)
            else -> 0f
        }
    }

    fun getLazyListState(): LazyStaggeredGridState {
        return lazyListState
    }

    fun getCurrentIndexOfDraggedListItem(): Int {
        return currentIndexOfDraggedItem
    }
}

// The visible items of a staggered grid are not always a contiguous index range (a short card in
// one column can scroll out while the next index is still visible in another), so look the
// index up instead of computing its position in the list.
fun LazyStaggeredGridState.getVisibleItemInfoFor(absoluteIndex: Int): LazyStaggeredGridItemInfo? {
    return this.layoutInfo.visibleItemsInfo.firstOrNull { it.index == absoluteIndex }
}

private const val REORDER_SLIDE_MILLIS = 250
// Frames to wait, once the reordered list is placed after a drop, for every visible card to be
// placed in it.
private const val DROP_CLEANUP_FRAMES = 3
// The most frames to wait after a drop for the reordered list (about 2 s at 60 Hz).
private const val DROP_REORDER_TIMEOUT_FRAMES = 120
internal const val DASHBOARD_BOTTOM_INSET_KEY = "dashboard-bottom-inset"
private const val AUTO_SCROLL_EDGE_FRACTION = 0.18f
// Per second, at the very edge. In dp, so it scrolls at the same physical speed on every screen.
private val MAX_AUTO_SCROLL_SPEED = 640.dp

/** One card's slide to a new place after a move. */
private class ItemPlacement {
    /** Where the card was last placed by the grid, without any offset. */
    var position: IntOffset? = null
    /** The grid layout the card was last placed in; a newer one means it scrolled out. */
    var layoutInfo: LazyStaggeredGridLayoutInfo? = null
    private var slideDelta = IntOffset.Zero
    // Set until the animation has been reset, so the first frame already draws the old position.
    private var startPending = false
    private val progress = Animatable(1f)
    private var job: Job? = null

    fun currentOffset(): IntOffset {
        // Always read the progress, also while the start is pending: placement only re-runs for
        // state it read, so skipping the read would freeze the card until the slide ends.
        val progressValue = progress.value
        if (startPending) return slideDelta
        val remaining = 1f - progressValue
        return IntOffset((slideDelta.x * remaining).roundToInt(), (slideDelta.y * remaining).roundToInt())
    }

    /** Slides from [delta] away to the card's place; [onEnd] runs once, also when replaced. */
    fun slideFrom(delta: IntOffset, scope: CoroutineScope, onEnd: () -> Unit) {
        slideDelta = delta
        startPending = true
        job?.cancel()
        job = scope.launch {
            progress.snapTo(0f)
            startPending = false
            progress.animateTo(1f, tween(REORDER_SLIDE_MILLIS, easing = FastOutSlowInEasing))
        }.also { it.invokeOnCompletion { onEnd() } }
    }
}
