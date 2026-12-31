package com.ruuvi.station.app.ui

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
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
import androidx.compose.ui.unit.Dp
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

    private lateinit var drawerState: DrawerState
    private lateinit var backDispatcher: OnBackPressedDispatcher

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

        assertFalse(drawerState.isOpen)
    }

    @Test
    fun `back closes the open menu and is left alone when the menu is closed`() {
        showMenu()
        assertTrue(backDispatcher.hasEnabledCallbacks())

        compose.runOnIdle { backDispatcher.onBackPressed() }
        compose.waitForIdle()

        assertFalse(drawerState.isOpen)
        assertFalse(backDispatcher.hasEnabledCallbacks())
    }

    @Test
    fun `tapping empty space inside the landscape menu keeps it open`() {
        showMenu()

        compose.onNodeWithTag(FOOTER).performScrollTo().performTouchInput { click() }
        compose.waitForIdle()

        assertTrue(drawerState.isOpen)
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

    @Test
    fun `landscape menu follows an opening drag from the edge`() {
        showMenu(DrawerValue.Closed, menuWidth = 304.dp)
        assertMenuFollowsDrag(menuWidth = 304f)
    }

    @Test
    @Config(qualifiers = "en-rUS-w400dp-h800dp-port")
    fun `portrait menu follows an opening drag from the edge`() {
        showMenu(DrawerValue.Closed, menuWidth = null)
        assertMenuFollowsDrag(menuWidth = 344f)
    }

    @Test
    @Config(qualifiers = "ar-rEG-ldrtl-w800dp-h360dp-land")
    fun `right to left menu follows an opening drag from the right edge`() {
        showMenu(DrawerValue.Closed, menuWidth = 304.dp)
        compose.onRoot().performTouchInput {
            down(Offset(width - 5f, height / 2f))
            repeat(10) { moveBy(Offset(-10f, 0f)) }
        }
        compose.waitForIdle()

        val menu = compose.onNodeWithTag(MENU).getUnclippedBoundsInRoot()
        assertEquals(800f - 100f, menu.left.value, TOUCH_SLOP_DP)
        assertEquals(304f, (menu.right - menu.left).value, 1f)
    }

    /** Drags 100 dp from the edge: that much of the menu, less the touch slop, must show. */
    private fun assertMenuFollowsDrag(menuWidth: Float) {
        compose.onRoot().performTouchInput {
            down(Offset(5f, height / 2f))
            repeat(10) { moveBy(Offset(10f, 0f)) }
        }
        compose.waitForIdle()

        val menu = compose.onNodeWithTag(MENU).getUnclippedBoundsInRoot()
        assertEquals(100f, menu.right.value, TOUCH_SLOP_DP)
        assertEquals(menuWidth, (menu.right - menu.left).value, 1f)
    }

    private fun showMenu(
        initialValue: DrawerValue = DrawerValue.Open,
        menuWidth: Dp? = landscapeMenuWidth(360),
    ) {
        compose.setContent {
            RuuviTheme {
                drawerState = rememberDrawerState(initialValue)
                backDispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
                MenuDrawer(
                    drawerState = drawerState,
                    menuWidth = menuWidth,
                    menu = {
                        MainMenu(
                            items = ITEMS.mapIndexed { index, title -> MenuItem(index, title) },
                            onItemClick = {},
                            modifier = Modifier.testTag(MENU),
                            footer = { Box(Modifier.fillMaxWidth().height(260.dp).testTag(FOOTER)) }
                        )
                    }
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.waitForIdle()
    }

    private companion object {
        const val FOOTER = "footer"
        const val MENU = "menu"
        const val TOUCH_SLOP_DP = 20f
        val ITEMS = listOf("Add a new sensor", "App settings", "About / Help", "Send feedback", "Sign in")
    }
}
