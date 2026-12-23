package com.ruuvi.station.tagdetails.ui

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.core.app.TaskStackBuilder
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.request.ImageRequest
import com.ruuvi.station.R
import com.ruuvi.station.alarm.ui.AlarmItemsViewModel
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.app.ui.components.limitScaleTo
import com.ruuvi.station.app.ui.components.modifier.fadingEdge
import com.ruuvi.station.app.ui.components.SensorBackgroundImage
import com.ruuvi.station.app.ui.components.backgroundImageRequest
import com.ruuvi.station.app.ui.components.SensorBackgroundOverlay
import com.ruuvi.station.app.ui.components.scaleUpTo
import com.ruuvi.station.app.ui.theme.*
import com.ruuvi.station.dashboard.DashboardTapAction
import com.ruuvi.station.dashboard.ui.DashboardActivity
import com.ruuvi.station.feature.data.FeatureFlag
import com.ruuvi.station.feature.domain.RuntimeBehavior
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tag.domain.UpdateSource
import com.ruuvi.station.tag.domain.isLowBattery
import com.ruuvi.station.tag.domain.isMeasurementStale
import com.ruuvi.station.tag.domain.isCloudOfflineAlertTriggered
import com.ruuvi.station.tag.domain.shouldShowCloudOfflineWarningIcon
import com.ruuvi.station.tagdetails.ui.elements.BigValueDisplay
import com.ruuvi.station.tagdetails.ui.elements.CircularAQIDisplay
import com.ruuvi.station.tagdetails.ui.elements.SensorValueItem
import com.ruuvi.station.tagdetails.ui.elements.CircularIndexDisplay
import com.ruuvi.station.tagdetails.ui.popup.SensorValueBottomSheet
import com.ruuvi.station.units.model.mouldRiskPresentation
import com.ruuvi.station.units.model.mouldRiskPresentationOrNull
import com.ruuvi.station.tagsettings.di.RemoveSensorViewModelArgs
import com.ruuvi.station.tagsettings.di.TagSettingsViewModelArgs
import com.ruuvi.station.tagsettings.ui.RemoveSensorViewModel
import com.ruuvi.station.tagsettings.ui.TagSettingsViewModel
import com.ruuvi.station.tagsettings.ui.led_control.LedControlViewModel
import com.ruuvi.station.tagsettings.ui.notes.NotesViewModel
import com.ruuvi.station.tagsettings.ui.visible_measurements.VisibleMeasurementsViewModel
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.EnvironmentValue
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.util.base.NfcActivity
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.android.closestDI
import com.ruuvi.station.util.extensions.*
import com.ruuvi.station.util.ui.pxToDp
import com.ruuvi.station.vico.model.ChartData
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import org.kodein.di.instance
import org.kodein.di.direct
import org.kodein.di.factory
import timber.log.Timber

private const val MAXIMUM_FONT_SCALE = 1.5f
private const val TABLET_MINIMUM_WIDTH_DP = 600
private const val TABLET_LANDSCAPE_COLUMNS = 4
private const val TABLET_COLUMNS = 3
private const val LANDSCAPE_COLUMNS = 3
private const val PHONE_COLUMNS = 2
private val SENSOR_VALUE_ITEM_SPACING = 6.dp
private val PAGE_INDICATOR_WIDTH = 4.dp
private const val SENSOR_STATUS_REFRESH_DELAY_MILLIS = 500L

class SensorCardActivity : NfcActivity(), DIAware {


    override val di: DI by closestDI()

    private val unitsConverter: UnitsConverter by instance()
    private val runtimeBehavior: RuntimeBehavior by instance()
    private val preferences: PreferencesRepository by instance()

    private val requestedOpenType: SensorCardOpenType by lazy(LazyThreadSafetyMode.NONE) {
        IntentCompat.getSerializableExtra(
            intent,
            ARGUMENT_OPEN_TYPE,
            SensorCardOpenType::class.java,
        ) ?: SensorCardOpenType.DEFAULT
    }

    private val startDestination: SensorDetailStartDestination by lazy(LazyThreadSafetyMode.NONE) {
        requestedOpenType.resolveStartDestination(
            defaultShowsHistory = preferences.getDashboardTapAction() == DashboardTapAction.SHOW_CHART,
        )
    }

    private inline fun <reified TViewModel : ViewModel, reified TArgument : Any> keyedViewModel(
        key: String,
        argument: TArgument,
    ): TViewModel = ViewModelProvider(
        this,
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                di.direct.factory<TArgument, TViewModel>().invoke(argument) as T
        }
    )[key, TViewModel::class.java]

    private fun tagSettingsViewModel(sensorId: String): TagSettingsViewModel = keyedViewModel(
        key = "sensor-settings:$sensorId",
        argument = TagSettingsViewModelArgs(
            tagId = sensorId,
            newSensor = intent.getBooleanExtra(ARGUMENT_NEW_SENSOR, false) &&
                    sensorId == intent.getStringExtra(ARGUMENT_SENSOR_ID),
            openRemove = false,
        )
    )

    private fun alarmsViewModel(sensorId: String): AlarmItemsViewModel = keyedViewModel(
        key = "sensor-alerts:$sensorId",
        argument = sensorId,
    )

    private fun removeSensorViewModel(sensorId: String): RemoveSensorViewModel = keyedViewModel(
        key = "sensor-remove:$sensorId",
        argument = RemoveSensorViewModelArgs(sensorId),
    )

    private fun visibleMeasurementsViewModel(sensorId: String): VisibleMeasurementsViewModel =
        keyedViewModel(
            key = "visible-measurements:$sensorId",
            argument = sensorId,
        )

    private fun ledControlViewModel(sensorId: String): LedControlViewModel = keyedViewModel(
        key = "led-control:$sensorId",
        argument = sensorId,
    )

    private fun notesViewModel(sensorId: String): NotesViewModel = keyedViewModel(
        key = "notes:$sensorId",
        argument = sensorId,
    )

    private val detailViewModelProvider by lazy(LazyThreadSafetyMode.NONE) {
        SensorDetailViewModelProvider(
            settings = ::tagSettingsViewModel,
            alerts = ::alarmsViewModel,
            removeSensor = ::removeSensorViewModel,
            visibleMeasurements = ::visibleMeasurementsViewModel,
            ledControl = ::ledControlViewModel,
            notes = ::notesViewModel,
        )
    }

    private val viewModel: SensorCardViewModel by viewModel {
        SensorCardViewModelArguments(
            sensorId = intent.getStringExtra(ARGUMENT_SENSOR_ID),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        setContent {
            RuuviTheme {
                SensorDetailRoute(
                    viewModel = viewModel,
                    startDestination = startDestination,
                    viewModelProvider = detailViewModelProvider,
                    unitsConverter = unitsConverter,
                    useNewSensorCard = runtimeBehavior.isFeatureEnabled(FeatureFlag.NEW_SENSOR_CARD),
                    onFinish = ::finish,
                )
            }
        }
    }

    companion object {
        const val ARGUMENT_SENSOR_ID = "ARGUMENT_SENSOR_ID"
        const val ARGUMENT_OPEN_TYPE = "ARGUMENT_OPEN_TYPE"
        const val ARGUMENT_NEW_SENSOR = "ARGUMENT_NEW_SENSOR"

        fun start(
            context: Context,
            sensorId: String,
            openType: SensorCardOpenType = SensorCardOpenType.DEFAULT
        ) {
            context.startActivity(createIntent(context, sensorId, openType))
        }

        fun startAfterAddingNewSensor(context: Context, sensorId: String?) {
            createDashboardStack(
                context = context,
                detailIntent = createIntent(
                    context = context,
                    sensorId = sensorId,
                    openType = SensorCardOpenType.SETTINGS,
                    newSensor = true,
                ),
            ).startActivities()
        }

        fun startToRemove(context: Context, sensorId: String?) {
            start(context, requireNotNull(sensorId), SensorCardOpenType.REMOVE)
        }

        fun startWithDashboard(
            context: Context,
            sensorId: String,
            openType: SensorCardOpenType = SensorCardOpenType.DEFAULT
        ) {
            createDashboardStack(
                context = context,
                detailIntent = createIntent(context, sensorId, openType),
            ).startActivities()
        }

        fun createPendingIntent(
            context: Context,
            sensorId: String,
            requestCode: Int,
            openType: SensorCardOpenType = SensorCardOpenType.DEFAULT
        ): PendingIntent? = createPendingIntent(
            context = context,
            sensorId = sensorId,
            requestCode = requestCode,
            openType = openType,
            identity = null
        )

        fun createWidgetPendingIntent(
            context: Context,
            sensorId: String,
            appWidgetId: Int
        ): PendingIntent? = createPendingIntent(
            context = context,
            sensorId = sensorId,
            requestCode = appWidgetId,
            openType = SensorCardOpenType.DEFAULT,
            identity = Uri.Builder()
                .scheme("ruuvi-station")
                .authority("widget")
                .appendPath(appWidgetId.toString())
                .appendPath(sensorId)
                .build()
        )

        private fun createPendingIntent(
            context: Context,
            sensorId: String,
            requestCode: Int,
            openType: SensorCardOpenType,
            identity: Uri?
        ): PendingIntent? {
            return createDashboardStack(
                context = context,
                detailIntent = createIntent(context, sensorId, openType).apply {
                    data = identity
                },
            )
                .getPendingIntent(
                    requestCode,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
        }

        private fun createIntent(
            context: Context,
            sensorId: String?,
            openType: SensorCardOpenType,
            newSensor: Boolean = false,
        ) = Intent(context, SensorCardActivity::class.java).apply {
            putExtra(ARGUMENT_SENSOR_ID, sensorId)
            putExtra(ARGUMENT_OPEN_TYPE, openType)
            putExtra(ARGUMENT_NEW_SENSOR, newSensor)
        }

        private fun createDashboardStack(
            context: Context,
            detailIntent: Intent,
        ): TaskStackBuilder = TaskStackBuilder.create(context)
            .addNextIntent(Intent(context, DashboardActivity::class.java))
            .addNextIntent(detailIntent)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SensorCard(
    modifier: Modifier = Modifier,
    sensor: RuuviTag,
    getChartData: (String, UnitType, Int) -> Flow<ChartData>,
    scrollToChart: (UnitType) -> Unit
) {
    var showBottomSheet by remember { mutableStateOf(false) }
    var sheetUnitType by remember(sensor.id) { mutableStateOf<UnitType?>(null) }
    val itemHeight = 48.dp.scaleUpTo(MAXIMUM_FONT_SCALE)
    val scrollState = rememberScrollState()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val isTablet = configuration.smallestScreenWidthDp >= TABLET_MINIMUM_WIDTH_DP
    val columnCount = when {
        isTablet && isLandscape -> TABLET_LANDSCAPE_COLUMNS
        isTablet -> TABLET_COLUMNS
        isLandscape -> LANDSCAPE_COLUMNS
        else -> PHONE_COLUMNS
    }
    val horizontalPadding = when {
        isTablet && isLandscape -> 80.dp
        isTablet -> 60.dp
        else -> 20.dp
    }

    Layout(
        modifier = modifier
            .fadingEdge(scrollState)
            .fillMaxSize()
            .verticalScroll(scrollState),
        content = {
            Box {
                val firstValue = sensor.valuesToDisplay.firstOrNull()
                if (firstValue != null) {
                    TopMeasurement(
                        sensor = sensor,
                        value = firstValue,
                    ) {
                        showBottomSheet = true
                        sheetUnitType = firstValue.unitType
                    }
                }
            }
            Box {
                SensorValues(
                    modifier = Modifier,
                    sensor = sensor,
                    itemHeight = itemHeight,
                    columnCount = columnCount,
                    horizontalPadding = horizontalPadding,
                ) {
                    showBottomSheet = true
                    sheetUnitType = it.unitType
                }
            }
        },
        measurePolicy = sensorCardMeasurePolicy,
    )

    val selectedUnitType = sheetUnitType
    if (showBottomSheet && selectedUnitType != null) {
        SensorValueBottomSheet(
            sensor = sensor,
            unitType = selectedUnitType,
            maxHeight = scrollState.viewportSize,
            getChartData = getChartData,
            scrollToChart = scrollToChart,
            onChangeValue = { unitType -> sheetUnitType = unitType },
        ) {
            showBottomSheet = false
        }
    }
}

internal val sensorCardMeasurePolicy = MeasurePolicy { measurables, constraints ->
    val viewportHeight = constraints.minHeight
    val topPadding = if (viewportHeight / 2 < 200.dp.roundToPx()) 8.dp else 32.dp
    val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
    val top = measurables[0].measure(childConstraints)
    val values = measurables[1].measure(childConstraints)
    val topAreaHeight = maxOf(
        viewportHeight / 2,
        top.height + topPadding.roundToPx() + SENSOR_VALUE_ITEM_SPACING.roundToPx(),
    )
    val width = constraints.constrainWidth(maxOf(top.width, values.width))
    val height = constraints.constrainHeight(topAreaHeight + values.height)

    layout(width, height) {
        top.placeRelative(
            x = (width - top.width) / 2,
            y = topPadding.roundToPx(),
        )
        values.placeRelative(
            x = (width - values.width) / 2,
            y = height - values.height,
        )
    }
}

/**
 * The newest value of [selectedUnitType]: from the card, or from an index's inputs, which can be
 * opened from the index's sheet without being shown on the card.
 */
internal fun resolveCurrentSheetValue(
    sensor: RuuviTag,
    selectedUnitType: UnitType?,
): EnvironmentValue? {
    if (selectedUnitType == null) return null

    return sensor.valuesToDisplay.firstOrNull { it.unitType == selectedUnitType }
        ?: listOfNotNull(
            sensor.latestMeasurement?.pm25,
            sensor.latestMeasurement?.co2,
            sensor.latestMeasurement?.temperature,
            sensor.latestMeasurement?.humidity,
        ).firstOrNull { it.unitType == selectedUnitType }
}

@Composable
fun TopMeasurement(
    sensor: RuuviTag,
    value: EnvironmentValue,
    modifier: Modifier = Modifier,
    clickAction: () -> Unit = {}
) {
    if (value.unitType is UnitType.MouldRisk) {
        CircularIndexDisplay(
            index = value.mouldRiskPresentation(),
            alertActive = value.unitType.alarmType?.let {
                sensor.alarmSensorStatus.triggered(it)
            } ?: false,
            modifier = modifier,
            clickAction = clickAction
        )
    } else if (value.unitType is UnitType.AirQuality) {
        if (sensor.latestMeasurement != null) {
            CircularAQIDisplay(
                value = value,
                aqi = sensor.latestMeasurement.aqiScore,
                alertActive = value.unitType.alarmType?.let {
                    sensor.alarmSensorStatus.triggered(it)
                } ?: false
            ) { clickAction.invoke() }
        }
    } else {
        BigValueDisplay(
            value = value,
            showName = true,
            alertActive = value.unitType.alarmType?.let {
                sensor.alarmSensorStatus.triggered(it)
            } ?: false
        ) { clickAction.invoke() }
    }
}

fun <T> distributeRoundRobin(list: List<T>, n: Int): List<List<T>> {
    require(n > 0) { "Number of groups must be > 0" }

    // Create n empty mutable lists
    val result = List(n) { mutableListOf<T>() }

    // Distribute each item to the appropriate sublist
    list.forEachIndexed { index, item ->
        result[index % n].add(item)
    }

    return result
}

@Composable
fun SensorValues(
    modifier: Modifier,
    sensor: RuuviTag,
    columnCount: Int,
    itemHeight: Dp,
    horizontalPadding: Dp,
    onValueClick: (EnvironmentValue) -> Unit
) {
    if (sensor.valuesToDisplay.size <= 1) return
    val valuesWithoutFirst = sensor.valuesToDisplay.subList(1, sensor.valuesToDisplay.size)

    val valuesDistributed = distributeRoundRobin(valuesWithoutFirst, columnCount)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(
            SENSOR_VALUE_ITEM_SPACING,
            Alignment.CenterHorizontally
        )
    ) {
        for (columnValues in valuesDistributed) {
            Column(
                modifier = Modifier
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(
                    SENSOR_VALUE_ITEM_SPACING,
                    Alignment.Top
                ),
                horizontalAlignment = Alignment.Start
            ) {
                if (columnValues.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth()) {}
                }
                for (value in columnValues) {
                    val unit = if (value.unitType == UnitType.MovementUnit.MovementsCount) {
                        ""
                    } else {
                        value.unitString
                    }
                    SensorValueItem(
                        index = value.mouldRiskPresentationOrNull(),
                        icon = value.unitType.iconRes,
                        value = value.valueWithoutUnit,
                        unit = unit,
                        itemHeight = itemHeight,
                        modifier = Modifier.fillMaxWidth(),
                        alertActive = value.unitType.alarmType?.let {
                            sensor.alarmSensorStatus.triggered(it)
                        } ?: false,
                        name = value.unitType.measurementName.let { stringResource(it) }
                    )
                    {
                        onValueClick.invoke(value)
                    }
                }
            }
        }
    }
}

@Composable
fun VerticalScrollbarOverlay(
    scrollState: ScrollState,
    scrollbarProportion: Float,
    modifier: Modifier = Modifier
) {

    var boxHeightPx by remember { mutableStateOf(0) }
    val scrollBarHeight = boxHeightPx.pxToDp() * scrollbarProportion
    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(PAGE_INDICATOR_WIDTH)
            .background(Color.LightGray.copy(alpha = 0.3f))
            .onGloballyPositioned { coordinates ->
                boxHeightPx = coordinates.size.height
            }

    ) {
        val proportion = scrollState.value.toFloat() / scrollState.maxValue.toFloat()

        val offset = (boxHeightPx.pxToDp() - scrollBarHeight) * proportion

        Box(
            modifier = Modifier
                .offset(y = offset)
                .width(PAGE_INDICATOR_WIDTH)
                .height(scrollBarHeight)
                .background(
                    Color.White.copy(alpha = 0.75f),
                    shape = RoundedCornerShape(2.dp),
                )
        )
    }
}

@Composable
fun SensorCardLowBattery(
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
        modifier = modifier
    ) {
        Text(
            color = White80,
            style = RuuviStationTheme.typography.dashboardSecondary,
            textAlign = TextAlign.Right,
            text = stringResource(id = R.string.low_battery),
            fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Image(
            modifier = Modifier.height(20.dp),
            painter = painterResource(R.drawable.icon_battery_low_dark),
            contentDescription = null,
        )
    }
}

/**
 * The sensor's background photo with the coded sensor details overlay drawn over it in one
 * pass. Every layer of the background cross-fade draws its own overlay: the overlay is the same
 * on each, so fading an opaque layer in over another looks the same as fading only the photos.
 */
@Composable
fun SensorCardBackgroundImage(
    userBackground: Uri?,
    @DrawableRes defaultBackground: Int,
    modifier: Modifier = Modifier,
    onLoaded: () -> Unit = {},
) {
    SensorBackgroundImage(
        model = userBackground ?: defaultBackground,
        overlay = SensorBackgroundOverlay.SensorDetails,
        modifier = modifier.fillMaxSize(),
        onError = { Timber.e(it, "Failed to load sensor background") },
        fallback = defaultBackground,
        onLoaded = onLoaded,
    )
}

/**
 * The request [SensorCardBackgroundImage] loads its photo with for a view of [size]. Preloading
 * must use this same request so Coil can reuse the preloaded bitmap from its memory cache instead
 * of decoding the file again.
 */
internal fun sensorBackgroundRequest(
    context: Context,
    userBackground: Uri?,
    @DrawableRes defaultBackground: Int,
    size: IntSize,
): ImageRequest = backgroundImageRequest(context, userBackground ?: defaultBackground, size)

internal fun sensorCardUpdatedTextColor(
    useDarkBackground: Boolean,
    secondaryTextColor: Color,
): Color = if (useDarkBackground) White50 else secondaryTextColor

@Composable
fun SensorCardBottom(
    sensor: RuuviTag,
    staleTimeoutSeconds: Long,
    useDarkBackground: Boolean,
    modifier: Modifier = Modifier,
    onShowStaleToast: () -> Unit = {},
    onDismissStaleToast: () -> Unit = {},
) {
    if (sensor.latestMeasurement != null) {
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        val measurementUpdatedAt = sensor.latestMeasurement.updatedAt
        val cloudOfflineAlertTriggered = sensor.isCloudOfflineAlertTriggered()
        var showCloudWarningIcon by remember(cloudOfflineAlertTriggered, sensor.networkLastSync) {
            mutableStateOf(sensor.shouldShowCloudOfflineWarningIcon(System.currentTimeMillis()))
        }

        var updatedText by remember(measurementUpdatedAt) {
            mutableStateOf(measurementUpdatedAt.describingTimeSince(context))
        }
        var isStale by remember(measurementUpdatedAt, staleTimeoutSeconds) {
            mutableStateOf(
                sensor.isMeasurementStale(System.currentTimeMillis(), staleTimeoutSeconds),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = modifier
                .padding(
                    horizontal = RuuviStationTheme.dimensions.screenPadding,
                    vertical = RuuviStationTheme.dimensions.mediumPlus
                )
                .fillMaxWidth()
        ) {
            val source = if (showCloudWarningIcon) UpdateSource.Cloud else sensor.getSource()
            val iconRes = source.getIconResource(
                isStale = isStale || showCloudWarningIcon,
                isDarkTheme = useDarkBackground,
            )
            Row(
                modifier = Modifier.weight(1f, fill = false),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val fontScale = LocalConfiguration.current.fontScale.coerceAtMost(1.5f)
                val iconHeight = 20.dp * fontScale
                val sourceIconWidth = when {
                    source == UpdateSource.Cloud -> 26.dp
                    isStale -> 18.5.dp
                    else -> 8.9.dp
                } * fontScale

                Box(
                    modifier = Modifier
                        .width(sourceIconWidth)
                        .then(
                            if (isStale) {
                                Modifier.clickable(onClick = onShowStaleToast)
                            } else {
                                Modifier
                            }
                        ),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Image(
                        modifier = Modifier
                            .requiredSize(width = sourceIconWidth, height = iconHeight),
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
                    color = if (cloudOfflineAlertTriggered) {
                        RuuviStationTheme.colors.activeAlert
                    } else {
                        sensorCardUpdatedTextColor(
                            useDarkBackground = useDarkBackground,
                            secondaryTextColor = RuuviStationTheme.colors.secondaryTextColor,
                        )
                    },
                    fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f),
                    textAlign = TextAlign.Start,
                    text = updatedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

            }

            if (sensor.isLowBattery()) {
                SensorCardLowBattery()
            }
        }

        LaunchedEffect(sensor.id, isStale) {
            if (!isStale) {
                onDismissStaleToast()
            }
        }

        LaunchedEffect(
            lifecycleOwner, measurementUpdatedAt, staleTimeoutSeconds,
            cloudOfflineAlertTriggered, sensor.networkLastSync,
        ) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    updatedText = measurementUpdatedAt.describingTimeSince(context)
                    showCloudWarningIcon = sensor.shouldShowCloudOfflineWarningIcon(System.currentTimeMillis())
                    isStale = sensor.isMeasurementStale(
                        System.currentTimeMillis(),
                        staleTimeoutSeconds,
                    )
                    delay(SENSOR_STATUS_REFRESH_DELAY_MILLIS)
                }
            }
        }

    } else {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = modifier
                .padding(horizontal = 20.dp)
                .fillMaxWidth()
        ) {
            Text(
                modifier = Modifier.weight(1f),
                style = RuuviStationTheme.typography.dashboardSecondary,
                color = White80,
                fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f),
                textAlign = TextAlign.Center,
                text = stringResource(id = R.string.no_data_10_days),
            )
        }
    }
}
