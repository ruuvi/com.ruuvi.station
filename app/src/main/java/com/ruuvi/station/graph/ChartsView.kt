package com.ruuvi.station.graph

import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.components.AxisBase
import com.github.mikephil.charting.formatter.IAxisValueFormatter
import com.ruuvi.station.R
import com.ruuvi.station.alarm.domain.AlarmSensorStatus
import com.ruuvi.station.app.ui.components.LoadingAnimation3dots
import com.ruuvi.station.app.ui.components.modifier.fadingEdge
import com.ruuvi.station.app.ui.theme.RuuviStationTheme
import com.ruuvi.station.app.ui.theme.ruuviStationFonts
import com.ruuvi.station.graph.model.ChartContainer
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.util.Period
import com.ruuvi.station.util.ui.scrollbar
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import timber.log.Timber
import java.text.DecimalFormat

private const val CHART_SIZE_LEVEL_NORMAL = 1
private const val CHART_SIZE_LEVEL_INCREASED = 2
private const val CHART_SIZE_LEVEL_MAX = 3

@Composable
fun ChartsView(
    modifier: Modifier,
    sensor: RuuviTag,
    unitsConverter: UnitsConverter,
    selected: Boolean,
    graphDrawDots: Boolean,
    showChartStats: Boolean,
    chartCleared: Flow<String>,
    viewPeriod: Period,
    chartSizeLevel: Int,
    scrollToChartEvent: Flow<UnitType>,
    historyUpdater: (String) -> Flow<MutableList<ChartContainer>>,
    onChartCountChanged: ((Int) -> Unit)? = null
) {
    Timber.d("ChartView - top ${sensor.id} $selected viewPeriod = ${viewPeriod.value}")
    val context = LocalContext.current

    val chartUIComponents = remember {
        mutableMapOf<UnitType, LineChart>()
    }

    var chartContainers by remember {
        mutableStateOf(listOf<ChartContainer>())
    }

    var chartsInitialized by remember { mutableStateOf(false) }


    var isLoading by remember {
        mutableStateOf(true)
    }

    val sharedX = rememberSaveable { mutableStateOf<Float?>(null) }

    LaunchedEffect(sensor.id, selected) {
        if (!selected) return@LaunchedEffect
        Timber.d("ChartView - chart containers fill")
        chartsInitialized = false

        historyUpdater(sensor.id).collectLatest { data ->
            Timber.d("ChartView - new data collected ${data.size}")
            if (chartUIComponents.size != data.size) {
                chartUIComponents.clear()
                chartsInitialized = false
            }

            for (newContainer in data) {
                var uiComponent = chartUIComponents.get(newContainer.unitType)
                if (uiComponent == null) {
                    uiComponent = LineChart(context)
                    chartUIComponents.put(newContainer.unitType, uiComponent)
                }
                newContainer.uiComponent = uiComponent
            }
            chartContainers = data
            onChartCountChanged?.invoke(data.size)

            if (!chartsInitialized) {
                Timber.d("ChartView - initial setup ${sensor.id}")
                if (chartContainers.isNotEmpty()) {
                    chartsInitialSetup(
                        charts = chartContainers.mapNotNull { container -> container.uiComponent?.let { container.unitType to it } },
                        unitsConverter = unitsConverter,
                        context = context,
                        historyModel = { chart -> chartContainers.firstOrNull { it.uiComponent === chart }?.history }
                    )
                    chartsInitialized = true
                }
                isLoading = false
            }
        }
    }

    // Derive geometry in the same composition as the data. An effect previously
    // left a new non-empty list with the preceding empty list's zero slot count.
    val chartsPerScreen = if (chartContainers.size < 3) chartContainers.size else when (chartSizeLevel) {
        CHART_SIZE_LEVEL_MAX -> 1
        CHART_SIZE_LEVEL_INCREASED -> 2
        else -> 3
    }
    val needsScroll = chartsPerScreen < chartContainers.size

    LaunchedEffect(key1 = sensor.id) {
        chartCleared.collect{
            Timber.d("ChartView - chart cleared $it")
            sharedX.value = null
            for (container in chartContainers) {
                container.data?.clear()
                container.uiComponent?.clear()
                container.uiComponent?.fitScreen()
            }
        }
    }

    LaunchedEffect(key1 = viewPeriod) {
        Timber.d("ChartView - viewPeriod changed ${sensor.id} $viewPeriod")
        sharedX.value = null
        for (container in chartContainers) {
            container.uiComponent?.fitScreen()
        }
    }

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    if (isLoading) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            LoadingAnimation3dots()
        }
    } else {
       if (isLandscape) {
           LandscapeChartsPrototype(
               modifier = modifier,
               chartContainers = chartContainers,
               alarmStatus = sensor.alarmSensorStatus,
               unitsConverter = unitsConverter,
               graphDrawDots = graphDrawDots,
               scrollToChartEvent = scrollToChartEvent,
               showChartStats = showChartStats,
               sharedX = sharedX
            )
        } else {
            BoxWithConstraints(modifier = modifier.fillMaxSize()) {
                // Use this frame's constraints, without an onGloballyPositioned
                // round trip through a zero-sized state in the parent.
                val height = if (chartsPerScreen > 0) maxHeight / chartsPerScreen else maxHeight
                if (maxHeight > 0.dp)
                    VerticalChartsPrototype(
                        modifier = Modifier,
                        chartContainers = chartContainers,
                        alarmStatus = sensor.alarmSensorStatus,
                        unitsConverter = unitsConverter,
                        graphDrawDots = graphDrawDots,
                        showChartStats = showChartStats,
                        height = height,
                        scrollToChartEvent = scrollToChartEvent,
                        sharedX = sharedX,
                        needsScroll = needsScroll
                    )
            }
        }
    }
}

@Composable
fun VerticalChartsPrototype(
    modifier: Modifier,
    chartContainers: List<ChartContainer>,
    alarmStatus: AlarmSensorStatus,
    unitsConverter: UnitsConverter,
    graphDrawDots: Boolean,
    showChartStats: Boolean,
    height: Dp,
    scrollToChartEvent: Flow<UnitType>,
    sharedX: MutableState<Float?>,
    needsScroll: Boolean
) {
    if (isEmptyHistoryWindow(chartContainers)) {
        EmptyCharts(modifier)
    } else {
        Timber.d("chart height $height $needsScroll")
        val listState = rememberLazyListState()

        if (needsScroll) {

            LaunchedEffect(Unit) {
                scrollToChartEvent.collectLatest{ unitType ->
                    val index = chartContainers.indexOfFirst { it.unitType == unitType }
                    if (index != -1) {
                        listState.animateScrollToItem(index = index)
                    }
                }
            }

            val columnModifier = modifier
                .fillMaxSize()
                .scrollbar(state = listState, horizontal = false)

            LazyColumn(
                state = listState,
                modifier = columnModifier.fadingEdge(listState)
            ) {
                for (chartContainer in chartContainers) {
                    val data = chartContainer.data
                    val from = chartContainer.from
                    val to  = chartContainer.to
                    if (data != null && to != null && from != null) {
                        item(key = "${chartContainer.unitType.measurementCode}:${chartContainer.unitType.unitCode}") {
                            ChartViewPrototype(
                                chartContainer.uiComponent!!,
                                Modifier
                                    .height(height)
                                    .fillMaxWidth(),
                                data,
                                unitsConverter,
                                chartContainer.unitType,
                                alertTriggered = alarmStatus.isTriggeredFor(chartContainer.unitType),
                                graphDrawDots = graphDrawDots,
                                showChartStats = showChartStats,
                                limits = chartContainer.limits,
                                from = from,
                                to = to,
                                sharedX = sharedX,
                                history = chartContainer.history,
                            )
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = modifier
                    .fillMaxSize()
            ) {
                for (chartContainer in chartContainers) {
                    val data = chartContainer.data
                    val from = chartContainer.from
                    val to  = chartContainer.to
                    if (data != null && to != null && from != null) {
                        ChartViewPrototype(
                            chartContainer.uiComponent!!,
                            Modifier
                                .height(height)
                                .fillMaxWidth(),
                            data,
                            unitsConverter,
                            chartContainer.unitType,
                            alertTriggered = alarmStatus.isTriggeredFor(chartContainer.unitType),
                            graphDrawDots = graphDrawDots,
                            showChartStats = showChartStats,
                            limits = chartContainer.limits,
                            from = from,
                            to = to,
                            sharedX = sharedX,
                                history = chartContainer.history,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LandscapeChartsPrototype(
    modifier: Modifier,
    chartContainers: List<ChartContainer>,
    alarmStatus: AlarmSensorStatus,
    unitsConverter: UnitsConverter,
    graphDrawDots: Boolean,
    scrollToChartEvent: Flow<UnitType>,
    sharedX: MutableState<Float?>,
    showChartStats: Boolean
) {
    if (isEmptyHistoryWindow(chartContainers)) {
        EmptyCharts(modifier)
        return
    }
    val pagerState = rememberPagerState {
        return@rememberPagerState chartContainers.size
    }

    LaunchedEffect(Unit) {
        scrollToChartEvent.collectLatest{ unitType ->
            val index = chartContainers.indexOfFirst { it.unitType == unitType }
            if (index != -1) {
                pagerState.scrollToPage(index)
            }
        }
    }

    VerticalPager(
        modifier = modifier.fillMaxSize(),
        state = pagerState,
        beyondViewportPageCount = 3
    ) { page ->
        val chartContainer = chartContainers[page]
        val data = chartContainer.data
        val from = chartContainer.from
        val to  = chartContainer.to
        if (data != null && to != null && from != null) {
            ChartViewPrototype(
                chartContainer.uiComponent!!,
                Modifier.fillMaxSize(),
                data,
                unitsConverter,
                chartContainer.unitType,
                alertTriggered = alarmStatus.isTriggeredFor(chartContainer.unitType),
                graphDrawDots = graphDrawDots,
                showChartStats = showChartStats,
                limits = chartContainer.limits,
                from = from,
                to = to,
                sharedX = sharedX,
                                history = chartContainer.history,
            )
        }
    }
}

/** A completed selected period is empty only after cloud and local coverage is known.
 * Keep charts during loading/errors and when zoomed, so the user can pan back out.
 */
internal fun isEmptyHistoryWindow(charts: List<ChartContainer>): Boolean {
    if (charts.any { !it.data.isNullOrEmpty() }) return false
    val state = charts.firstOrNull()?.history?.state ?: return true
    return !state.zoomed && !state.moving && !state.lostAccess && state.error == 0L &&
        state.overview?.let { it.complete && !it.statisticsPartial } == true
}

@Composable
fun EmptyCharts(modifier: Modifier) {
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            modifier = Modifier
                .padding(horizontal = RuuviStationTheme.dimensions.extended),
            color = Color.White,
            fontFamily = ruuviStationFonts.mulishRegular,
            fontSize = RuuviStationTheme.fontSizes.extended,
            text = stringResource(id = R.string.empty_chart_message),
            textAlign = TextAlign.Center
        )
    }
}

private fun AlarmSensorStatus.isTriggeredFor(unitType: UnitType): Boolean =
    unitType.alarmType?.let { triggered(it) } ?: false

fun setupChart(
    chart: LineChart,
    unitsConverter: UnitsConverter,
    unitType: UnitType
) {
    if (unitType is UnitType.TemperatureUnit || unitType is UnitType.HumidityUnit) {
        chart.axisLeft.valueFormatter = AxisLeftValueFormatter("#.##")
        chart.axisLeft.granularity = 0.01f
    } else {
        //TODO refactor this
        if (unitsConverter.getPressureUnit() == UnitType.PressureUnit.Pascal) {
            chart.axisLeft.valueFormatter = AxisLeftValueFormatter("#")
            chart.axisLeft.granularity = 1f
        } else {
            chart.axisLeft.valueFormatter = AxisLeftValueFormatter("#.##")
            chart.axisLeft.granularity = 0.01f
        }
    }
}

class AxisLeftValueFormatter(private val formatPattern: String) : IAxisValueFormatter {
    override fun getFormattedValue(value: Double, p1: AxisBase?): String {
        val decimalFormat = DecimalFormat(formatPattern)
        return decimalFormat.format(value)
    }
}
