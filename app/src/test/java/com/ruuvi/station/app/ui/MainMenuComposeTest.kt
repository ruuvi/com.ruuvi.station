package com.ruuvi.station.app.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.DrawerValue
import androidx.compose.material.Scaffold
import androidx.compose.material.ScaffoldState
import androidx.compose.material.rememberDrawerState
import androidx.compose.material.rememberScaffoldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.ruuvi.station.app.ui.theme.RuuviTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-w800dp-h360dp-land")
class MainMenuComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scaffoldState: ScaffoldState

    @Test
    fun `landscape menu shows every item and scrolls to the footer`() {
        showMenu()

        ITEMS.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNodeWithTag(FOOTER).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `tapping beside the landscape menu closes it`() {
        showMenu()

        compose.onRoot().performTouchInput { click(Offset(width * 0.5f, height * 0.5f)) }
        compose.waitForIdle()

        assertFalse(scaffoldState.drawerState.isOpen)
    }

    @Test
    fun `tapping empty space inside the landscape menu keeps it open`() {
        showMenu()

        compose.onNodeWithTag(FOOTER).performScrollTo().performTouchInput { click() }
        compose.waitForIdle()

        assertTrue(scaffoldState.drawerState.isOpen)
    }

    @Test
    @Config(qualifiers = "en-rUS-w400dp-h800dp-port")
    fun `footer stays at the bottom when everything fits`() {
        showMenu()

        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val footer = compose.onNodeWithTag(FOOTER).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertEquals(root.bottom.value, footer.bottom.value, 1f)
    }

    @Test
    fun `landscape menu is as wide as in portrait up to 360 dp`() {
        assertEquals(264f, landscapeMenuWidth(320).value, 0.01f)
        assertEquals(328f, landscapeMenuWidth(384).value, 0.01f)
        assertEquals(360f, landscapeMenuWidth(800).value, 0.01f)
    }

    private fun showMenu() {
        val width = landscapeMenuWidth(360)
        compose.setContent {
            RuuviTheme {
                scaffoldState = rememberScaffoldState(rememberDrawerState(DrawerValue.Open))
                Scaffold(
                    scaffoldState = scaffoldState,
                    drawerShape = MenuDrawerShape(width),
                    drawerContent = {
                        MainMenu(
                            items = ITEMS.mapIndexed { index, title -> MenuItem(index, title) },
                            onItemClick = {},
                            modifier = Modifier.width(width),
                            footer = { Box(Modifier.fillMaxWidth().height(260.dp).testTag(FOOTER)) }
                        )
                    }
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
    }

    private companion object {
        const val FOOTER = "footer"
        val ITEMS = listOf("Add a new sensor", "App settings", "About / Help", "Send feedback", "Sign in")
    }
}
