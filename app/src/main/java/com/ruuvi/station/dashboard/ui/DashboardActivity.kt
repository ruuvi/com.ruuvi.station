package com.ruuvi.station.dashboard.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.material.pullrefresh.PullRefreshIndicator
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.*
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Alignment.Companion.CenterEnd
import androidx.compose.ui.Alignment.Companion.CenterVertically
import androidx.compose.ui.Alignment.Companion.Top
import androidx.compose.ui.Alignment.Companion.TopEnd
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.whenStarted
import com.ruuvi.station.R
import com.ruuvi.station.addtag.ui.AddTagActivity
import com.ruuvi.station.alarm.domain.AlarmSensorStatus
import com.ruuvi.station.app.permissions.BluetoothPermissions
import com.ruuvi.station.app.permissions.NotificationPermission
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.app.ui.DashboardMainMenu
import com.ruuvi.station.app.ui.MenuDrawer
import com.ruuvi.station.app.ui.landscapeMenuWidth
import com.ruuvi.station.app.ui.DashboardTopAppBar
import com.ruuvi.station.app.ui.components.HideToastWhenScreenStopsEffect
import com.ruuvi.station.app.ui.components.AlertBadgeIcon
import com.ruuvi.station.app.ui.components.Paragraph
import com.ruuvi.station.app.ui.components.RuuviButton
import com.ruuvi.station.app.ui.components.RuuviTextButton
import com.ruuvi.station.app.ui.components.limitScaleTo
import com.ruuvi.station.app.ui.components.modifier.bottomFadingEdge
import com.ruuvi.station.app.ui.components.modifier.defaultBottomFadeLength
import com.ruuvi.station.app.ui.components.rememberResourceUri
import com.ruuvi.station.app.ui.theme.RuuviStationTheme
import com.ruuvi.station.app.ui.theme.RuuviStationTheme.colors
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.app.ui.theme.ruuviStationFontsSizes
import com.ruuvi.station.dashboard.DashboardTapAction
import com.ruuvi.station.dashboard.DashboardType
import com.ruuvi.station.dashboard.ui.dashboard_elements.AQIDisplay
import com.ruuvi.station.dashboard.ui.dashboard_elements.BigValueExtDisplay
import com.ruuvi.station.dashboard.ui.dashboard_elements.ValueDisplay
import com.ruuvi.station.network.data.NetworkSyncEvent
import com.ruuvi.station.network.ui.ShareSensorActivity
import com.ruuvi.station.network.ui.SignInActivity
import com.ruuvi.station.network.ui.claim.ClaimSensorActivity
import com.ruuvi.station.nfc.ui.NfcInteractor
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tag.domain.UpdateSource
import com.ruuvi.station.tag.domain.isLowBattery
import com.ruuvi.station.tag.domain.isCloudOfflineAlertTriggered
import com.ruuvi.station.tag.domain.shouldShowCloudOfflineWarningIcon
import com.ruuvi.station.tagdetails.ui.SensorCardActivity
import com.ruuvi.station.app.ui.components.SensorBackgroundImage
import com.ruuvi.station.app.ui.components.SensorBackgroundOverlay
import timber.log.Timber
import com.ruuvi.station.tagdetails.ui.SensorCardOpenType
import com.ruuvi.station.tagsettings.ui.BackgroundActivity
import com.ruuvi.station.tagsettings.ui.SetSensorName
import com.ruuvi.station.units.domain.aqi.AQI
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.util.base.NfcActivity
import com.ruuvi.station.util.extensions.*
import com.ruuvi.station.util.ui.RuuviToast
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.android.closestDI
import org.kodein.di.instance
import kotlin.math.min

private val DASHBOARD_ALERT_CONTAINER_SIZE = 36.dp

internal fun isDarkDashboardCard(backgroundColor: Color): Boolean =
    backgroundColor.luminance() < 0.5f

internal fun UpdateSource.dashboardIconResource(
    isStale: Boolean,
    backgroundColor: Color,
): Int = getIconResource(
    isStale = isStale,
    isDarkTheme = isDarkDashboardCard(backgroundColor),
)

/** Shows the stale-measurements toast unless another toast is already on screen. */
internal fun showToastIfIdle(context: Context, message: String) {
    if (RuuviToast.isShowing()) return
    // About the dashboard only, so it stays here rather than following the user.
    RuuviToast.show(context, message, followToNextScreen = false)
}

class DashboardActivity : NfcActivity(), DIAware {

    override val di: DI by closestDI()

    private val dashboardViewModel: DashboardActivityViewModel by viewModel()
    private val preferencesRepository: PreferencesRepository by instance()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableRuuviEdgeToEdge()

        observeSyncStatus()

        // A recreated activity still holds the link it was started with, so only a
        // first creation opens the sensor that link names.
        if (savedInstanceState == null) openLinkedSensor(intent)

        setContent {
            var bluetoothCheckReady by remember {
                mutableStateOf(false)
            }

            RuuviTheme {
                val scaffoldState = rememberScaffoldState()
                val drawerState = rememberDrawerState(DrawerValue.Closed)
                val systemBarsColor = colors.dashboardBackground
                val configuration = LocalConfiguration.current
                val staleToastMessage = stringResource(R.string.sensor_measurements_outdated)
                val scope = rememberCoroutineScope()
                HideToastWhenScreenStopsEffect(staleToastMessage)
                ManualTimeToastEffect()
                val userEmail by dashboardViewModel.userEmail.observeAsState()
                val signedIn = !userEmail.isNullOrEmpty()
                val marketingConsent by dashboardViewModel.marketingConsent.observeAsState(false)
                val marketingConsentPrompt by dashboardViewModel.marketingConsentPrompt.collectAsState()
                val signedInOnce by dashboardViewModel.signedInOnce.collectAsState(false)
                val bannerDisabled by dashboardViewModel.bannerDisabled.collectAsState(false)
                val sensors by dashboardViewModel.sensorsList.collectAsState()
                val staleSensorIds by dashboardViewModel.staleSensorIds.collectAsState()
                val refreshing by dashboardViewModel.dataRefreshing.collectAsState(false)
                val syncInProgress by dashboardViewModel.syncInProgress.collectAsState(false)
                val dashboardType by dashboardViewModel.dashboardType.collectAsState()
                val dashboardTapAction by dashboardViewModel.dashboardTapAction.collectAsState()
                val shouldAskNotificationPermission by dashboardViewModel.shouldAskNotificationPermission.collectAsState()
                val dragDropListState = rememberDragDropStaggeredGridState(
                    onMove = dashboardViewModel::moveItem,
                    onDoneDragging = dashboardViewModel::onDoneDragging
                )

                if (shouldAskNotificationPermission) {
                    NotificationPermission(
                        scaffoldState = scaffoldState,
                        shouldAskNotificationPermission = shouldAskNotificationPermission
                    ) {
                        bluetoothCheckReady = true
                    }
                } else {
                    bluetoothCheckReady = true
                }

                val menuWidth = if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                    landscapeMenuWidth(configuration.smallestScreenWidthDp)
                } else {
                    null
                }

                if (bluetoothCheckReady) {
                    BluetoothPermissions(
                        scaffoldState = scaffoldState,
                        askToEnableBluetooth = dashboardViewModel.shouldAskToEnableBluetooth,
                        askForBackgroundLocation = dashboardViewModel.shouldAskForBackgroundLocationPermission,
                        preferencesRepository = preferencesRepository
                    )
                }

                when (marketingConsentPrompt) {
                    MarketingConsentPrompt.Ask,
                    MarketingConsentPrompt.Saving,
                    MarketingConsentPrompt.Error -> MarketingConsentPromptDialog(
                        isSaving = marketingConsentPrompt == MarketingConsentPrompt.Saving,
                        showSaveError = marketingConsentPrompt == MarketingConsentPrompt.Error,
                        onAccept = { dashboardViewModel.respondToMarketingConsentPrompt(true) },
                        onDecline = { dashboardViewModel.respondToMarketingConsentPrompt(false) }
                    )

                    MarketingConsentPrompt.Saved -> MarketingConsentSavedDialog(
                        onDismiss = dashboardViewModel::dismissMarketingConsentSavedMessage
                    )

                    MarketingConsentPrompt.Hidden -> Unit
                }

                Box (
                    modifier = Modifier
                        .fillMaxSize()
                        .background(systemBarsColor)
                        .statusBarsPadding()
                        .then(
                            if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                                Modifier.windowInsetsPadding(WindowInsets.tappableElement)
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    MenuDrawer(
                        drawerState = drawerState,
                        menuWidth = menuWidth,
                        menu = {
                            DashboardMainMenu(
                                drawerState = drawerState,
                                signedIn = signedIn,
                                showNewsletter = dashboardViewModel.isMarketingConsentEnabled() &&
                                    (!signedIn || !marketingConsent)
                            )
                        }
                    ) {
                        Scaffold(
                            scaffoldState = scaffoldState,
                            modifier = Modifier.fillMaxSize(),
                            backgroundColor = RuuviStationTheme.colors.dashboardBackground,
                            topBar = {
                                DashboardTopAppBar(
                                    dashboardType = dashboardType,
                                    dashboardTapAction = dashboardTapAction,
                                    syncInProgress = syncInProgress,
                                    changeDashboardType = dashboardViewModel::changeDashboardType,
                                    changeDashboardTapAction = dashboardViewModel::changeDashboardTapAction,
                                    navigationCallback = {
                                        scope.launch {
                                            drawerState.open()
                                        }
                                    },
                                    clearSensorOrder = dashboardViewModel::clearSensorOrder,
                                    isCustomOrderEnabled = dashboardViewModel::isCustomOrderEnabled
                                )
                            },
                        ) { paddingValues ->
                            Surface(
                                color = RuuviStationTheme.colors.dashboardBackground,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(paddingValues)
                            ) {
                                sensors.let {
                                    if (it.isEmpty()) {
                                        EmptyDashboard(
                                            signedIn,
                                            signedInOnce
                                        )
                                    } else {
                                        Column {
                                            if (!signedIn && signedInOnce && !bannerDisabled) {
                                                SignInBanner(
                                                    disableBanner = dashboardViewModel::disableBanner
                                                )
                                                Spacer(modifier =  Modifier.height(RuuviStationTheme.dimensions.medium))
                                            }
                                            DashboardItems(
                                                items = it,
                                                staleSensorIds = staleSensorIds,
                                                userEmail = userEmail,
                                                dashboardType = dashboardType,
                                                dashboardTapAction = dashboardTapAction,
                                                syncCloud = dashboardViewModel::syncCloud,
                                                setName = dashboardViewModel::setName,
                                                onMove = dashboardViewModel::moveItem,
                                                getDefaultImageResource = dashboardViewModel::getDefaultImageResource,
                                                refreshing = refreshing,
                                                dragDropListState = dragDropListState,
                                                onShowStaleToast = {
                                                    showToastIfIdle(this@DashboardActivity, staleToastMessage)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                NfcInteractor(
                    getNfcScanResponse = dashboardViewModel::getNfcScanResponse,
                    addSensor = dashboardViewModel::addSensor
                )

                LaunchedEffect(key1 = null) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        try {
                            launch {
                                snapshotFlow {
                                    dragDropListState.getLazyListState().isScrollInProgress
                                }
                                    .distinctUntilChanged()
                                    .collect(dashboardViewModel::setSensorListScrolling)
                            }

                            launch {
                                snapshotFlow {
                                    dragDropListState.isDragInProgress
                                }
                                    .distinctUntilChanged()
                                    .collect(dashboardViewModel::setSensorListDragging)
                            }

                            while (true) {
                                if (
                                    !dragDropListState.isDragInProgress &&
                                    !dragDropListState.getLazyListState().isScrollInProgress
                                ) {
                                    dashboardViewModel.refreshSensors()
                                } else {
                                    dashboardViewModel.refreshSensorFreshness()
                                }
                                delay(1000)
                            }
                        } finally {
                            dashboardViewModel.setSensorListDragging(false)
                            dashboardViewModel.setSensorListScrolling(false)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openLinkedSensor(intent)
    }

    /**
     * Opens the sensor an alert email link names, on the card or on the tab the link names.
     * Any other intent, and a sensor that is not in the app, leaves the dashboard as it is.
     */
    private fun openLinkedSensor(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val link = dashboardViewModel.findLinkedSensor(intent.dataString) ?: return
        SensorCardActivity.start(this, link.sensorId, link.openType)
    }

    private fun observeSyncStatus() {
        lifecycleScope.launchWhenStarted {
            dashboardViewModel.syncEvents.collect {
                if (it is NetworkSyncEvent.Unauthorised) {
                    dashboardViewModel.signOut()
                    SignInActivity.start(this@DashboardActivity)
                }

                if (it is NetworkSyncEvent.Success) {
                    dashboardViewModel.refreshDashboardType()
                    dashboardViewModel.refreshDashboardTapAction()
                }

                if (it is NetworkSyncEvent.SensorsSynced) {
                    dashboardViewModel.refreshNotificationStatus()
                }
            }
        }
    }

    companion object {
        fun start(context: Context) {
            val dashboardIntent = Intent(context, DashboardActivity::class.java)
            dashboardIntent
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            context.startActivity(dashboardIntent)
        }
    }
}

@Composable
internal fun MarketingConsentPromptDialog(
    isSaving: Boolean,
    showSaveError: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    Dialog(onDismissRequest = { if (!isSaving) onDecline() }) {
            Card(
                modifier = Modifier
                    .padding(horizontal = RuuviStationTheme.dimensions.medium)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                backgroundColor = RuuviStationTheme.colors.background
            ) {
                Column(
                    modifier = Modifier
                        .padding(all = RuuviStationTheme.dimensions.extended)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.marketing_consent_prompt_title),
                        fontSize = RuuviStationTheme.fontSizes.big,
                        lineHeight = 24.sp,
                        fontFamily = RuuviStationTheme.fonts.mulishExtraBold,
                        color = RuuviStationTheme.colors.primary,
                        textAlign = TextAlign.Center,
                    )

                    Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.extended))

                    Image(
                        painter = painterResource(R.drawable.marketing_consent_mail),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(130.dp),
                        contentScale = ContentScale.Fit
                    )

                    Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.extended))

                    Text(
                        text = stringResource(R.string.marketing_consent_prompt_message),
                        style = RuuviStationTheme.typography.paragraph,
                        color = RuuviStationTheme.colors.primary,
                        textAlign = TextAlign.Center
                    )

                    if (showSaveError) {
                        Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.medium))

                        Text(
                            text = stringResource(R.string.internet_connection_problem),
                            style = RuuviStationTheme.typography.paragraph,
                            color = RuuviStationTheme.colors.primary,
                            textAlign = TextAlign.Center
                        )
                    }

                    Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.extended))

                    RuuviButton(
                        text = stringResource(
                            if (showSaveError) {
                                R.string.try_again
                            } else {
                                R.string.ok
                            }
                        ),
                        modifier = Modifier.fillMaxWidth(0.6f),
                        enabled = !isSaving,
                        loading = isSaving,
                        onClick = onAccept
                    )

                    Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.medium))

                    RuuviTextButton(
                        text = stringResource(R.string.marketing_consent_prompt_decline),
                        enabled = !isSaving,
                        onClick = onDecline
                    )
                }
            }
        }
}

@Composable
internal fun MarketingConsentSavedDialog(onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .padding(horizontal = RuuviStationTheme.dimensions.medium)
                .fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            backgroundColor = RuuviStationTheme.colors.background
        ) {
            Column(
                modifier = Modifier.padding(all = RuuviStationTheme.dimensions.extended),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(R.string.marketing_consent_prompt_saved),
                    style = RuuviStationTheme.typography.paragraph,
                    color = RuuviStationTheme.colors.primary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.extended))

                RuuviTextButton(
                    text = stringResource(R.string.ok),
                    modifier = Modifier.align(Alignment.End),
                    onClick = onDismiss
                )
            }
        }
    }
}

@Composable
fun EmptyDashboard(
    signedIn: Boolean,
    signedInOnce: Boolean
) {
    val context = LocalContext.current

    Card(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = RuuviStationTheme.dimensions.medium,
                end = RuuviStationTheme.dimensions.medium,
                bottom = RuuviStationTheme.dimensions.medium,
            )
            .systemBarsPadding(),
        shape = RoundedCornerShape(10.dp),
        elevation = 0.dp,
        backgroundColor = RuuviStationTheme.colors.dashboardCardBackground
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (!signedIn) {
                Text(
                    modifier = Modifier.padding(horizontal = RuuviStationTheme.dimensions.extended),
                    style = RuuviStationTheme.typography.onboardingSubtitle,
                    color = colors.primary,
                    text = stringResource(id = R.string.dashboard_no_sensors_message_signed_out),
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.extraBig))
                RuuviButton(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = RuuviStationTheme.dimensions.extended),
                    text = stringResource(id = R.string.sign_in)
                ) {
                    SignInActivity.start(context)
                }
                Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.big))
            } else {
                Text(
                    modifier = Modifier.padding(horizontal = RuuviStationTheme.dimensions.extended),
                    style = RuuviStationTheme.typography.onboardingSubtitle,
                    color = colors.primary,
                    text = stringResource(id = R.string.dashboard_no_sensors_message),
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.extraBig))
            }
            RuuviButton(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = RuuviStationTheme.dimensions.extended),
                text = stringResource(id = R.string.add_a_sensor)
            ) {
                AddTagActivity.start(context)
            }
        }
    }
}

@OptIn(ExperimentalMaterialApi::class)
@Composable
fun DashboardItems(
    items: List<RuuviTag>,
    staleSensorIds: Set<String>,
    userEmail: String?,
    dashboardType: DashboardType,
    dashboardTapAction: DashboardTapAction,
    syncCloud: ()-> Unit,
    setName: (String, String?) -> Unit,
    onMove: (Int, Int, Boolean) -> Unit,
    getDefaultImageResource: (RuuviTag) -> Int,
    dragDropListState: ItemStaggeredGridDragAndDropState,
    refreshing: Boolean,
    onShowStaleToast: () -> Unit,
) {
    val gridState = dragDropListState.getLazyListState()
    val density = LocalDensity.current
    val sensorCard: @Composable (Int, RuuviTag, Boolean, Boolean, Modifier) -> Unit =
        { index, sensor, draggedPreview, interactionEnabled, cardModifier ->
            when (dashboardType) {
                DashboardType.SIMPLE_VIEW ->
                    DashboardItemSimple(
                        lazyGridState = gridState,
                        itemIndex = index,
                        sensor = sensor,
                        userEmail = userEmail,
                        setName = setName,
                        displacementOffset = null,
                        itemIsDragged = draggedPreview,
                        interactionEnabled = interactionEnabled,
                        isStale = sensor.id in staleSensorIds,
                        moveItem = onMove,
                        onShowStaleToast = onShowStaleToast,
                        modifier = cardModifier,
                    )
                DashboardType.IMAGE_VIEW ->
                    DashboardItem(
                        lazyGridState = gridState,
                        itemIndex = index,
                        sensor = sensor,
                        userEmail = userEmail,
                        displacementOffset = null,
                        itemIsDragged = draggedPreview,
                        interactionEnabled = interactionEnabled,
                        isStale = sensor.id in staleSensorIds,
                        setName = setName,
                        moveItem = onMove,
                        getDefaultImageResource = getDefaultImageResource,
                        onShowStaleToast = onShowStaleToast,
                        modifier = cardModifier,
                    )
            }
        }

    val pullRefreshState = rememberPullRefreshState(
        refreshing = refreshing,
        onRefresh = {
            syncCloud.invoke()
        }
    )

    val coroutineScope = rememberCoroutineScope()
    val overscrollJob = remember { mutableStateOf<Job?>(null) }

    val pullToRefreshModifier = Modifier.pullRefresh(pullRefreshState)

    Box(
        modifier = pullToRefreshModifier.clipToBounds(),
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        // One list per order, so card placement can tell a reorder from a scroll.
        val cardOrder: List<Any> = remember(items) { items.map { it.id } }
        LazyVerticalStaggeredGrid(
            modifier = Modifier
                .bottomFadingEdge(
                    dragDropListState.getLazyListState(),
                    length = defaultBottomFadeLength() * 0.4f,
                )
                .dragGestureHandler(coroutineScope, dragDropListState, overscrollJob),
            columns = StaggeredGridCells.Adaptive(300.dp),
            contentPadding = PaddingValues(
                start = RuuviStationTheme.dimensions.medium,
                end = RuuviStationTheme.dimensions.medium,
                bottom = RuuviStationTheme.dimensions.medium,
                top = 0.dp
            ),
            verticalItemSpacing = RuuviStationTheme.dimensions.medium,
            horizontalArrangement = Arrangement.spacedBy(RuuviStationTheme.dimensions.medium),
            state = gridState,
        ) {
            itemsIndexed(
                items = items,
                key = { index, sensor -> dragDropListState.itemKey(index, sensor.id) },
                contentType = { _, _ -> dashboardType },
            ) { index, sensor ->
                val itemIsDragged = dragDropListState.isDraggedItem(sensor.id)
                val placementModifier = Modifier
                    .dragAndDropPlacement(dragDropListState, sensor.id, cardOrder)
                    .then(
                        if (itemIsDragged) {
                            Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics { }
                        } else {
                            Modifier
                        }
                    )

                sensorCard(index, sensor, false, !itemIsDragged, placementModifier)
            }
            item(
                key = DASHBOARD_BOTTOM_INSET_KEY,
                contentType = DASHBOARD_BOTTOM_INSET_KEY,
                span = StaggeredGridItemSpan.FullLine,
            ) {
                Box(modifier = Modifier.navigationBarsPadding())
            }
        }
        // The grid can recycle the original slot while the finger is still in the viewport.
        val draggedKey = dragDropListState.draggedKey
        if (draggedKey != null) {
            items.firstOrNull { it.id == draggedKey }?.let { sensor ->
                val width = with(density) { dragDropListState.draggedItemWidth.toDp() }
                sensorCard(
                    dragDropListState.getCurrentIndexOfDraggedListItem(),
                    sensor,
                    true,
                    false,
                    Modifier
                        .absoluteOffset { dragDropListState.draggedItemPosition() }
                        .width(width)
                        .wrapContentHeight(align = Alignment.Top, unbounded = true),
                )
            }
        }
        PullRefreshIndicator(
            refreshing = refreshing,
            state = pullRefreshState,
            modifier = Modifier.align(Alignment.TopCenter),
            backgroundColor = RuuviStationTheme.colors.dashboardBackground,
            contentColor = RuuviStationTheme.colors.indicatorColor
        )
    }
}

@Composable
fun SignInBanner(
    modifier: Modifier = Modifier,
    disableBanner: () -> Unit
) {
    val context = LocalContext.current

    Surface (
        modifier = modifier
            .fillMaxWidth(),
        color = RuuviStationTheme.colors.bannerBackground
    ) {
        Box (
            contentAlignment = CenterEnd,
            modifier = Modifier
                .padding(RuuviStationTheme.dimensions.small)
        ){
            IconButton(
                onClick = {
                    disableBanner.invoke()
                }) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_baseline_clear_24),
                    contentDescription = null,
                    tint = RuuviStationTheme.colors.primary
                )
            }
        }
        Column (
            modifier = modifier.padding(vertical = RuuviStationTheme.dimensions.extended),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row (verticalAlignment = Alignment.CenterVertically){
                Text(
                    modifier = Modifier
                        .weight(1f),
                    style = RuuviStationTheme.typography.subtitle,
                    fontSize = RuuviStationTheme.fontSizes.extended,
                    text = stringResource(id = R.string.dashboard_banner_signed_out),
                    textAlign = TextAlign.Center
                )
            }
            Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.mediumPlus))
            RuuviButton(
                modifier = Modifier
                    .padding(horizontal = RuuviStationTheme.dimensions.extended),
                text = stringResource(id = R.string.sign_in)
            ) {
                SignInActivity.start(context)
            }
        }
    }
}

@Composable
fun DashboardItem(
    lazyGridState: LazyStaggeredGridState,
    itemIndex: Int,
    sensor: RuuviTag,
    userEmail: String?,
    displacementOffset: IntOffset?,
    itemIsDragged: Boolean,
    setName: (String, String?) -> Unit,
    moveItem: (Int, Int, Boolean) -> Unit,
    getDefaultImageResource: (RuuviTag) -> Int,
    modifier: Modifier = Modifier,
    interactionEnabled: Boolean = true,
    isStale: Boolean = false,
    onShowStaleToast: () -> Unit = {},
) {
    val context = LocalContext.current
    val modifier = if (itemIsDragged) {
        modifier
            .zIndex(2f)
    } else {
        modifier
            .zIndex(1f)
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .wrapContentHeight()
            .graphicsLayer {
                translationY = displacementOffset?.y?.toFloat() ?: 0f
                translationX = displacementOffset?.x?.toFloat() ?: 0f
                scaleX = if (itemIsDragged) 1.04f else 1f
                scaleY = if (itemIsDragged) 1.04f else 1f
                alpha = if (itemIsDragged) 0.7f else 1f
            }
            .clickableSingle(enabled = interactionEnabled) {
                SensorCardActivity.start(
                    context,
                    sensor.id,
                    SensorCardOpenType.DEFAULT
                )
            },
        shape = RoundedCornerShape(10.dp),
        elevation = 2.dp,
        backgroundColor = colors.dashboardCardBackground
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.matchParentSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction = 0.25f)
                        .fillMaxHeight()
                        .background(color = RuuviStationTheme.colors.defaultSensorBackground),
                ) {
                    val userBackground = sensor.userBackground
                        ?.takeIf(String::isNotBlank)
                        ?.let(Uri::parse)
                        ?.takeIf { !it.path.isNullOrBlank() }

                    val defaultBackground = rememberResourceUri(getDefaultImageResource(sensor))
                    DashboardImage(
                        userBackground = userBackground ?: defaultBackground,
                        defaultBackground = defaultBackground,
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.fillMaxWidth(fraction = 0.25f))

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(
                            top = RuuviStationTheme.dimensions.mediumPlus,
                            start = RuuviStationTheme.dimensions.extended,
                            bottom = RuuviStationTheme.dimensions.small,
                            end = RuuviStationTheme.dimensions.medium,
                        ),
                ) {
                    ItemButtons(
                        lazyGridState = lazyGridState,
                        itemIndex = itemIndex,
                        sensor = sensor,
                        userEmail = userEmail,
                        modifier = Modifier.align(TopEnd),
                        setName = setName,
                        moveItem = moveItem,
                        interactionEnabled = interactionEnabled,
                    )

                    Column(
                        verticalArrangement = Arrangement.Top,
                        horizontalAlignment = Alignment.Start,
                    ) {
                        ItemName(
                            sensor = sensor,
                            maxLines = 2,
                        )

                        if (sensor.latestMeasurement != null) {
                            val bigValue = sensor.valuesToDisplay.firstOrNull()
                            if (bigValue != null) {
                                if (bigValue.unitType is UnitType.AirQuality) {
                                    AQIDisplay(
                                        value = AQI.getAQI(sensor.latestMeasurement),
                                        alertTriggered = bigValue.unitType.alarmType?.let {
                                            sensor.alarmSensorStatus.triggered(it)
                                        } ?: false,
                                    )
                                    Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.medium))
                                } else {
                                    BigValueExtDisplay(
                                        value = bigValue,
                                        alertTriggered = bigValue.unitType.alarmType?.let {
                                            sensor.alarmSensorStatus.triggered(it)
                                        } ?: false,
                                        showTitle = true,
                                        modifier = Modifier,
                                    )
                                }
                            }
                            ItemValues(
                                sensor = sensor,
                                dropFirst = true,
                                modifier = Modifier.padding(
                                    bottom = RuuviStationTheme.dimensions.small,
                                ),
                                extended = true,
                            )
                            Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.small))
                            ItemBottom(
                                sensor = sensor,
                                isStale = isStale,
                                modifier = Modifier,
                                interactionEnabled = interactionEnabled,
                                onShowStaleToast = onShowStaleToast,
                            )
                        } else {
                            Spacer(modifier = Modifier.height(RuuviStationTheme.dimensions.huge))
                            ItemBottomNoData(modifier = Modifier)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DashboardItemSimple(
    lazyGridState: LazyStaggeredGridState,
    itemIndex: Int,
    sensor: RuuviTag,
    userEmail: String?,
    setName: (String, String?) -> Unit,
    moveItem: (Int, Int, Boolean) -> Unit,
    displacementOffset: IntOffset?,
    itemIsDragged: Boolean,
    interactionEnabled: Boolean = true,
    isStale: Boolean = false,
    onShowStaleToast: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val modifier = if (itemIsDragged) {
        modifier.zIndex(2f)
    } else {
        modifier.zIndex(1f)
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationY = displacementOffset?.y?.toFloat() ?: 0f
                translationX = displacementOffset?.x?.toFloat() ?: 0f
                scaleX = if (itemIsDragged) 1.04f else 1f
                scaleY = if (itemIsDragged) 1.04f else 1f
                alpha = if (itemIsDragged) 0.7f else 1f
            }
            .clickableSingle(interactionEnabled) {
                SensorCardActivity.start(
                    context,
                    sensor.id,
                    SensorCardOpenType.DEFAULT
                )
            },
        shape = RoundedCornerShape(10.dp),
        elevation = 2.dp,
        backgroundColor = colors.dashboardCardBackground
    ) {
        Box (
            modifier = Modifier
                .padding(
                    top = RuuviStationTheme.dimensions.mediumPlus,
                    start = RuuviStationTheme.dimensions.extended,
                    bottom = RuuviStationTheme.dimensions.small,
                    end = RuuviStationTheme.dimensions.medium,
                )
        ){
            ItemButtons(
                lazyGridState = lazyGridState,
                itemIndex = itemIndex,
                sensor = sensor,
                userEmail = userEmail,
                modifier = Modifier.align(TopEnd),
                setName = setName,
                moveItem = moveItem,
                interactionEnabled = interactionEnabled
            )

            Column ()
            {
                ItemName(
                    sensor = sensor,
                    modifier = Modifier.padding(end = 50.dp)
                )

                ItemValues(
                    sensor = sensor,
                    dropFirst = false,
                    modifier = Modifier
                        .padding(vertical = RuuviStationTheme.dimensions.small),
                    extended = false
                )

                ItemBottom(
                    sensor = sensor,
                    isStale = isStale,
                    modifier = Modifier,
                    interactionEnabled = interactionEnabled,
                    onShowStaleToast = onShowStaleToast,
                )
            }
        }
    }
}

@Composable
fun ItemName(
    sensor: RuuviTag,
    maxLines: Int = 2,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                bottom = RuuviStationTheme.dimensions.small,
            ),
    ) {
        Text(
            style = RuuviStationTheme.typography.title,
            text = sensor.displayName,
            fontSize = RuuviStationTheme.fontSizes.normal.limitScaleTo(1.5f),
            modifier = modifier.weight(1f),
            maxLines = maxLines,
        )

        Spacer(modifier = Modifier.width(75.dp))
    }
}

@OptIn(ExperimentalMaterialApi::class)
@Composable
fun ItemButtons(
    lazyGridState: LazyStaggeredGridState,
    itemIndex: Int,
    sensor: RuuviTag,
    userEmail: String?,
    setName: (String, String?) -> Unit,
    moveItem: (Int, Int, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    interactionEnabled: Boolean = true
) {
    val context = LocalContext.current

    Row(
        modifier = modifier
            .width(DASHBOARD_ALERT_CONTAINER_SIZE + RuuviStationTheme.dimensions.dashboardIconSize),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentEnforcement provides false) {
            if (sensor.alarmSensorStatus != AlarmSensorStatus.NoAlarms) {
                IconButton(
                    modifier = Modifier.size(DASHBOARD_ALERT_CONTAINER_SIZE),
                    enabled = interactionEnabled,
                    onClick = {
                        SensorCardActivity.start(context, sensor.id, SensorCardOpenType.ALERTS)
                    },
                ) {
                    AlertBadgeIcon(
                        alarmStatus = sensor.alarmSensorStatus,
                        iconColor = RuuviStationTheme.colors.dashboardBurger,
                        triggeredBadgeColor = RuuviStationTheme.colors.activeAlertThemed,
                        contentDescription = stringResource(id = R.string.alerts),
                        iconRes = R.drawable.ic_sensor_menu_alerts,
                        iconSize = 30.dp,
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(DASHBOARD_ALERT_CONTAINER_SIZE))
            }

            DashboardItemDropdownMenu(
                lazyGridState,
                itemIndex,
                sensor,
                userEmail,
                setName,
                moveItem,
                interactionEnabled
            )
        }
    }
}

@Composable
fun ItemValues(
    sensor: RuuviTag,
    modifier: Modifier = Modifier,
    dropFirst:Boolean = false,
    extended: Boolean
) {
    val valuesToDisplay =
        if (dropFirst) {
            sensor.valuesToDisplay.drop(1)
        } else {
            sensor.valuesToDisplay
        }
    val evenValues = valuesToDisplay.filterIndexed { index, _ ->
        index % 2 == 0
    }
    val oddValues = valuesToDisplay.filterIndexed { index, _ ->
        index % 2 != 0
    }

    if (evenValues.isNotEmpty() || oddValues.isNotEmpty()) {
        Row(
            verticalAlignment = Top,
            modifier = modifier
        ) {

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.Bottom,
            ) {
                for (valueDisplay in evenValues) {
                    if (extended) Spacer(modifier = Modifier.height(4.dp))
                    ValueDisplay(
                        value = valueDisplay,
                        alertTriggered = valueDisplay.unitType?.alarmType?.let {
                            sensor.alarmSensorStatus.triggered(it)
                        } ?: false,
                        modifier = Modifier.padding(top = 2.dp),
                        extended = extended
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.Bottom,
            ) {
                for (valueDisplay in oddValues) {
                    if (extended) Spacer(modifier = Modifier.height(4.dp))
                    ValueDisplay(
                        value = valueDisplay,
                        alertTriggered = valueDisplay.unitType?.alarmType?.let {
                            sensor.alarmSensorStatus.triggered(it)
                        } ?: false,
                        modifier = Modifier.padding(top = 2.dp),
                        extended = extended
                    )
                }
            }
        }
    }
}

@Composable
fun ItemBottom(
    sensor: RuuviTag,
    isStale: Boolean = false,
    modifier: Modifier = Modifier,
    interactionEnabled: Boolean = true,
    onShowStaleToast: () -> Unit = {},
) {
    if (sensor.latestMeasurement != null) {
        ItemBottomUpdatedInfo(
            sensor = sensor,
            isStale = isStale,
            modifier = modifier,
            interactionEnabled = interactionEnabled,
            onShowStaleToast = onShowStaleToast,
        )
    } else {
        ItemBottomNoData(modifier = modifier)
    }
}

@Composable
fun ItemBottomNoData(
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier.padding(top = 2.dp)
    ) {
        Text(
            modifier = Modifier.weight(1f),
            style = RuuviStationTheme.typography.dashboardSecondary,
            fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f),
            textAlign = TextAlign.Center,
            text = stringResource(id = R.string.no_data_10_days),
        )
    }
}

@Composable
fun ItemBottomUpdatedInfo(
    sensor: RuuviTag,
    isStale: Boolean = false,
    modifier: Modifier = Modifier,
    interactionEnabled: Boolean = true,
    onShowStaleToast: () -> Unit = {},
) {
    if (sensor.latestMeasurement != null) {

        val context = LocalContext.current
        val lifecycle = LocalLifecycleOwner.current

        val measurementUpdatedAt = sensor.latestMeasurement.updatedAt
        val cloudOfflineAlertTriggered = sensor.isCloudOfflineAlertTriggered()
        // Keyed by sensor: while dragging, a card slot can show another sensor.
        // Keys match the refresh effect below so it always writes to the displayed state.
        var showCloudWarningIcon by remember(sensor.id, cloudOfflineAlertTriggered, sensor.networkLastSync) {
            mutableStateOf(sensor.shouldShowCloudOfflineWarningIcon(System.currentTimeMillis()))
        }
        var updatedText by remember(sensor.id, measurementUpdatedAt) {
            mutableStateOf(measurementUpdatedAt.describingTimeSince(context))
        }

        val fontScale = min(LocalConfiguration.current.fontScale, 1.5f)
        val iconHeight = 20.dp * fontScale

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = modifier.heightIn(
                min = maxOf(RuuviStationTheme.dimensions.big, iconHeight),
            ),
        ) {
            val source = if (showCloudWarningIcon) UpdateSource.Cloud else sensor.getSource()
            val iconRes = source.dashboardIconResource(
                isStale = isStale || showCloudWarningIcon,
                backgroundColor = RuuviStationTheme.colors.dashboardCardBackground,
            )
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val sourceIconWidth = when {
                    source == UpdateSource.Cloud -> 26.dp
                    isStale -> 18.5.dp
                    else -> 8.9.dp
                } * fontScale

                Box(
                    modifier = Modifier.width(sourceIconWidth),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Image(
                        modifier = Modifier
                            .requiredSize(width = sourceIconWidth, height = iconHeight)
                            .then(
                                if (isStale) {
                                    Modifier.clickableSingle(
                                        enabled = interactionEnabled,
                                        onClick = onShowStaleToast,
                                    )
                                } else {
                                    Modifier
                                },
                            ),
                        painter = painterResource(id = iconRes),
                        contentDescription = when {
                            isStale -> stringResource(R.string.sensor_measurements_outdated)
                            showCloudWarningIcon -> stringResource(R.string.alert_cloud_connection_title)
                            else -> null
                        },
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))

                Text(
                    modifier = Modifier.weight(1f),
                    style = RuuviStationTheme.typography.dashboardSecondary,
                    fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f),
                    text = updatedText,
                    color = if (cloudOfflineAlertTriggered) {
                        RuuviStationTheme.colors.activeAlertThemed
                    } else {
                        Color.Unspecified
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (sensor.isLowBattery()) {
                LowBattery()
            }
        }

        LaunchedEffect(
            lifecycle, sensor.id, measurementUpdatedAt,
            cloudOfflineAlertTriggered, sensor.networkLastSync,
        ) {
            lifecycle.whenStarted {
                while (true) {
                    updatedText = measurementUpdatedAt.describingTimeSince(context)
                    showCloudWarningIcon = sensor.shouldShowCloudOfflineWarningIcon(System.currentTimeMillis())
                    delay(500)
                }
            }
        }
    }
}

@Composable
fun DashboardImage(
    userBackground: Uri,
    modifier: Modifier = Modifier,
    /** Shown instead when [userBackground] fails to load. */
    defaultBackground: Uri? = null,
) {
    SensorBackgroundImage(
        model = userBackground,
        overlay = SensorBackgroundOverlay.Dashboard,
        modifier = modifier.fillMaxSize(),
        onError = { Timber.e(it, "Failed to load dashboard background") },
        fallback = defaultBackground,
    )
}

@Composable
fun DashboardItemDropdownMenu(
    lazyGridState: LazyStaggeredGridState,
    itemIndex: Int,
    sensor: RuuviTag,
    userEmail: String?,
    setName: (String, String?) -> Unit,
    moveItem: (Int, Int, Boolean) -> Unit,
    interactionEnabled: Boolean = true
) {
    val context = LocalContext.current
    var threeDotsMenuExpanded by remember {
        mutableStateOf(false)
    }
    val coroutineScope = rememberCoroutineScope()

    var setNameDialog by remember { mutableStateOf(false) }

    val canBeShared = sensor.owner.equals(userEmail, true)
    val canBeClaimed = sensor.owner.isNullOrEmpty() && userEmail?.isNotEmpty() == true

    Box() {
        IconButton(
            modifier = Modifier.size(RuuviStationTheme.dimensions.dashboardIconSize),
            enabled = interactionEnabled,
            onClick = { threeDotsMenuExpanded = !threeDotsMenuExpanded }
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_3dots),
                tint = RuuviStationTheme.colors.dashboardBurger,
                contentDescription = ""
            )
        }

        CompositionLocalProvider(LocalElevationOverlay provides null) {
            MaterialTheme(colors = MaterialTheme.colors.copy(surface = RuuviStationTheme.colors.background)) {
                DropdownMenu(
                    expanded = threeDotsMenuExpanded,
                    onDismissRequest = { threeDotsMenuExpanded = false }
                ) {
                    DropdownMenuItem(onClick = {
                        SensorCardActivity.start(context, sensor.id, SensorCardOpenType.CARD)
                        threeDotsMenuExpanded = false
                    }) {
                        Paragraph(
                            text = stringResource(
                                id = R.string.full_image_view
                            )
                        )
                    }

                    DropdownMenuItem(onClick = {
                        SensorCardActivity.start(context, sensor.id, SensorCardOpenType.HISTORY)
                        threeDotsMenuExpanded = false
                    }) {
                        Paragraph(
                            text = stringResource(
                                id = R.string.history_view
                            )
                        )
                    }
                    DropdownMenuItem(onClick = {
                        SensorCardActivity.start(context, sensor.id, SensorCardOpenType.ALERTS)
                        threeDotsMenuExpanded = false
                    }) {
                        Paragraph(
                            text = stringResource(
                                id = R.string.alerts
                            )
                        )
                    }
                    DropdownMenuItem(onClick = {
                        SensorCardActivity.start(context, sensor.id, SensorCardOpenType.SETTINGS)
                        threeDotsMenuExpanded = false
                    }) {
                        Paragraph(
                            text = stringResource(
                                id = R.string.sensor_settings
                            )
                        )
                    }
                    DropdownMenuItem(onClick = {
                        BackgroundActivity.start(context, sensor.id)
                        threeDotsMenuExpanded = false
                    }) {
                        Paragraph(
                            text = stringResource(
                                id = R.string.change_background
                            )
                        )
                    }

                    DropdownMenuItem(onClick = {
                        setNameDialog = true
                        threeDotsMenuExpanded = false
                    }) {
                        Paragraph(
                            text = stringResource(
                                id = R.string.rename
                            )
                        )
                    }

                    if (itemIndex != 0) {
                        DropdownMenuItem(onClick = {
                            var newIndex = itemIndex - 1
                            moveItem(itemIndex, newIndex, true)
                            if (newIndex < 0) newIndex = 0
                            threeDotsMenuExpanded = false
                            coroutineScope.launch {
                                lazyGridState.requestScrollToItem(newIndex)
                            }
                        }) {
                            Paragraph(text = stringResource(id = R.string.move_up))
                        }
                    }

                    if (itemIndex != lazyGridState.layoutInfo.totalItemsCount - 2) {
                        DropdownMenuItem(onClick = {
                            var newIndex = itemIndex + 1
                            moveItem(itemIndex, newIndex, true)
                            if (newIndex >= lazyGridState.layoutInfo.totalItemsCount) {
                                newIndex = lazyGridState.layoutInfo.totalItemsCount - 2
                            }
                            threeDotsMenuExpanded = false
                            coroutineScope.launch {
                                lazyGridState.requestScrollToItem(newIndex)
                            }
                        }) {
                            Paragraph(text = stringResource(id = R.string.move_down))
                        }
                    }

                    if (canBeClaimed) {
                        DropdownMenuItem(onClick = {
                            ClaimSensorActivity.start(context, sensor.id)
                            threeDotsMenuExpanded = false
                        }) {
                            Paragraph(
                                text = stringResource(
                                    id = R.string.claim_sensor
                                )
                            )
                        }
                    } else if (canBeShared) {
                        DropdownMenuItem(onClick = {
                            ShareSensorActivity.start(context, sensor.id)
                            threeDotsMenuExpanded = false
                        }) {
                            Paragraph(
                                text = stringResource(
                                    id = R.string.share
                                )
                            )
                        }
                    }

                    DropdownMenuItem(onClick = {
                        SensorCardActivity.startToRemove(context, sensor.id)
                        threeDotsMenuExpanded = false
                    }) {
                        Paragraph(
                            text = stringResource(
                                id = R.string.remove
                            )
                        )
                    }
                }
            }
        }
    }

    if (setNameDialog) {
        SetSensorName(
            value = sensor.name,
            defaultName = sensor.getDefaultName(),
            setName = {newName ->
                setName.invoke(sensor.id, newName)
            }
        ) {
            setNameDialog = false
        }
    }
}

@Composable
fun LowBattery(modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
        modifier = modifier
    ) {
        Text(
            style = RuuviStationTheme.typography.dashboardSecondary,
            fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f),
            text = stringResource(id = R.string.low_battery),
        )
        Spacer(modifier = Modifier.width(RuuviStationTheme.dimensions.medium))
        Image(
            modifier = Modifier
                .height(20.dp)
                .align(CenterVertically),
            painter = painterResource(
                id = if (isDarkDashboardCard(RuuviStationTheme.colors.dashboardCardBackground)) {
                    R.drawable.icon_battery_low_dark
                } else {
                    R.drawable.icon_battery_low_light
                },
            ),
            contentDescription = null,
        )
        Spacer(modifier = Modifier.width(RuuviStationTheme.dimensions.mediumPlus))
    }
}

@Preview(showBackground = true)
@Composable
fun DefaultPreview() {
}
