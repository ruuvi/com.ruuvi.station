package com.ruuvi.station.dashboard.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ruuvi.station.R
import com.ruuvi.station.alarm.domain.AlarmSensorStatus
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.dashboard.DashboardTapAction
import com.ruuvi.station.dashboard.DashboardType
import com.ruuvi.station.tag.domain.RuuviTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Renders the real dashboard grid, so its item keys are exercised in and out of a drag. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w900dp-h2000dp-mdpi")
class DashboardItemsDragKeyComposeTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val items = mutableStateListOf(sensor("AA:00", "Sensor A"), sensor("BB:00", "Sensor B"))
    private lateinit var state: ItemStaggeredGridDragAndDropState
    private lateinit var gridState: LazyStaggeredGridState

    private fun setContent(
        width: Dp = 400.dp,
        height: Dp = 2000.dp,
        dashboardType: DashboardType = DashboardType.SIMPLE_VIEW,
    ) {
        compose.setContent {
            gridState = rememberLazyStaggeredGridState()
            state = rememberDragDropStaggeredGridState(
                lazyListState = gridState,
                onMove = { from, to ->
                    val tmp = items[from]
                    items[from] = items[to]
                    items[to] = tmp
                },
                onDoneDragging = {},
            )
            RuuviTheme {
                Box(modifier = Modifier.size(width = width, height = height)) {
                    DashboardItems(
                        items = items,
                        staleSensorIds = emptySet(),
                        userEmail = null,
                        dashboardType = dashboardType,
                        dashboardTapAction = DashboardTapAction.OPEN_CARD,
                        syncCloud = {},
                        setName = { _, _ -> },
                        onMove = { _, _, _ -> },
                        getDefaultImageResource = { R.drawable.new_bg2 },
                        dragDropListState = state,
                        refreshing = false,
                        onShowStaleToast = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun top(text: String) = compose.onNodeWithText(text).getUnclippedBoundsInRoot().top

    @Test
    fun `cards keep showing the right sensor while keys switch to slots during a drag`() {
        setContent()
        val firstSlotTop = top("Sensor A")
        assertTrue(firstSlotTop < top("Sensor B"))

        compose.runOnIdle {
            val first = gridState.layoutInfo.visibleItemsInfo.first()
            state.onDragStart(Offset(first.offset.x + 10f, first.offset.y + 10f))
        }
        compose.waitForIdle()
        assertTrue(state.isDragInProgress)
        val aTop = top("Sensor A")
        assertTrue(aTop < top("Sensor B"))

        // A swap while slot-keyed only changes which sensor each slot shows: B moves into A's slot,
        // while A, the dragged card, stays under the finger.
        compose.runOnIdle {
            val tmp = items[0]
            items[0] = items[1]
            items[1] = tmp
        }
        compose.waitForIdle()
        assertEquals(firstSlotTop, top("Sensor B"))
        assertEquals(aTop, top("Sensor A"))

        compose.runOnIdle { state.onDragInterrupted(canceled = true) }
        compose.waitForIdle()
        assertFalse(state.isDragInProgress)
        assertTrue(top("Sensor B") < top("Sensor A"))
    }

    @Test
    fun `dragged simple card stays visible when its slot scrolls out of a landscape grid`() {
        assertDraggedCardStaysVisible(DashboardType.SIMPLE_VIEW)
    }

    @Test
    fun `dragged image card stays visible when its slot scrolls out of a landscape grid`() {
        assertDraggedCardStaysVisible(DashboardType.IMAGE_VIEW)
    }

    private fun assertDraggedCardStaysVisible(dashboardType: DashboardType) {
        repeat(16) { index -> items += sensor("CC:$index", "Extra sensor $index") }
        setContent(width = 800.dp, height = 360.dp, dashboardType = dashboardType)

        compose.runOnIdle {
            val first = gridState.layoutInfo.visibleItemsInfo.first()
            state.onDragStart(Offset(first.offset.x + 20f, first.offset.y + 20f))
        }
        compose.waitForIdle()
        assertTrue(state.isDragInProgress)
        val previewTop = top("Sensor A")

        compose.runOnIdle { gridState.requestScrollToItem(12) }
        compose.waitForIdle()

        compose.runOnIdle { assertTrue(gridState.layoutInfo.visibleItemsInfo.none { it.index == 0 }) }
        assertEquals(previewTop, top("Sensor A"))

        compose.runOnIdle { state.onDragInterrupted(canceled = true) }
        compose.onNodeWithText("Sensor A").assertDoesNotExist()
    }

    private fun sensor(id: String, displayName: String) = RuuviTag(
        id = id,
        name = displayName,
        displayName = displayName,
        temperatureOffset = null,
        humidityOffset = null,
        pressureOffset = null,
        defaultBackground = R.drawable.new_bg2,
        userBackground = null,
        networkBackground = null,
        alarmSensorStatus = AlarmSensorStatus.NoAlarms,
        lastSync = null,
        networkLastSync = null,
        networkSensor = false,
        owner = null,
        subscriptionName = null,
        firmware = null,
        defaultDisplayOrder = true,
        displayOrder = emptyList(),
        possibleDisplayOptions = emptyList(),
        description = null,
        valuesToDisplay = emptyList(),
        latestMeasurement = null,
    )
}
