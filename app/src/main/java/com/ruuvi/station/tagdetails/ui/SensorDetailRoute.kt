package com.ruuvi.station.tagdetails.ui

import android.net.Uri
import android.os.Build
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.flow.first
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.DragScope
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.ScaffoldState
import androidx.compose.material.rememberScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import com.ruuvi.station.graph.HistoryStatus
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.imageLoader
import com.ruuvi.station.app.ui.components.HideToastWhenScreenStopsEffect
import com.ruuvi.station.R
import com.ruuvi.station.alarm.domain.AlarmSensorStatus
import com.ruuvi.station.alarm.ui.AlarmItemsViewModel
import com.ruuvi.station.app.ui.RuuviTopAppBar
import com.ruuvi.station.app.ui.theme.DefaultSensorBackgroundDark
import com.ruuvi.station.app.ui.theme.RuuviStationTheme
import com.ruuvi.station.app.ui.theme.RuuviTheme
import com.ruuvi.station.app.ui.theme.Titan70
import com.ruuvi.station.graph.ChartControlElement2
import com.ruuvi.station.graph.ChartsView
import com.ruuvi.station.graph.historyDisplayPeriod
import com.ruuvi.station.nfc.ui.NfcInteractor
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tag.domain.isAir
import com.ruuvi.station.tagdetails.ui.elements.SensorCardLegacy
import com.ruuvi.station.tagsettings.ui.RemoveSensor
import com.ruuvi.station.tagsettings.ui.RemoveSensorViewModel
import com.ruuvi.station.tagsettings.ui.SensorAlertsScreen
import com.ruuvi.station.tagsettings.ui.SensorSettingsRootScreen
import com.ruuvi.station.tagsettings.ui.SensorSettingsRoutes
import com.ruuvi.station.tagsettings.ui.TagSettingsViewModel
import com.ruuvi.station.tagsettings.ui.led_control.LedControlScreen
import com.ruuvi.station.tagsettings.ui.led_control.LedControlViewModel
import com.ruuvi.station.tagsettings.ui.notes.Notes
import com.ruuvi.station.tagsettings.ui.notes.NotesViewModel
import com.ruuvi.station.tagsettings.ui.visible_measurements.VisibleMeasurements
import com.ruuvi.station.tagsettings.ui.visible_measurements.VisibleMeasurementsViewModel
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.util.Period
import com.ruuvi.station.util.ui.RuuviToast
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private const val SETTINGS_NAVIGATION_ANIMATION_MILLIS = 400
private const val DESTINATION_CROSSFADE_MILLIS = 200
private const val BACKGROUND_COLOR_ANIMATION_MILLIS = 300
// Same as the iOS full sensor card background cross dissolve.
internal const val SENSOR_BACKGROUND_CROSSFADE_MILLIS = 300
private const val MINIMUM_CHARTS_BEFORE_SIZE_INCREASE = 3
private val HISTORY_STATUS_BAR_COLOR = Color(0xE6001D1B)

internal data class SensorDetailViewModelProvider(
    val settings: (String) -> TagSettingsViewModel,
    val alerts: (String) -> AlarmItemsViewModel,
    val removeSensor: (String) -> RemoveSensorViewModel,
    val visibleMeasurements: (String) -> VisibleMeasurementsViewModel,
    val ledControl: (String) -> LedControlViewModel,
    val notes: (String) -> NotesViewModel,
)

@Composable
internal fun SensorDetailRoute(
    viewModel: SensorCardViewModel,
    startDestination: SensorDetailStartDestination,
    viewModelProvider: SensorDetailViewModelProvider,
    unitsConverter: UnitsConverter,
    useNewSensorCard: Boolean,
    onFinish: () -> Unit,
) {
    val sensors by viewModel.sensorsFlow.collectAsStateWithLifecycle()
    val selectedSensorId by viewModel.selectedSensor.collectAsStateWithLifecycle()
    val viewPeriod by viewModel.chartViewPeriod.collectAsStateWithLifecycle()
    val syncInProgress by viewModel.syncInProgress.collectAsStateWithLifecycle()
    val historySyncSensorIds by viewModel.historySyncSensorIds.collectAsStateWithLifecycle()
    val showChartStats by viewModel.showChartStats.collectAsStateWithLifecycle()
    val chartSizeLevel by viewModel.chartSizeLevel.collectAsStateWithLifecycle()

    var destination by rememberSaveable { mutableStateOf(startDestination.root) }
    var settingsRoute by rememberSaveable { mutableStateOf(startDestination.settingsRoute) }
    val scaffoldState = rememberScaffoldState()
    val appDarkTheme = isSystemInDarkTheme()
    val useDarkTheme = destination.forcesDarkTheme || appDarkTheme

    fun selectDestination(newDestination: SensorDetailDestination) {
        if (newDestination == destination) return
        settingsRoute = SensorSettingsRoutes.SENSOR_SETTINGS_ROOT
        destination = newDestination
    }

    fun navigateBackFromNestedSettings() {
        if (startDestination.startsInNestedSettings) {
            onFinish()
        } else {
            settingsRoute = SensorSettingsRoutes.SENSOR_SETTINGS_ROOT
        }
    }

    if (sensors.isNotEmpty()) {
        val effectiveSelectedSensorId = selectedSensorId
            ?: viewModel.initialSensorId
            ?: sensors.firstOrNull()?.id

        RuuviTheme(darkTheme = useDarkTheme) {
            SensorDetailScreen(
                sensors = sensors,
                selectedSensorId = effectiveSelectedSensorId,
                destination = destination,
                settingsRoute = settingsRoute,
                scaffoldState = scaffoldState,
                // As on iOS, the spinner stays while the shown sensor's history downloads, also
                // when cached readings already fill its graph.
                syncInProgress = syncInProgress || effectiveSelectedSensorId in historySyncSensorIds,
                showChartStats = showChartStats,
                chartSizeLevel = chartSizeLevel,
                staleTimeoutSeconds = viewModel.sensorDataTimeoutSeconds,
                viewPeriod = viewPeriod,
                unitsConverter = unitsConverter,
                useNewSensorCard = useNewSensorCard,
                useDarkTheme = useDarkTheme,
                appDarkTheme = appDarkTheme,
                viewModel = viewModel,
                viewModelProvider = viewModelProvider,
                onDestinationSelected = ::selectDestination,
                onSettingsRouteSelected = { settingsRoute = it },
                onNestedSettingsBack = ::navigateBackFromNestedSettings,
                onFinish = onFinish,
            )
        }
    }
}

@Composable
private fun SensorDetailScreen(
    sensors: List<RuuviTag>,
    selectedSensorId: String?,
    destination: SensorDetailDestination,
    settingsRoute: String,
    scaffoldState: ScaffoldState,
    syncInProgress: Boolean,
    showChartStats: Boolean,
    chartSizeLevel: Int,
    staleTimeoutSeconds: Long,
    viewPeriod: Period,
    unitsConverter: UnitsConverter,
    useNewSensorCard: Boolean,
    useDarkTheme: Boolean,
    appDarkTheme: Boolean,
    viewModel: SensorCardViewModel,
    viewModelProvider: SensorDetailViewModelProvider,
    onDestinationSelected: (SensorDetailDestination) -> Unit,
    onSettingsRouteSelected: (String) -> Unit,
    onNestedSettingsBack: () -> Unit,
    onFinish: () -> Unit,
) {
    val sensorIds = remember(sensors) { sensors.map(RuuviTag::id) }
    val initialSensorId = rememberSaveable { selectedSensorId.orEmpty() }
    val initialPage = remember(initialSensorId, sensorIds) {
        sensorIds.indexOf(initialSensorId).takeIf { it >= 0 } ?: 0
    }
    val pagerState = key(initialSensorId) {
        rememberPagerState(initialPage = initialPage) { sensors.size }
    }
    val currentSensor = sensors.getOrNull(pagerState.currentPage)
    val latestSensorIds by rememberUpdatedState(sensorIds)
    val nestedSettings = destination == SensorDetailDestination.SETTINGS &&
            settingsRoute != SensorSettingsRoutes.SENSOR_SETTINGS_ROOT
    // Keep the sensor backdrop stable while nested settings slide over it.
    val useSensorBackground = destination.usesSensorBackground
    val saveableStateHolder = rememberSaveableStateHolder()
    val coroutineScope = rememberCoroutineScope()
    val reverseTitleSwipeDirection = LocalLayoutDirection.current == LayoutDirection.Rtl
    val titlePagerDraggableState = remember(pagerState) {
        PagerTitleDraggableState(pagerState)
    }
    val pagerFlingBehavior = PagerDefaults.flingBehavior(state = pagerState)
    val titlePagePosition = pagerState.currentPage + pagerState.currentPageOffsetFraction
    val context = LocalContext.current
    val staleToastMessage = stringResource(R.string.sensor_measurements_outdated)

    fun showStaleToast() {
        if (RuuviToast.isShowing(staleToastMessage)) return
        // About this sensor view only, so it stays here rather than following the user.
        RuuviToast.show(context, staleToastMessage, followToNextScreen = false)
    }

    fun dismissStaleToast() {
        RuuviToast.cancel(staleToastMessage)
    }

    // Match the activity transition used by Share Sensor (@anim/enter_right, exit_left).
    val settingsNavigationEasing = remember {
        val interpolator = AccelerateDecelerateInterpolator()
        Easing { fraction -> interpolator.getInterpolation(fraction) }
    }

    LaunchedEffect(selectedSensorId, sensorIds) {
        val selectedPage = sensorIds.indexOf(selectedSensorId)
        if (selectedPage >= 0 && selectedPage != pagerState.currentPage) {
            pagerState.scrollToPage(selectedPage)
        } else if (selectedPage < 0) {
            sensorIds.getOrNull(pagerState.currentPage)
                ?.let(viewModel::saveSelected)
        }
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { page ->
                latestSensorIds.getOrNull(page)?.let(viewModel::saveSelected)
            }
    }

    LaunchedEffect(currentSensor?.id, destination) {
        dismissStaleToast()
    }
    // Also hide it when leaving sensor details with Back or Home.
    HideToastWhenScreenStopsEffect(staleToastMessage)

    BackHandler(enabled = nestedSettings) {
        onNestedSettingsBack()
    }

    SensorDetailSystemBars(
        useTransparentStatusBar = useSensorBackground && !nestedSettings,
        useDarkTheme = if (nestedSettings) appDarkTheme else useDarkTheme,
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                if (useSensorBackground) {
                    if (destination.forcesDarkTheme) {
                        RuuviStationTheme.colors.background
                    } else {
                        DefaultSensorBackgroundDark
                    }
                } else {
                    RuuviStationTheme.colors.background
                },
            ),
    ) {
        SensorDetailBackground(
            // Like iOS, the background follows the page the swipe settles on, not the page that
            // is more than half visible, so it fades once instead of switching mid-drag.
            sensor = sensors.getOrNull(pagerState.settledPage),
            neighbours = listOfNotNull(
                sensors.getOrNull(pagerState.settledPage - 1),
                sensors.getOrNull(pagerState.settledPage + 1),
            ),
            destination = destination,
            enabled = useSensorBackground,
        )

        NfcInteractor(
            addSensor = viewModel::addSensor,
            getNfcScanResponse = viewModel::getNfcScanResponse,
        )

        AnimatedContent(
            targetState = settingsRoute,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                val animationSpec = tween<IntOffset>(
                    durationMillis = SETTINGS_NAVIGATION_ANIMATION_MILLIS,
                    easing = settingsNavigationEasing,
                )
                if (targetState == SensorSettingsRoutes.SENSOR_SETTINGS_ROOT) {
                    (slideInHorizontally(animationSpec) { -it } togetherWith
                            slideOutHorizontally(animationSpec) { it }).apply {
                        targetContentZIndex = -1f
                    }
                } else {
                    (slideInHorizontally(animationSpec) { it } togetherWith
                            slideOutHorizontally(animationSpec) { -it }).apply {
                        targetContentZIndex = 1f
                    }
                }
            },
            label = "sensor settings navigation",
        ) { visibleSettingsRoute ->
            val visibleNestedSettings = destination == SensorDetailDestination.SETTINGS &&
                    visibleSettingsRoute != SensorSettingsRoutes.SENSOR_SETTINGS_ROOT
            val visibleUseSensorBackground = useSensorBackground && !visibleNestedSettings

            SensorDetailContentTheme(
                nestedSettings = visibleNestedSettings,
                appDarkTheme = appDarkTheme,
                rootDarkTheme = useDarkTheme,
            ) {
                val contentBackgroundColor = if (visibleNestedSettings) {
                    RuuviStationTheme.colors.background
                } else {
                    Color.Transparent
                }
                val useStandaloneSettingsSafeArea = visibleNestedSettings &&
                        (visibleSettingsRoute == SensorSettingsRoutes.VISIBLE_MEASUREMENTS ||
                                visibleSettingsRoute == SensorSettingsRoutes.LED_CONTROL ||
                                visibleSettingsRoute == SensorSettingsRoutes.NOTES)
                val horizontalSystemBarBackgroundColor = if (useStandaloneSettingsSafeArea) {
                    RuuviStationTheme.colors.systemBars
                } else {
                    Color.Transparent
                }
                val horizontalInsets = if (useStandaloneSettingsSafeArea) {
                    WindowInsets.safeDrawing
                } else {
                    WindowInsets.navigationBars
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(horizontalSystemBarBackgroundColor)
                        .windowInsetsPadding(
                            horizontalInsets.only(WindowInsetsSides.Horizontal),
                        )
                        .background(contentBackgroundColor)
                        .then(
                            if (
                                (destination == SensorDetailDestination.SETTINGS &&
                                        (!visibleNestedSettings ||
                                                visibleSettingsRoute == SensorSettingsRoutes.VISIBLE_MEASUREMENTS)) ||
                                destination == SensorDetailDestination.ALERTS
                            ) {
                                Modifier
                            } else {
                                Modifier.windowInsetsPadding(
                                    WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
                                )
                            },
                        ),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsTopHeight(WindowInsets.statusBars)
                            .background(
                                if (visibleNestedSettings) {
                                    RuuviStationTheme.colors.systemBars
                                } else {
                                    Color.Transparent
                                },
                            ),
                    )

                    if (visibleNestedSettings) {
                        RuuviTopAppBar(
                            title = SensorSettingsRoutes.getTitleByRoute(
                                context,
                                visibleSettingsRoute
                            ),
                            navigationAction = onNestedSettingsBack,
                        )
                    } else {
                        SensorDetailTopAppBar(
                            destination = destination,
                            syncInProgress = syncInProgress,
                            alarmStatus = currentSensor?.alarmSensorStatus
                                ?: AlarmSensorStatus.NoAlarms,
                            useOpaqueBackground = !visibleUseSensorBackground,
                            onBack = onFinish,
                            onDestinationSelected = onDestinationSelected,
                        )
                    }

                    if (!visibleNestedSettings && currentSensor != null) {
                        SensorDetailTitle(
                            sensors = sensors,
                            pagePosition = titlePagePosition,
                            subtitle = destination.subtitleRes?.let { stringResource(id = it) },
                            canSelectPrevious = pagerState.canScrollBackward,
                            canSelectNext = pagerState.canScrollForward,
                            onSelectPrevious = {
                                coroutineScope.launch {
                                    pagerState.selectSensorPage(
                                        page = pagerState.currentPage - 1,
                                        destination = destination,
                                    )
                                }
                            },
                            onSelectNext = {
                                coroutineScope.launch {
                                    pagerState.selectSensorPage(
                                        page = pagerState.currentPage + 1,
                                        destination = destination,
                                    )
                                }
                            },
                            modifier = if (visibleUseSensorBackground) {
                                Modifier
                            } else {
                                Modifier.background(RuuviStationTheme.colors.topBar)
                            },
                            swipeModifier = if (
                                destination.allowsTitleSensorSwipe && sensors.size > 1
                            ) {
                                Modifier.draggable(
                                    state = titlePagerDraggableState,
                                    orientation = Orientation.Horizontal,
                                    reverseDirection = reverseTitleSwipeDirection,
                                    onDragStopped = { velocity ->
                                        pagerState.scroll {
                                            with(pagerFlingBehavior) {
                                                performFling(-velocity)
                                            }
                                        }
                                    },
                                )
                            } else {
                                Modifier
                            },
                        )
                    }

                    if (visibleNestedSettings && currentSensor != null) {
                        key(currentSensor.id, visibleSettingsRoute) {
                            saveableStateHolder.SaveableStateProvider(
                                "${currentSensor.id}:$visibleSettingsRoute",
                            ) {
                                SensorSettingsNestedScreen(
                                    sensorId = currentSensor.id,
                                    route = visibleSettingsRoute,
                                    scaffoldState = scaffoldState,
                                    viewModelProvider = viewModelProvider,
                                    onSettingsRouteSelected = onSettingsRouteSelected,
                                    onFinish = onFinish,
                                )
                            }
                        }
                    } else {
                        SensorRootPager(
                            modifier = Modifier.weight(1f),
                            sensors = sensors,
                            currentSensorId = currentSensor?.id,
                            destination = destination,
                            pagerState = pagerState,
                            scaffoldState = scaffoldState,
                            showChartStats = showChartStats,
                            chartSizeLevel = chartSizeLevel,
                            viewPeriod = viewPeriod,
                            unitsConverter = unitsConverter,
                            useNewSensorCard = useNewSensorCard,
                            viewModel = viewModel,
                            viewModelProvider = viewModelProvider,
                            saveableStateHolder = saveableStateHolder,
                            onDestinationSelected = onDestinationSelected,
                            onSettingsRouteSelected = onSettingsRouteSelected,
                        )

                        if (destination.showsSensorFooter && currentSensor != null) {
                            SensorCardBottom(
                                sensor = currentSensor,
                                staleTimeoutSeconds = staleTimeoutSeconds,
                                useDarkBackground = useSensorBackground,
                                modifier = Modifier.heightIn(min = 44.dp),
                                onShowStaleToast = ::showStaleToast,
                                onDismissStaleToast = ::dismissStaleToast,
                            )
                        }
                    }
                }
            }
        }
    }
}

private suspend fun PagerState.selectSensorPage(
    page: Int,
    destination: SensorDetailDestination,
) {
    if (page !in 0 until pageCount) return

    if (destination.allowsBodySensorSwipe) {
        animateScrollToPage(page)
    } else {
        scrollToPage(page)
    }
}

private class PagerTitleDraggableState(
    private val pagerState: PagerState,
) : DraggableState {
    override suspend fun drag(
        dragPriority: MutatePriority,
        block: suspend DragScope.() -> Unit,
    ) {
        pagerState.scroll(dragPriority) {
            val pagerScrollScope = this
            block(
                object : DragScope {
                    override fun dragBy(pixels: Float) {
                        pagerScrollScope.scrollBy(-pixels)
                    }
                },
            )
        }
    }

    override fun dispatchRawDelta(delta: Float) {
        pagerState.dispatchRawDelta(-delta)
    }
}

@Composable
private fun SensorRootPager(
    modifier: Modifier = Modifier,
    sensors: List<RuuviTag>,
    currentSensorId: String?,
    destination: SensorDetailDestination,
    pagerState: PagerState,
    scaffoldState: ScaffoldState,
    showChartStats: Boolean,
    chartSizeLevel: Int,
    viewPeriod: Period,
    unitsConverter: UnitsConverter,
    useNewSensorCard: Boolean,
    viewModel: SensorCardViewModel,
    viewModelProvider: SensorDetailViewModelProvider,
    saveableStateHolder: SaveableStateHolder,
    onDestinationSelected: (SensorDetailDestination) -> Unit,
    onSettingsRouteSelected: (String) -> Unit,
) {
    val systemDarkTheme = isSystemInDarkTheme()

    HorizontalPager(
        modifier = modifier
            .fillMaxSize(),
        state = pagerState,
        key = { page -> sensors[page].id },
        userScrollEnabled = destination.allowsBodySensorSwipe,
    ) { page ->
        sensors.getOrNull(page)?.let { sensor ->
            Crossfade(
                targetState = destination,
                modifier = Modifier.fillMaxSize(),
                animationSpec = tween(durationMillis = DESTINATION_CROSSFADE_MILLIS),
                label = "sensor detail destination",
            ) { visibleDestination ->
                RuuviTheme(darkTheme = visibleDestination.forcesDarkTheme || systemDarkTheme) {
                    key(sensor.id, visibleDestination) {
                        saveableStateHolder.SaveableStateProvider("${sensor.id}:$visibleDestination") {
                            SensorDestinationContent(
                                sensor = sensor,
                                selected = currentSensorId == sensor.id,
                                destination = visibleDestination,
                                scaffoldState = scaffoldState,
                                showChartStats = showChartStats,
                                chartSizeLevel = chartSizeLevel,
                                viewPeriod = viewPeriod,
                                unitsConverter = unitsConverter,
                                useNewSensorCard = useNewSensorCard,
                                viewModel = viewModel,
                                viewModelProvider = viewModelProvider,
                                onDestinationSelected = onDestinationSelected,
                                onSettingsRouteSelected = onSettingsRouteSelected,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SensorDestinationContent(
    sensor: RuuviTag,
    selected: Boolean,
    destination: SensorDetailDestination,
    scaffoldState: ScaffoldState,
    showChartStats: Boolean,
    chartSizeLevel: Int,
    viewPeriod: Period,
    unitsConverter: UnitsConverter,
    useNewSensorCard: Boolean,
    viewModel: SensorCardViewModel,
    viewModelProvider: SensorDetailViewModelProvider,
    onDestinationSelected: (SensorDetailDestination) -> Unit,
    onSettingsRouteSelected: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        when (destination) {
            SensorDetailDestination.CARD -> {
                if (useNewSensorCard) {
                    SensorCard(
                        sensor = sensor,
                        modifier = Modifier.weight(1f),
                        getChartData = viewModel::getChartData,
                        scrollToChart = { unitType ->
                            onDestinationSelected(SensorDetailDestination.HISTORY)
                            viewModel.scrollToChart(unitType)
                        },
                    )
                } else {
                    SensorCardLegacy(
                        sensor = sensor,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            SensorDetailDestination.HISTORY -> SensorHistoryContent(
                sensor = sensor,
                selected = selected,
                showChartStats = showChartStats,
                chartSizeLevel = chartSizeLevel,
                viewPeriod = viewPeriod,
                unitsConverter = unitsConverter,
                viewModel = viewModel,
            )

            SensorDetailDestination.ALERTS -> Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(RuuviStationTheme.colors.background),
            ) {
                SensorAlertsScreen(
                    scaffoldState = scaffoldState,
                    viewModel = viewModelProvider.alerts(sensor.id),
                )
            }

            SensorDetailDestination.SETTINGS -> Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(RuuviStationTheme.colors.background),
            ) {
                SensorSettingsRootScreen(
                    scaffoldState = scaffoldState,
                    viewModel = viewModelProvider.settings(sensor.id),
                    onNavigate = onSettingsRouteSelected,
                    onAlertsClick = {
                        onDestinationSelected(SensorDetailDestination.ALERTS)
                    },
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.SensorHistoryContent(
    sensor: RuuviTag,
    selected: Boolean,
    showChartStats: Boolean,
    chartSizeLevel: Int,
    viewPeriod: Period,
    unitsConverter: UnitsConverter,
    viewModel: SensorCardViewModel,
) {
    var chartCount by remember(sensor.id) { mutableIntStateOf(0) }
    val hideIncreaseChartSize = chartCount < MINIMUM_CHARTS_BEFORE_SIZE_INCREASE

    val lifecycleOwner = LocalLifecycleOwner.current
    val longerHistory = viewModel.usesLongerHistory(sensor)
    val historyAllowances by viewModel.historyAllowances.collectAsStateWithLifecycle()
    // Until this sensor's own plan is known it offers no cloud durations, never another sensor's.
    val historyDays = historyAllowances[sensor.id] ?: 0
    val historyState by viewModel.historyState.collectAsStateWithLifecycle()
    val historySetupError by viewModel.historySetupError.collectAsStateWithLifecycle()
    val historyCustom by viewModel.customHistorySelection.collectAsStateWithLifecycle()
    val exporting by viewModel.historyExporting.collectAsStateWithLifecycle()
    // One instance per input: an unequal Period would refit every chart on each recomposition.
    val shownPeriod = remember(viewPeriod, longerHistory, historyDays) {
        historyDisplayPeriod(viewPeriod, longerHistory, historyDays)
    }
    LaunchedEffect(sensor.id, selected, longerHistory, lifecycleOwner) {
        if (selected && longerHistory) lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.observeLongerHistory(sensor.id)
        }
    }


    LaunchedEffect(sensor.id, selected) {
        if (selected) {
            delay(250)
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                viewModel.autoSyncGattHistory(sensor, selected)
            }
        }
    }

    // As on iOS: cloud history is downloaded when the graph opens, when another sensor's graph is
    // swiped to, and when the app comes back to the foreground with the graph open.
    LaunchedEffect(sensor.id, selected, longerHistory, lifecycleOwner) {
        // The progressive graph owns its download and cache. Keep main's on-demand
        // loader for the legacy graph, without starting both for the same screen.
        if (selected && !longerHistory) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.syncCloudHistory(sensor.id).collect()
            }
        }
    }

    ChartControlElement2(
        sensorId = sensor.id,
        showChartStats = showChartStats,
        viewPeriod = shownPeriod,
        syncStatus = viewModel.getGattEvents(sensor.id),
        disconnectGattAction = viewModel::disconnectGatt,
        shouldSkipGattSyncDialog = viewModel::shouldSkipGattSyncDialog,
        syncGatt = viewModel::syncGatt,
        setViewPeriod = viewModel::setViewPeriod,
        exportToCsv = viewModel::exportToCsv,
        exportToXlsx = viewModel::exportToXlsx,
        removeTagData = viewModel::removeTagData,
        refreshStatus = viewModel::refreshStatus,
        dontShowGattSyncDescription = viewModel::dontShowGattSyncDescription,
        changeShowStats = viewModel::changeShowChartStats,
        chartSizeLevel = chartSizeLevel,
        hideIncreaseChartSize = hideIncreaseChartSize,
        increaseChartSize = viewModel::increaseChartSize,
        decreaseChartSize = viewModel::decreaseChartSize,
        historyEnabled = longerHistory && historyDays > 0,
        historyDays = historyDays,
        historyPresets = viewModel.useHistoryDurationPresets(),
        historyCustom = historyCustom,
        historyTimeline = historyState.timeline.takeIf { historyState.sensor == sensor.id },
        historySelect = viewModel::selectCustomHistory,
        historyNow = viewModel::historyNowMillis,
        exporting = exporting,
        historyProgress = historyState.progress.takeIf { longerHistory && historyState.sensor == sensor.id },
    )

    // Pager neighbors are composed too. Their dialogs must never use the active sensor's error.
    if (selected) key(sensor.id) {
        val cloudHistoryStatus = longerHistory && (historyDays > 0 || historySetupError == sensor.id)
        HistoryStatus(
            failed = cloudHistoryStatus && (historySetupError == sensor.id || historyState.failureFor(sensor.id)),
            exporting = exporting,
            // The dates this sensor really shows: a selection is clipped to its plan.
            custom = historyCustom?.let { historyState.timeline.takeIf { historyState.sensor == sensor.id } ?: it }
                .takeIf { cloudHistoryStatus },
            retry = viewModel::retryLongerHistory,
            cancel = viewModel::cancelHistoryExport)
    }

    ChartsView(
        modifier = Modifier.weight(1f),
        sensor = sensor,
        unitsConverter = unitsConverter,
        graphDrawDots = viewModel.graphDrawDots,
        selected = selected,
        viewPeriod = shownPeriod,
        chartCleared = viewModel.getChartCleared(sensor.id),
        showChartStats = showChartStats,
        historyUpdater = viewModel::historyUpdater,
        chartSizeLevel = chartSizeLevel,
        scrollToChartEvent = viewModel.scrollToChartEvent,
        onChartCountChanged = { count -> chartCount = count },
    )
}

@Composable
private fun SensorSettingsNestedScreen(
    sensorId: String,
    route: String,
    scaffoldState: ScaffoldState,
    viewModelProvider: SensorDetailViewModelProvider,
    onSettingsRouteSelected: (String) -> Unit,
    onFinish: () -> Unit,
) {
    when (route) {
        SensorSettingsRoutes.SENSOR_REMOVE -> RemoveSensor(
            scaffoldState = scaffoldState,
            viewModel = viewModelProvider.removeSensor(sensorId),
            onRemoved = onFinish,
        )

        SensorSettingsRoutes.VISIBLE_MEASUREMENTS -> {
            val viewModel = viewModelProvider.visibleMeasurements(sensorId)
            val useDefault by viewModel.useDefaultOrder.collectAsStateWithLifecycle()
            val sensorState by viewModel.sensorState.collectAsStateWithLifecycle()
            val selected by viewModel.selected.collectAsStateWithLifecycle()
            val possibleOptions by viewModel.possibleOptions.collectAsStateWithLifecycle()

            VisibleMeasurements(
                useDefault = useDefault,
                sensorState = sensorState,
                dashboardType = viewModel.dashBoardType,
                onAction = viewModel::onAction,
                effects = viewModel.effects,
                getUnitName = viewModel::getUnitName,
                getDefaultImageResource = viewModel::getDefaultImageResource,
                selected = selected,
                allOptions = possibleOptions,
            )
        }

        SensorSettingsRoutes.LED_CONTROL -> LedControlScreen(
            viewModel = viewModelProvider.ledControl(sensorId),
        )

        SensorSettingsRoutes.NOTES -> {
            val viewModel = viewModelProvider.notes(sensorId)
            val note by viewModel.note.collectAsStateWithLifecycle()
            Notes(
                scaffoldState = scaffoldState,
                note = note,
                onAction = viewModel::onAction,
                effects = viewModel.effects,
                uiEvent = viewModel.uiEvent,
                onNavigateBack = {
                    onSettingsRouteSelected(SensorSettingsRoutes.SENSOR_SETTINGS_ROOT)
                },
            )
        }
    }
}

@Composable
private fun SensorDetailBackground(
    sensor: RuuviTag?,
    neighbours: List<RuuviTag>,
    destination: SensorDetailDestination,
    enabled: Boolean,
) {
    if (!enabled) return

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // The card and the preload decode at this size, so the preloaded bitmap is reusable.
        val imageSize = IntSize(constraints.maxWidth, constraints.maxHeight)
        if (!constraints.hasBoundedWidth || !constraints.hasBoundedHeight ||
            imageSize.width <= 0 || imageSize.height <= 0
        ) return@BoxWithConstraints

        PreloadSensorBackgrounds(neighbours, imageSize)

        SensorBackgroundLayers(target = sensorBackground(sensor))
    }

    val overlayColor by animateColorAsState(
        targetValue = when (destination) {
            SensorDetailDestination.CARD -> Color.Transparent
            SensorDetailDestination.HISTORY -> HISTORY_STATUS_BAR_COLOR
            SensorDetailDestination.ALERTS,
            SensorDetailDestination.SETTINGS -> Titan70
        },
        animationSpec = tween(durationMillis = BACKGROUND_COLOR_ANIMATION_MILLIS),
        label = "sensor detail background overlay",
    )
    if (overlayColor != Color.Transparent) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(overlayColor),
        )
    }
}

@Composable
internal fun SensorDetailContentTheme(
    nestedSettings: Boolean,
    appDarkTheme: Boolean,
    rootDarkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    RuuviTheme(
        darkTheme = if (nestedSettings) appDarkTheme else rootDarkTheme,
        content = content,
    )
}

@Composable
internal fun SensorDetailSystemBars(
    useTransparentStatusBar: Boolean,
    useDarkTheme: Boolean,
) {
    val context = LocalContext.current
    val transparentColor = Color.Transparent.toArgb()

    SideEffect {
        val activity = context as? ComponentActivity ?: return@SideEffect
        activity.enableEdgeToEdge(
            statusBarStyle = if (useTransparentStatusBar || useDarkTheme) {
                SystemBarStyle.dark(transparentColor)
            } else {
                SystemBarStyle.light(transparentColor, transparentColor)
            },
            navigationBarStyle = if (useTransparentStatusBar || useDarkTheme) {
                SystemBarStyle.dark(transparentColor)
            } else {
                SystemBarStyle.light(transparentColor, transparentColor)
            },
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.window.isNavigationBarContrastEnforced = false
        }
    }
}

private class SensorBackgroundLayer(val id: Long, val background: SensorBackground, alpha: Float) {
    val alpha = Animatable(alpha)
    var loaded by mutableStateOf(false)
}

/**
 * Stacks the sensor backgrounds so a new photo fades in over the old one, which stays fully
 * visible underneath and is removed once the fade finishes. Fading both photos would let the dark
 * backdrop show through mid-fade.
 *
 * The fade starts only after the new photo has loaded: fading in a layer that is still empty
 * would just fade in nothing and then pop the photo in. Sensors sharing the same background
 * don't fade at all.
 */
@Composable
private fun SensorBackgroundLayers(target: SensorBackground) {
    var nextId by remember { mutableLongStateOf(1L) }
    val layers = remember { mutableStateListOf(SensorBackgroundLayer(0L, target, alpha = 1f)) }

    LaunchedEffect(target) {
        if (layers.last().background != target) {
            layers += SensorBackgroundLayer(nextId++, target, alpha = 0f)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        layers.forEach { layer ->
            key(layer.id) {
                SensorCardBackgroundImage(
                    userBackground = layer.background.userBackground,
                    defaultBackground = layer.background.defaultBackground,
                    modifier = Modifier.graphicsLayer { alpha = layer.alpha.value },
                    onLoaded = { layer.loaded = true },
                )
                LaunchedEffect(Unit) {
                    if (layer.alpha.value < 1f) {
                        snapshotFlow { layer.loaded }.first { it }
                        layer.alpha.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = SENSOR_BACKGROUND_CROSSFADE_MILLIS),
                        )
                    }
                    // This layer now fully covers the ones below it.
                    val index = layers.indexOf(layer)
                    if (index > 0) layers.removeRange(0, index)
                }
            }
        }
    }
}

internal data class SensorBackground(
    val userBackground: Uri?,
    @DrawableRes val defaultBackground: Int,
)

internal fun sensorBackground(sensor: RuuviTag?): SensorBackground {
    val userBackground = sensor
        ?.userBackground
        ?.takeIf(String::isNotBlank)
        ?.let(Uri::parse)
        ?.takeIf { !it.path.isNullOrBlank() }
    return SensorBackground(
        userBackground = userBackground,
        // The drawable is unused when a custom photo is present. Keep the transition key stable.
        defaultBackground = if (userBackground == null && sensor?.isAir() == true) {
            R.drawable.new_bg_air
        } else {
            R.drawable.new_bg2
        },
    )
}

/**
 * Loads the backgrounds of the neighbouring sensors into Coil's memory cache, so the next
 * cross-fade starts from a ready image instead of fading through an empty frame.
 */
@Composable
private fun PreloadSensorBackgrounds(sensors: List<RuuviTag>, size: IntSize) {
    val context = LocalContext.current
    val backgrounds = remember(sensors) { sensors.map(::sensorBackground).distinct() }
    LaunchedEffect(backgrounds, size) {
        backgrounds.forEach { background ->
            context.imageLoader.enqueue(
                sensorBackgroundRequest(
                    context = context,
                    userBackground = background.userBackground,
                    defaultBackground = background.defaultBackground,
                    size = size,
                )
            )
        }
    }
}
