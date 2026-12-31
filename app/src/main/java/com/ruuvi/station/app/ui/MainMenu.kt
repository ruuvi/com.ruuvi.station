package com.ruuvi.station.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.DrawerDefaults
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.ruuvi.station.R
import com.ruuvi.station.about.ui.AboutActivity
import com.ruuvi.station.addtag.ui.AddTagActivity
import com.ruuvi.station.app.ui.components.DividerRuuvi
import com.ruuvi.station.app.ui.components.RuuviButton
import com.ruuvi.station.app.ui.theme.RuuviStationTheme
import com.ruuvi.station.network.ui.MyAccountActivity
import com.ruuvi.station.network.ui.SignInActivity
import com.ruuvi.station.settings.ui.SettingsActivity
import com.ruuvi.station.util.extensions.openUrl
import com.ruuvi.station.util.extensions.sendFeedback
import kotlinx.coroutines.launch

@Composable
fun MainMenu(
    items: List<MenuItem>,
    onItemClick: (MenuItem) -> Unit,
    modifier: Modifier = Modifier,
    footer: (@Composable () -> Unit)? = null
) {
    BoxWithConstraints(modifier = modifier.fillMaxHeight()) {
        // The footer scrolls with the items, so it never takes their space on a short screen.
        // When everything fits, the minimum height keeps it at the bottom.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                items.forEachIndexed { index, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onItemClick.invoke(item)
                            }
                            .padding(
                                top = RuuviStationTheme.dimensions.mediumPlus,
                                bottom = RuuviStationTheme.dimensions.mediumPlus,
                                start = RuuviStationTheme.dimensions.extended,
                                end = RuuviStationTheme.dimensions.extended
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = item.title, style = RuuviStationTheme.typography.menuItem)
                    }
                    if (index < items.lastIndex) {
                        DividerRuuvi()
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                footer?.invoke()
            }
        }
    }
}

/**
 * Menu width in landscape: the same as in portrait, where the Material drawer leaves a 56 dp
 * margin, so the newsletter card keeps its size when the screen rotates. Capped for tablets.
 */
fun landscapeMenuWidth(smallestScreenWidthDp: Int): Dp =
    min(smallestScreenWidthDp.dp - MENU_END_MARGIN, 360.dp)

/** Space left beside the open menu, as in the Material drawer. */
private val MENU_END_MARGIN = 56.dp

/**
 * Drawer that shows [menu] over [content]. The menu is [menuWidth] wide, or as wide as the screen
 * allows when null.
 *
 * Uses the Material 3 drawer because it takes its closed position from the width of its sheet, so
 * the menu follows the finger from the edge. The Material 2 drawer in Scaffold always starts a
 * full container width away.
 */
@Composable
fun MenuDrawer(
    drawerState: DrawerState,
    menuWidth: Dp?,
    menu: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    // The drawer itself does not handle Back. The target value covers a menu still sliding open.
    BackHandler(
        enabled = drawerState.isOpen || drawerState.targetValue == DrawerValue.Open
    ) {
        scope.launch { drawerState.close() }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val widestMenu = maxWidth - MENU_END_MARGIN
        val sheetWidth = menuWidth?.let { min(it, widestMenu) } ?: widestMenu
        ModalNavigationDrawer(
            drawerState = drawerState,
            scrimColor = DrawerDefaults.scrimColor,
            drawerContent = {
                Surface(
                    modifier = Modifier
                        .width(sheetWidth)
                        .fillMaxHeight(),
                    color = RuuviStationTheme.colors.background,
                    elevation = DrawerDefaults.Elevation,
                    content = menu
                )
            },
            content = content
        )
    }
}

data class MenuItem(
    val id: Int,
    val title: String
)


@Composable
fun DashboardMainMenu(
    modifier: Modifier = Modifier,
    drawerState: DrawerState,
    signedIn: Boolean,
    showNewsletter: Boolean,
) {
    val context = LocalContext.current
    val newsletterUrl = stringResource(id = R.string.newsletter_url)
    val scope = rememberCoroutineScope()
    MainMenu(
        modifier = modifier,
        items = listOf(
            MenuItem(
                R.string.menu_add_new_sensor,
                stringResource(id = R.string.menu_add_new_sensor)
            ),
            MenuItem(
                R.string.menu_app_settings,
                stringResource(id = R.string.menu_app_settings)
            ),
            MenuItem(
                R.string.menu_about_help,
                stringResource(id = R.string.menu_about_help)
            ),
            MenuItem(
                R.string.menu_send_feedback,
                stringResource(id = R.string.menu_send_feedback)
            ),
            if (signedIn) {
                MenuItem(
                    R.string.my_ruuvi_account,
                    stringResource(id = R.string.my_ruuvi_account)
                )
            } else {
                MenuItem(
                    R.string.sign_in,
                    stringResource(id = R.string.sign_in)
                )
            }
        ),
        onItemClick = { item ->
            when (item.id) {
                R.string.menu_add_new_sensor -> AddTagActivity.start(context)
                R.string.menu_app_settings -> SettingsActivity.start(context)
                R.string.menu_about_help -> AboutActivity.start(context)
                R.string.menu_send_feedback -> context.sendFeedback()
                R.string.my_ruuvi_account -> MyAccountActivity.start(context)
                R.string.sign_in -> SignInActivity.start(context)
            }
            scope.launch {
                drawerState.close()
            }
        },
        footer = if (showNewsletter) {
            {
                NewsletterCard {
                    if (signedIn) {
                        MyAccountActivity.start(context)
                    } else {
                        context.openUrl(newsletterUrl)
                    }
                    scope.launch {
                        drawerState.close()
                    }
                }
            }
        } else null
    )
}

@Composable
private fun NewsletterCard(onSubscribe: () -> Unit) {
    Box(
        modifier = Modifier
            .padding(
                start = RuuviStationTheme.dimensions.extended,
                end = RuuviStationTheme.dimensions.extended,
                bottom = RuuviStationTheme.dimensions.extended
            )
            .fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(top = 52.dp)
                .fillMaxWidth()
                .background(
                    color = RuuviStationTheme.colors.settingsSubTitle,
                    shape = RoundedCornerShape(12.dp)
                )
                .padding(
                    start = RuuviStationTheme.dimensions.extended,
                    top = 68.dp,
                    end = RuuviStationTheme.dimensions.extended,
                    bottom = RuuviStationTheme.dimensions.extended
                ),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = stringResource(id = R.string.newsletter_card_title),
                style = RuuviStationTheme.typography.subtitle,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.medium))
            Text(
                text = stringResource(id = R.string.newsletter_card_description),
                style = RuuviStationTheme.typography.paragraphSmall,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.mediumPlus))
            RuuviButton(
                modifier = Modifier.fillMaxWidth(0.75f),
                text = stringResource(id = R.string.newsletter_subscribe),
                height = RuuviStationTheme.dimensions.buttonHeightSmall,
                onClick = onSubscribe
            )
        }

        androidx.compose.foundation.Image(
            painter = painterResource(id = R.drawable.signin_beaver_mail),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .width(118.dp)
                .height(132.dp)
        )
    }
}
