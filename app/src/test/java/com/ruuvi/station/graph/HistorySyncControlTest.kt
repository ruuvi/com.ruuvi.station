package com.ruuvi.station.graph

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.ruuvi.station.app.ui.UiText
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.tagdetails.ui.SyncStatus
import com.ruuvi.station.util.Period
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-w411dp-h900dp-port")
class HistorySyncControlTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun `history dialogs have readable text in light and dark themes`() {
        var dark by mutableStateOf(false)
        var exporting by mutableStateOf(false)
        compose.setContent { RuuviTheme(darkTheme = dark) { HistoryStatus(true, exporting, null, {}, {}) } }
        for (mode in listOf(false, true)) for (export in listOf(false, true)) {
            compose.runOnIdle { dark = mode; exporting = export }
            if (export) compose.onNodeWithTag("historyExportSpinner").assertIsDisplayed()
            else compose.onNodeWithTag("historyExportSpinner").assertDoesNotExist()
            val text = if (export) "Preparing history export" else "Could not load history"
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text).assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val foreground = layouts.single().layoutInput.style.color
            val background = if (mode) com.ruuvi.station.app.ui.theme.darkPalette.background else com.ruuvi.station.app.ui.theme.lightPalette.background
            val high = maxOf(foreground.luminance(), background.luminance())
            val low = minOf(foreground.luminance(), background.luminance())
            assertTrue("Readable dialog in dark=$mode export=$export", (high + .05f) / (low + .05f) >= 4.5f)
        }
    }

    @Test fun `export spinner works without cloud history and stays until completion or cancellation`() {
        var exporting by mutableStateOf(false)
        var cancellations = 0
        compose.setContent {
            RuuviTheme(darkTheme = true) {
                Column(Modifier.width(390.dp).height(500.dp)) {
                    HistoryStatus(false, exporting, null, {}, { cancellations++; exporting = false })
                    Box(Modifier.fillMaxWidth().weight(1f).testTag("localExportPlot"))
                }
            }
        }
        val plot = compose.onNodeWithTag("localExportPlot").fetchSemanticsNode().boundsInRoot
        for (cancel in listOf(false, true)) {
            compose.runOnIdle { exporting = true }
            compose.onNodeWithTag("historyExportSpinner").assertIsDisplayed()
            compose.onNodeWithText("Preparing history export").assertIsDisplayed()
            compose.mainClock.advanceTimeBy(2500)
            compose.onNodeWithTag("historyExportSpinner").assertIsDisplayed()
            assertEquals(plot, compose.onNodeWithTag("localExportPlot").fetchSemanticsNode().boundsInRoot)
            if (cancel) compose.onNodeWithText("Cancel").performClick()
            else compose.runOnIdle { exporting = false }
            compose.onNodeWithTag("historyExportSpinner").assertDoesNotExist()
            assertEquals(plot, compose.onNodeWithTag("localExportPlot").fetchSemanticsNode().boundsInRoot)
        }
        assertEquals(1, cancellations)
    }

    @Test fun `first statistics reserve their row without showing or announcing dashes`() {
        var display by mutableStateOf(com.ruuvi.station.history.HistoryStatisticsDisplay(
            null, com.ruuvi.station.history.HistoryStatisticsPhase.UPDATING))
        var width by mutableStateOf(390.dp)
        compose.setContent {
            Column(Modifier.width(width).height(500.dp).background(
                Color(0xE6001D1B).compositeOver(Color.White))) {
                HistoryStatisticsText(display, { it.toInt().toString() },
                    androidx.compose.ui.text.TextStyle(fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    Modifier.fillMaxWidth().testTag("statistics"))
                Box(Modifier.fillMaxWidth().weight(1f).testTag("statisticsPlot"))
            }
        }
        for (size in listOf(390.dp, 320.dp)) {
            compose.runOnIdle { width = size }
            val plot = compose.onNodeWithTag("statisticsPlot").fetchSemanticsNode().boundsInRoot
            for (state in listOf(com.ruuvi.station.history.HistoryStatisticsPhase.UPDATING,
                com.ruuvi.station.history.HistoryStatisticsPhase.PARTIAL, com.ruuvi.station.history.HistoryStatisticsPhase.FAILED)) {
                compose.runOnIdle { display = display.copy(values = null, phase = state) }
                compose.onNodeWithText("Min: — Max: — Average: —").assertDoesNotExist()
                assertFalse(compose.onNodeWithTag("statistics").fetchSemanticsNode().config
                    .contains(androidx.compose.ui.semantics.SemanticsProperties.Text))
                assertTrue(compose.onNodeWithTag("statistics").fetchSemanticsNode().boundsInRoot.height > 0)
                assertEquals(plot, compose.onNodeWithTag("statisticsPlot").fetchSemanticsNode().boundsInRoot)
            }
            for (state in listOf(com.ruuvi.station.history.HistoryStatisticsPhase.PARTIAL,
                com.ruuvi.station.history.HistoryStatisticsPhase.READY, com.ruuvi.station.history.HistoryStatisticsPhase.UPDATING)) {
                compose.runOnIdle { display = display.copy(values = com.ruuvi.station.history.HistoryStatistics(1.0, 9.0, 4.0), phase = state) }
                compose.onNodeWithText("Min: 1 Max: 9 Average: 4").assertIsDisplayed()
                assertEquals(plot, compose.onNodeWithTag("statisticsPlot").fetchSemanticsNode().boundsInRoot)
            }
        }
    }

    @Test fun `statistics states preserve text and layout while fading outdated values`() {
        var phase by mutableStateOf(com.ruuvi.station.history.HistoryStatisticsPhase.READY)
        var width by mutableStateOf(390.dp)
        compose.setContent {
            Column(Modifier.width(width).height(500.dp).background(
                Color(0xE6001D1B).compositeOver(Color.White))) {
                HistoryStatisticsText(com.ruuvi.station.history.HistoryStatisticsDisplay(
                    com.ruuvi.station.history.HistoryStatistics(1.0, 9.0, 4.0), phase), { it.toInt().toString() },
                    androidx.compose.ui.text.TextStyle(fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    Modifier.fillMaxWidth().testTag("statistics"))
                Box(Modifier.fillMaxWidth().weight(1f).testTag("statisticsPlot"))
            }
        }
        for (size in listOf(390.dp, 320.dp)) {
            compose.runOnIdle { width = size }
            val plot = compose.onNodeWithTag("statisticsPlot").fetchSemanticsNode().boundsInRoot
            for (state in com.ruuvi.station.history.HistoryStatisticsPhase.entries) {
                compose.runOnIdle { phase = state }
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithTag("statistics").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                assertFalse("state=$state width=$size size=${layouts.single().size} paragraph=${layouts.single().multiParagraph.width}x${layouts.single().multiParagraph.height} font=${layouts.single().layoutInput.style.fontSize}", layouts.single().hasVisualOverflow)
                assertEquals("Min: 1 Max: 9 Average: 4", layouts.single().layoutInput.text.text)
                val semantics = compose.onNodeWithTag("statistics").fetchSemanticsNode().config
                val description = semantics.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.StateDescription)
                assertEquals(when (state) {
                    com.ruuvi.station.history.HistoryStatisticsPhase.READY -> null
                    com.ruuvi.station.history.HistoryStatisticsPhase.FAILED -> "Error"
                    else -> "Updating..."
                }, description)
                // White photo beneath the actual history overlay is the brightest background.
                val background = Color(0xE6001D1B).compositeOver(Color.White)
                val text = layouts.single().layoutInput.style.color
                val rendered = text.compositeOver(background)
                assertTrue("Readable statistics in $state", (rendered.luminance() + .05f) / (background.luminance() + .05f) >= 4.5f)
                if (state != com.ruuvi.station.history.HistoryStatisticsPhase.READY) assertTrue(text.alpha < .6f)
                assertEquals(plot, compose.onNodeWithTag("statisticsPlot").fetchSemanticsNode().boundsInRoot)
            }
        }
    }

    @Test fun `cloud progress keeps the plot and duration still while Bluetooth retains its own status`() {
        var progress by mutableStateOf<Float?>(null)
        var width by mutableStateOf(390.dp)
        var failed by mutableStateOf(false)
        var exporting by mutableStateOf(false)
        val bluetooth = MutableStateFlow(SyncStatus("synthetic", syncInProgress = false, statusMessage = UiText.EmptyString))
        var syncs = 0
        compose.setContent {
            RuuviTheme(darkTheme = true) {
                Column(Modifier.width(width).height(500.dp)) {
                    ChartControlElement2(
                        sensorId = "synthetic", viewPeriod = Period.getInstance(1096 * 24), showChartStats = true,
                        syncStatus = bluetooth, chartSizeLevel = 1, hideIncreaseChartSize = false,
                        increaseChartSize = {}, decreaseChartSize = {}, disconnectGattAction = {},
                        shouldSkipGattSyncDialog = { true }, syncGatt = { syncs++ }, setViewPeriod = {},
                        exportToCsv = { null }, exportToXlsx = { null }, removeTagData = {}, refreshStatus = {},
                        dontShowGattSyncDescription = {}, changeShowStats = {},
                        historyEnabled = true, historyDays = 1096, historyPresets = false, historyProgress = progress
                    )
                    HistoryStatus(failed, exporting, null, { failed = false }, { exporting = false })
                    Box(Modifier.fillMaxWidth().weight(1f).testTag("plot"))
                }
            }
        }
        for (size in listOf(390.dp, 320.dp)) {
            compose.runOnIdle { width = size }
            val plot = compose.onNodeWithTag("plot").fetchSemanticsNode().boundsInRoot
            val duration = compose.onNodeWithTag("historyDuration").fetchSemanticsNode().boundsInRoot
            for ((fraction, title) in listOf(0f to "Downloading (0%)", .0009f to "Downloading (<1%)", .999f to "Downloading (99%)", .38f to "Downloading (38%)", 1f to "Downloading (100%)", null to "Sync")) {
                compose.runOnIdle { progress = fraction }
                compose.onNodeWithText(title).assertIsDisplayed()
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(title, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                assertFalse("Full progress must fit at $size: $title", layouts.single().hasVisualOverflow)
                assertEquals(plot, compose.onNodeWithTag("plot").fetchSemanticsNode().boundsInRoot)
                assertEquals(duration, compose.onNodeWithTag("historyDuration").fetchSemanticsNode().boundsInRoot)
            }
        }
        compose.runOnIdle { progress = .38f }
        compose.onNodeWithText("Downloading (38%)").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, syncs); bluetooth.value = bluetooth.value.copy(syncInProgress = true, statusMessage = UiText.DynamicString("120 points")) }
        compose.onNodeWithText("120 points").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cancel").assertHasClickAction()
        compose.runOnIdle { bluetooth.value = bluetooth.value.copy(syncInProgress = false) }
        compose.onNodeWithText("Downloading (38%)").assertIsDisplayed()
        compose.runOnIdle { progress = null }
        compose.onNodeWithText("Sync").performClick()
        compose.runOnIdle { assertEquals(1, syncs) }
        val stablePlot = compose.onNodeWithTag("plot").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { exporting = true }
        compose.onNodeWithText("Preparing history export").assertIsDisplayed()
        assertEquals(stablePlot, compose.onNodeWithTag("plot").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertFalse(exporting); failed = true }
        compose.onNodeWithText("Could not load history").assertIsDisplayed()
        assertEquals(stablePlot, compose.onNodeWithTag("plot").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithText("Try again").performClick()
        compose.runOnIdle { assertFalse(failed) }
    }
}
