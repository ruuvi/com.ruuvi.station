package com.ruuvi.station.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.ScaffoldState
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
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
    min(smallestScreenWidthDp.dp - 56.dp, 360.dp)

/**
 * Limits the drawer to [width] at the start edge. The Material drawer has no width parameter
 * and otherwise covers the screen up to a 56 dp margin. The scrim shows, and closes the menu
 * when tapped, in the part this shape cuts off.
 */
class MenuDrawerShape(private val width: Dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val widthPx = with(density) { width.toPx() }.coerceAtMost(size.width)
        val left = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - widthPx
        return Outline.Rectangle(Rect(left, 0f, left + widthPx, size.height))
    }
}

data class MenuItem(
    val id: Int,
    val title: String
)


@Composable
fun DashboardMainMenu(
    modifier: Modifier = Modifier,
    scaffoldState: ScaffoldState,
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
                scaffoldState.drawerState.close()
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
                        scaffoldState.drawerState.close()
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
