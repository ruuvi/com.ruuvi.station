package com.ruuvi.station.graph

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import com.github.mikephil.charting.renderer.LineChartRenderer
import android.graphics.Matrix
import androidx.core.view.doOnLayout
import android.graphics.Paint
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.size
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.components.AxisBase
import com.github.mikephil.charting.components.LimitLine
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.components.YAxis
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import com.github.mikephil.charting.formatter.IAxisValueFormatter
import com.github.mikephil.charting.listener.ChartTouchListener
import com.github.mikephil.charting.listener.OnChartGestureListener
import com.github.mikephil.charting.utils.Utils
import com.ruuvi.station.R
import com.ruuvi.station.app.ui.components.limitScaleTo
import com.ruuvi.station.app.ui.components.scaleUpTo
import com.ruuvi.station.app.ui.components.scaledToMax
import com.ruuvi.station.app.ui.theme.RuuviStationTheme
import com.ruuvi.station.app.ui.theme.White50
import com.ruuvi.station.app.ui.theme.ruuviStationFonts
import com.ruuvi.station.app.ui.theme.ruuviStationFontsSizes
import com.ruuvi.station.tutorials.Tutorial
import com.ruuvi.station.tutorials.ui.TutorialDialog
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.util.extensions.isStartOfTheDay
import com.ruuvi.station.util.extensions.localizedDate
import timber.log.Timber
import java.text.DateFormat
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Date
import kotlin.math.max

private typealias RawValueFormatter = (Double) -> String

private fun UnitsConverter.rawValueFormatter(unitType: UnitType): RawValueFormatter {
    return when (unitType) {
        is UnitType.TemperatureUnit -> { value -> getTemperatureRawWithoutUnitString(value, null) }
        is UnitType.HumidityUnit -> { value -> getHumidityRawWithoutUnitString(value, getHumidityAccuracy(unitType)) }
        is UnitType.PressureUnit -> { value -> getPressureRawWithoutUnitString(value, null) }
        is UnitType.BatteryVoltageUnit -> { value -> getValueWithoutUnit(value, getVoltageAccuracy()) }
        is UnitType.Acceleration -> { value -> getValueWithoutUnit(value, getAccelerationAccuracy()) }
        is UnitType.PM -> { value -> getValueWithoutUnit(value, getPmAccuracy()) }
        is UnitType.CO2 -> { value -> getValueWithoutUnit(value, unitType.defaultAccuracy) }
        is UnitType.VOC -> { value -> getValueWithoutUnit(value, unitType.defaultAccuracy) }
        is UnitType.NOX -> { value -> getValueWithoutUnit(value, unitType.defaultAccuracy) }
        is UnitType.SignalStrengthUnit -> { value -> getValueWithoutUnit(value, unitType.defaultAccuracy) }
        is UnitType.AirQuality -> { value -> getValueWithoutUnit(value, unitType.defaultAccuracy) }
        is UnitType.Luminosity -> { value -> getValueWithoutUnit(value, unitType.defaultAccuracy) }
        is UnitType.SoundAvg -> { value -> getValueWithoutUnit(value, unitType.defaultAccuracy) }
        is UnitType.SoundPeak -> { value -> getValueWithoutUnit(value, unitType.defaultAccuracy) }
        is UnitType.MovementUnit -> { value -> getValueWithoutUnit(value, unitType.defaultAccuracy) }
        is UnitType.MsnUnit -> { value -> getValueWithoutUnit(value, unitType.defaultAccuracy) }
    }
}

private fun LineChart.highlightAtTouch(eventX: Float, eventY: Float, sharedX: MutableState<Float?>) {
    getHighlightByTouchPoint(eventX, eventY)?.let { highlight ->
        highlightValue(highlight, false)
        sharedX.value = highlight.x
    }
}

private fun LineChart.applySharedHighlight(x: Float?) {
    if (x == null) {
        highlightValue(null, false)
    } else {
        highlightValue(x, 0, false)
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
fun ChartViewPrototype(
    lineChart: LineChart,
    modifier: Modifier,
    chartData: MutableList<Entry>,
    unitsConverter: UnitsConverter,
    unitType: UnitType,
    alertTriggered: Boolean,
    graphDrawDots: Boolean,
    showChartStats: Boolean,
    limits: Pair<Double,Double>?,
    from: Long,
    to: Long,
    sharedX: MutableState<Float?>,
    history: HistoryChartData? = null,
) {
    val context = LocalContext.current
    val title = stringResource(id = unitType.measurementName).substringBefore(" (")
    val icon = unitType.iconRes
    var description by remember(lineChart, unitsConverter, unitType) { mutableStateOf("") }
    val historyYAxis = remember(lineChart) { HistoryYAxisController(lineChart) }
    DisposableEffect(historyYAxis) { onDispose { historyYAxis.cancel() } }
    val drawingStyle = Triple(graphDrawDots, limits, unitType)
    val getRawValue = remember(unitsConverter, unitType) { unitsConverter.rawValueFormatter(unitType) }

    val latestPoint = chartData.lastOrNull()
    val latestValue =
        if (latestPoint != null) getRawValue(latestPoint.y.toDouble()) else ""

    Column (
        modifier = modifier
    ){
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = RuuviStationTheme.dimensions.screenPadding,
                    end = RuuviStationTheme.dimensions.screenPadding,
                    top = RuuviStationTheme.dimensions.medium
                ),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                painter = painterResource(id = icon),
                contentDescription = null,
                modifier = Modifier
                    .height(20.dp.scaleUpTo(1.5f))
                    .padding(top = RuuviStationTheme.dimensions.tiny, end = RuuviStationTheme.dimensions.medium),
                tint = RuuviStationTheme.colors.measurementIcon
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = RuuviStationTheme.dimensions.tiny)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Text(
                        modifier = Modifier.weight(1f),
                        fontFamily = ruuviStationFonts.mulishBold,
                        fontSize = RuuviStationTheme.fontSizes.small.scaledToMax(max = 20.sp),
                        text = title,
                        color = RuuviStationTheme.colors.buttonText
                    )

                    Text(
                        fontFamily = ruuviStationFonts.mulishBold,
                        fontSize = RuuviStationTheme.fontSizes.small.scaledToMax(max = 20.sp),
                        text = latestValue,
                        color = if (alertTriggered) {
                            RuuviStationTheme.colors.activeAlert
                        } else {
                            RuuviStationTheme.colors.buttonText
                        }
                    )

                    Text(
                        modifier = Modifier.padding(
                            start = if (unitType is UnitType.AirQuality) {
                                0.dp
                            } else {
                                RuuviStationTheme.dimensions.small
                            }
                        ),
                        fontFamily = ruuviStationFonts.mulishBold,
                        fontSize = RuuviStationTheme.fontSizes.small.scaledToMax(max = 20.sp),
                        text = if (unitType is UnitType.AirQuality) {
                            "/100"
                        } else {
                            stringResource(unitType.unit)
                        },
                        color = RuuviStationTheme.colors.buttonText
                    )
                }

                if (showChartStats) {
                    val statsModifier = Modifier.fillMaxWidth().padding(
                        top = RuuviStationTheme.dimensions.tiny, bottom = RuuviStationTheme.dimensions.small)
                    if (history != null) HistoryStatisticsText(history.statisticsDisplay(), getRawValue,
                        androidx.compose.ui.text.TextStyle(fontFamily = ruuviStationFonts.mulishRegular,
                            fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f)), statsModifier)
                    else Text(modifier = statsModifier, color = White50,
                        fontFamily = ruuviStationFonts.mulishRegular,
                        fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f), text = description)
                }
            }
        }

        var chartTapped by rememberSaveable { mutableStateOf(false) }
        TutorialDialog(
            tutorial = Tutorial.ChartActionTutorial,
            showThisSession = chartTapped,
            onShowThisSessionChange = { chartTapped = it }
        )

        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .onGloballyPositioned {
                    Timber.d("setLabelCount onGloballyPositioned")
                    setLabelCount(context, lineChart)
                    if (history == null) description = getChartDescription(
                        context,
                        lineChart,
                        chartData,
                        unitsConverter,
                        unitType
                    )
                }
                .padding(horizontal = RuuviStationTheme.dimensions.medium),
            factory = { context ->
                Timber.d("ChartView AndroidView - factory")
                var markerDismissed = false

                val chart = lineChart
                setupMarker(
                    context = context,
                    chart = chart,
                    unitsConverter = unitsConverter,
                    unitType = unitType,
                    clearMarker = {
                        sharedX.value = null
                        markerDismissed = true
                    },
                    getFrom = { from }
                )

                var longPressActive = false
                var touchStartX = 0f
                var touchStartY = 0f
                var verticalScroll = false
                var horizontalDrag = false
                val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop

                val detector = GestureDetector(context,
                    object : GestureDetector.SimpleOnGestureListener() {
                        override fun onDown(e: MotionEvent): Boolean {
                            longPressActive = false
                            return true
                        }

                        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                            if (!markerDismissed) {
                                chartTapped = true
                            }
                            markerDismissed = false
                            return super.onSingleTapConfirmed(e)
                        }

                        override fun onLongPress(e: MotionEvent) {
                            longPressActive = true
                            chart.parent?.requestDisallowInterceptTouchEvent(true)
                            chart.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

                            chart.getHighlightByTouchPoint(e.x, e.y)?.let { h ->
                                chart.highlightValue(h, false)
                                sharedX.value = h.x
                            }
                        }
                    }
                )

                chart.setOnTouchListener { v, event ->
                    detector.onTouchEvent(event)

                    when (event.actionMasked) {
                        MotionEvent.ACTION_MOVE -> {
                            if (!longPressActive && event.pointerCount == 1 && chart.viewPortHandler.scaleY <= 1.001f) {
                                val dx = kotlin.math.abs(event.x - touchStartX)
                                val dy = kotlin.math.abs(event.y - touchStartY)
                                if (!horizontalDrag && !verticalScroll) {
                                    // MPAndroidChart starts dragging before Android's scroll slop.
                                    // Let the parent accumulate movement until the direction is clear.
                                    if (maxOf(dx, dy) < touchSlop) return@setOnTouchListener true
                                    verticalScroll = dy > dx
                                    horizontalDrag = !verticalScroll
                                }
                                if (verticalScroll) {
                                    // A horizontal zoom must not steal scrolling through the chart list.
                                    v.parent?.requestDisallowInterceptTouchEvent(false)
                                    return@setOnTouchListener true
                                }
                            }
                            if (longPressActive) {

                                v.parent?.requestDisallowInterceptTouchEvent(true)

                                chart.getHighlightByTouchPoint(event.x, event.y)?.let { h ->
                                    chart.highlightValue(h, false)
                                    sharedX.value = h.x
                                }
                                return@setOnTouchListener true
                            }
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            longPressActive = false
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                        MotionEvent.ACTION_DOWN -> {
                            historyYAxis.cancel()
                            longPressActive = false
                            touchStartX = event.x; touchStartY = event.y
                            verticalScroll = false; horizontalDrag = false
                        }
                        MotionEvent.ACTION_POINTER_DOWN -> { verticalScroll = false; horizontalDrag = true }
                    }

                    longPressActive
                }

                chart
            },
            update = { view ->
                Timber.d("ChartView AndroidView - update $from pointsCount = ${chartData.size}")

                val renderer = view.renderer as? HistoryLineChartRenderer
                val renderedHistory = renderer?.renderedHistory
                val renderedStyle = renderer?.renderedStyle
                var resetHistoryYAxis = false
                if (history != null && (renderedHistory == null ||
                        renderedHistory?.state?.overview !== history.state.overview ||
                        renderedHistory?.state?.detail !== history.state.detail ||
                        renderedHistory?.state?.contexts !== history.state.contexts ||
                        renderedHistory?.state?.zoomed != history.state.zoomed || renderedStyle != drawingStyle)) {
                    val matrix = Matrix(view.viewPortHandler.matrixTouch)
                    val previous = renderedHistory
                    val oldY = view.axisLeft.axisMinimum to view.axisLeft.axisMaximum
                    val hadEntries = (view.data?.entryCount ?: 0) > 0
                    historyYAxis.cancel()
                    addDataToChart(context, chartData, view, "", graphDrawDots, limits, from, to, history)
                    val sameSelection = previous?.state?.timeline == history.state.timeline ||
                        (previous?.state?.zoomed == false && history.state.zoomed == false &&
                            previous.state.timeline?.seconds == history.state.timeline?.seconds)
                    resetHistoryYAxis = !sameSelection || !hadEntries
                    if (sameSelection) {
                        if (hadEntries) {
                            view.axisLeft.axisMinimum = oldY.first; view.axisLeft.axisMaximum = oldY.second
                            view.notifyDataSetChanged()
                        }
                        view.viewPortHandler.refresh(matrix, view, false)
                    } else {
                        view.fitScreen()
                        // A previously off-screen chart may never have had usable dimensions
                        // when gesture synchronization copied the touch matrix. Initialize it
                        // from the shared time window after layout, without reporting a gesture.
                        val installedRenderer = view.renderer
                        view.doOnLayout {
                            if (view.renderer === installedRenderer) restoreHistoryViewport(view, history)
                        }
                    }
                    (view.marker as ChartMarkerView).getFrom = { from }
                    (view.renderer as HistoryLineChartRenderer).renderedStyle = drawingStyle
                    view.invalidate()
                } else if (history == null && (renderer != null || view.data == null || view.highestVisibleX >= view.data.xMax)) {
                    // A chart reused from the cloud graph always takes the local data, wherever
                    // it was zoomed: its old readings and viewport belong to another timeline.
                    addDataToChart(context, chartData, view, "", graphDrawDots, limits, from, to)
                    if (renderer != null) view.fitScreen()
                    (view.marker as ChartMarkerView).getFrom = { from }
                }

                if (history != null && !history.state.moving) {
                    historyYAxis.update(history.settledBounds(), history.visibleDrawingBounds(),
                        moving = false, reset = resetHistoryYAxis)
                } else historyYAxis.cancel()

                if (view.data != null) {
                    val x = sharedX.value
                    if (x != null) {
                        view.highlightValue(x, 0, false)
                    } else {
                        view.highlightValue(null, false)
                    }
                }

                view.post {
                    if (history == null) description = getChartDescription(
                        context,
                        view,
                        chartData,
                        unitsConverter,
                        unitType
                    )
                }

            }
        )
    }
}

fun getChartDescription(
    context: Context,
    lineChart: LineChart,
    chartData: MutableList<Entry>,
    unitsConverter: UnitsConverter,
    unitType: UnitType
): String {
    val lowestVisibleX = lineChart.lowestVisibleX
    val highestVisibleX = lineChart.highestVisibleX
    val visibleEntries = chartData.filter { it.x >= lowestVisibleX && it.x <= highestVisibleX }

    if (visibleEntries.isEmpty()) return ""

    var totalArea = 0.0

    var min = visibleEntries.first().y
    var max = visibleEntries.first().y

    for (i in 1 until visibleEntries.size) {
        val x1 = visibleEntries[i - 1].x
        val y1 = visibleEntries[i - 1].y
        val x2 = visibleEntries[i].x
        val y2 = visibleEntries[i].y

        val area = (x2 - x1) * (y2 + y1) / 2.0
        totalArea += area

        if (y2 < min) min = y2
        if (y2 > max) max = y2
    }
    val timespan = visibleEntries.last().x - visibleEntries.first().x

    val average = if (timespan != 0f) (totalArea / timespan).toFloat() else visibleEntries.first().y

    val formatter = unitsConverter.rawValueFormatter(unitType)
    val minFormatted = formatter(min.toDouble())
    val maxFormatted = formatter(max.toDouble())
    val averageFormatted = formatter(average.toDouble())

    return context.getString(
        R.string.chart_min_max_avg,
        minFormatted,
        maxFormatted,
        averageFormatted
    )
}

fun chartsInitialSetup(
    context: Context,
    unitsConverter: UnitsConverter,
    charts: List<Pair<UnitType, LineChart>>,
    historyModel: (LineChart) -> HistoryChartData? = { null }
) {
    for (chartPair in charts) {
        setupChart(chartPair.second, unitsConverter, chartPair.first)
        applyChartStyle(
            context = context,
            chart = chartPair.second,
        )
    }

    normalizeOffsets(charts)
    synchronizeChartGestures(charts.map { it.second }.toSet(), historyModel)
}


fun applyChartStyle(
    context: Context,
    chart: LineChart
) {
    chart.axisRight.isEnabled = false

    chart.xAxis.textColor = Color.WHITE
    chart.xAxis.position = XAxis.XAxisPosition.BOTTOM

    chart.getAxis(YAxis.AxisDependency.LEFT).textColor = Color.WHITE
    chart.getAxis(YAxis.AxisDependency.RIGHT).setDrawLabels(false)
    chart.axisLeft.isGranularityEnabled = true
    chart.description.textColor = Color.WHITE
    chart.description.yOffset = 5f
    chart.description.xOffset = 5f
    chart.dragDecelerationFrictionCoef = 0.8f
    chart.setNoDataTextColor(Color.WHITE)
    chart.viewPortHandler.setMaximumScaleX(5000f)
    chart.viewPortHandler.setMaximumScaleY(30f)
    chart.setTouchEnabled(true)
    chart.xAxis.gridColor = ColorUtils.setAlphaComponent(chart.xAxis.gridColor, 100)
    chart.axisLeft.gridColor = ColorUtils.setAlphaComponent(chart.xAxis.gridColor, 100)
    chart.isDoubleTapToZoomEnabled = false
    chart.isHighlightPerTapEnabled = false
    chart.isHighlightPerDragEnabled = false

    try {
        val font = ResourcesCompat.getFont(context, R.font.mulish_regular)
        chart.description.typeface = font
        chart.axisLeft.typeface = font
        chart.xAxis.typeface = font
    } catch (e: Exception) {
        Timber.e(e)
    }

    val fontSize = if (context.resources.getBoolean(R.bool.isTablet)) 14.sp else 10.sp
    val sizeInPx = context.spToDpRespectingFontScale(fontSize.value)

    chart.description.textSize = sizeInPx
    chart.axisLeft.textSize = sizeInPx
    chart.xAxis.textSize = sizeInPx
    chart.legend.isEnabled = false
}

fun Context.spToDpRespectingFontScale(sp: Float): Float {
    val dm = resources.displayMetrics
    val px = sp * dm.scaledDensity          // honors Settings > Font size
    return px / dm.density                  // convert px -> dp for MPAndroidChart
}

fun setupMarker(
    context: Context,
    chart: LineChart,
    unitsConverter: UnitsConverter,
    unitType: UnitType,
    getFrom: () -> Long,
    clearMarker: () -> Unit
) {
    Timber.d("ChartView - setupMarker")
    val markerView = ChartMarkerView(
        context = context,
        layoutResource = R.layout.custom_marker_view,
        unitType = unitType,
        unitsConverter = unitsConverter,
        getFrom = getFrom,
        clearMarker = clearMarker
    )
    markerView.chartView = chart
    chart.marker = markerView
}

private fun addDataToChart(
    context: Context,
    data: MutableList<Entry>,
    chart: LineChart,
    label: String,
    graphDrawDots: Boolean,
    limits: Pair<Double,Double>?,
    from: Long,
    to: Long,
    history: HistoryChartData? = null
) {
    Timber.d("ChartView - addDataToChart")
    fun makeSet(entries: List<Entry>): LineDataSet = if (history == null) LineDataSet(entries, label) else object : LineDataSet(entries, label) {
        // The fork indexes circle colors by dataset; every coverage segment has one color.
        override fun getCircleColor(index: Int): Int = super.getCircleColor(0)
    }
    fun style(set: LineDataSet) {
        set.setDrawCircles(graphDrawDots)
        set.setDrawValues(false)
        set.setDrawFilled(true)
        set.maximumGapBetweenPoints = 3_600_000F
        set.lineWidth = 1f
        set.circleRadius = 1.5f
        set.color = ContextCompat.getColor(context, R.color.chartLineColor)
        set.setCircleColor(ContextCompat.getColor(context, R.color.chartLineColor))
        set.setDrawCircleHole(false)
        set.fillColor = ContextCompat.getColor(context, R.color.chartFillColor)
        set.enableDashedHighlightLine(10f, 5f, 0f)
        set.setDrawHighlightIndicators(true)
        set.highLightColor = ContextCompat.getColor(context, R.color.chartLineColor)

    }
    val sets = (history?.groups?.takeIf { it.isNotEmpty() } ?: listOf(data)).map { makeSet(it).also(::style) }
    val set = sets.first()
    if (history != null) {
        // Drop the fork's per-dataset bitmap cache when replacing datasets.
        (chart.renderer as? LineChartRenderer)?.releaseBitmap()
        chart.renderer = HistoryLineChartRenderer(chart).also { it.renderedHistory = history }
        chart.setDragDecelerationEnabled(false)
        chart.viewPortHandler.setMaximumScaleX(maxOf(1f, (to - from) / 60_000f))
    } else if (chart.renderer is HistoryLineChartRenderer) {
        (chart.renderer as LineChartRenderer).releaseBitmap()
        chart.renderer = LineChartRenderer(chart, chart.animator, chart.viewPortHandler)
        chart.setDragDecelerationEnabled(true)
        chart.viewPortHandler.setMaximumScaleX(5000f)
    }
    chart.setXAxisRenderer(
        if (history != null) (chart.rendererXAxis as? HistoryXAxisRenderer)?.takeIf { it.origin == from }
            ?: HistoryXAxisRenderer(from, chart.viewPortHandler, chart.xAxis, chart.getTransformer(YAxis.AxisDependency.LEFT)) else CustomXAxisRenderer(
            from,
            chart.viewPortHandler,
            chart.xAxis,
            chart.getTransformer(YAxis.AxisDependency.LEFT)
        )
    )
    chart.rendererLeftYAxis = CustomYAxisRenderer(
        chart.viewPortHandler,
        chart.axisLeft,
        chart.getTransformer(YAxis.AxisDependency.LEFT)
    )
    chart.xAxis.axisMaximum = (to - from).toFloat()
    chart.xAxis.axisMinimum = 0f

    chart.axisLeft.removeAllLimitLines()
    if (limits != null) {
        chart.axisLeft.addLimitLine(getLimitLine(context, limits.first.toFloat()))
        chart.axisLeft.addLimitLine(getLimitLine(context, limits.second.toFloat()))
    }

    chart.description.text = label
    val bounds = history?.bounds()
    chart.axisLeft.axisMinimum = bounds?.first?.toFloat()?.minus(1f) ?: if (data.isEmpty()) 0f else set.yMin - 1f
    chart.axisLeft.axisMaximum = bounds?.second?.toFloat()?.plus(1f) ?: if (data.isEmpty()) 1f else set.yMax + 1f
    chart.axisLeft.setDrawTopYLabelEntry(false)
    chart.axisLeft.valueFormatter = if (history != null) HistoryNumberAxisFormatter() else object : IAxisValueFormatter {
        override fun getFormattedValue(p0: Double, p1: AxisBase?): String {
            return formatDoubleToString(p0)
        }
    }

    chart.data = LineData(sets)
    chart.data.isHighlightEnabled = true
    chart.xAxis.valueFormatter = if (history != null) HistoryDateAxisFormatter(context, from) { chart.visibleXRange.toDouble() } else object : IAxisValueFormatter {
        override fun getFormattedValue(value: Double, p1: AxisBase?): String {
            val date = Date(value.toLong() + from)
            return if (date.isStartOfTheDay()) {
                date.localizedDate(context, includeYear = false)
            } else {
                DateFormat.getTimeInstance(DateFormat.SHORT).format(date).replace(" ","")
            }
        }
    }
    setLabelCount(context, chart)
}

fun getLimitLine(
    context: Context,
    value: Float
) : LimitLine {
    val limitLine = LimitLine(value)
    limitLine.lineColor = context.getColor(R.color.activeAlarm)
    limitLine.lineWidth = 1.5f
    return limitLine
}

fun formatDoubleToString(value: Double): String {
    val symbols = DecimalFormatSymbols.getInstance()
    val decimalFormat = DecimalFormat("#,##0.##", symbols)
    return decimalFormat.format(value)
}

private fun setLabelCount(context: Context, chart: LineChart) {
    val now = Date()
    val timeText = DateFormat.getTimeInstance(DateFormat.SHORT).format(now)
    val dateText = now.localizedDate(context, includeYear = false)

    val computePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    computePaint.typeface = chart.xAxis.typeface
    computePaint.textSize = chart.xAxis.textSize
    val computeSize = Utils.calcTextSize(computePaint, timeText)
    val computeSize2 = Utils.calcTextSize(computePaint, dateText)
    val width = max(computeSize.width, computeSize2.width)

    val labelCount = chart.viewPortHandler.contentWidth() / (width * 2)
    val labelCountY = chart.viewPortHandler.contentHeight() / (computeSize.height * 3.5)
    Timber.d("setLabelCount ${chart.size} VIEWPORT ${chart.viewPortHandler.contentWidth()} x ${chart.viewPortHandler.contentHeight()} x = $labelCount y = $labelCountY")
    chart.xAxis.setLabelCount(labelCount.toInt(), false)
    chart.axisLeft.setLabelCount(labelCountY.toInt(), false)
    chart.notifyDataSetChanged()
    chart.invalidate()
}

// Manually setting offsets to be sure that all of the charts have equal offsets. This is needed for synchronous zoom and dragging.
fun normalizeOffsets(charts: List<Pair<UnitType, LineChart>>) {
    if (charts.isEmpty()) return

    val computePaint = Paint(1)
    computePaint.typeface = charts.first().second.axisLeft.typeface
    computePaint.textSize = charts.first().second.axisLeft.textSize
    val computeSize = Utils.calcTextSize(computePaint, "0,000.00")
    val computeHeight = Utils.calcTextHeight(computePaint, "Q").toFloat()

    val offsetLeft = computeSize.width * 1.1f
    val offsetBottom = computeHeight * 2
    val offsetTop = offsetBottom / 2f
    val offsetRight = offsetBottom / 2f

    Timber.d("Offsets top = $offsetTop bottom = $offsetBottom left = $offsetLeft right = $offsetRight computeSize = $computeSize computeHeight = $computeHeight")

    for (chart in charts) {
        chart.second.setViewPortOffsets(
            offsetLeft,
            offsetTop,
            offsetRight,
            offsetBottom
        )
    }
}

/** Initialize an unmeasured history chart from the same selected window as the visible charts. */
internal fun restoreHistoryViewport(chart: LineChart, history: HistoryChartData) {
    val timeline = history.state.timeline ?: return
    val visible = history.state.visible ?: return
    val total = (timeline.until - timeline.since).toDouble()
    val duration = (visible.until - visible.since).toDouble()
    val width = chart.viewPortHandler.contentWidth()
    if (total <= 0 || duration <= 0 || width <= 0) return
    val values = FloatArray(9)
    chart.viewPortHandler.matrixTouch.getValues(values)
    val scale = (total / duration).toFloat().coerceIn(1f, chart.viewPortHandler.maxScaleX)
    values[Matrix.MSCALE_X] = scale
    values[Matrix.MTRANS_X] = (-(visible.since - timeline.since) / total * width * scale).toFloat()
    values[Matrix.MSKEW_X] = 0f
    chart.viewPortHandler.refresh(Matrix().apply { setValues(values) }, chart, true)
}

fun synchronizeChartGestures(charts: Set<LineChart>, historyModel: (LineChart) -> HistoryChartData? = { null }) {
    fun synchronizeCharts(sourceChart: LineChart) {
        val sourceMatrixValues = FloatArray(9)
        sourceChart.viewPortHandler.matrixTouch.getValues(sourceMatrixValues)

        charts.forEach { targetChart: LineChart ->
            if (targetChart != sourceChart) {
                val targetMatrix = targetChart.viewPortHandler.matrixTouch
                val targetMatrixValues = FloatArray(9)
                targetMatrix.getValues(targetMatrixValues)
                targetMatrixValues[Matrix.MSCALE_X] = sourceMatrixValues[Matrix.MSCALE_X]
                targetMatrixValues[Matrix.MTRANS_X] = sourceMatrixValues[Matrix.MTRANS_X]
                targetMatrixValues[Matrix.MSKEW_X] = sourceMatrixValues[Matrix.MSKEW_X]
                targetMatrix.setValues(targetMatrixValues)
                targetChart.viewPortHandler.refresh(targetMatrix, targetChart, true)
            }
        }
    }

    fun reportViewport(chart: LineChart) {
        historyModel(chart)?.let { model ->
            val origin = (model.state.timeline?.since ?: return@let) * 1000.0
            model.onViewport(origin + chart.lowestVisibleX, origin + chart.highestVisibleX)
        }
    }

    charts.forEach { chart: LineChart ->
        chart.onChartGestureListener = object : OnChartGestureListener {
            override fun onChartGestureEnd(
                me: MotionEvent?,
                lastPerformedGesture: ChartTouchListener.ChartGesture?
            ) {
                charts.forEach {
                    it.setTouchEnabled(true)
                }
                synchronizeCharts(chart)
                historyModel(chart)?.let { model ->
                    val origin = (model.state.timeline?.since ?: return@let) * 1000.0
                    model.onViewport(origin + chart.lowestVisibleX, origin + chart.highestVisibleX)
                    model.onInteraction(false)
                }
            }

            override fun onChartFling(me1: MotionEvent?, me2: MotionEvent?, velocityX: Float, velocityY: Float) {}
            override fun onChartSingleTapped(me: MotionEvent?) {}
            override fun onChartGestureStart(
                me: MotionEvent?,
                lastPerformedGesture: ChartTouchListener.ChartGesture?
            ) {
                historyModel(chart)?.onInteraction?.invoke(true)
                charts.minus(chart).forEach {
                    it.setTouchEnabled(false)
                }
            }

            override fun onChartScale(me: MotionEvent?, scaleX: Float, scaleY: Float) {
                synchronizeCharts(chart)
                reportViewport(chart)
            }

            override fun onChartLongPressed(me: MotionEvent?) {}
            override fun onChartDoubleTapped(me: MotionEvent?) {}
            override fun onChartTranslate(me: MotionEvent?, dX: Float, dY: Float) {
                synchronizeCharts(chart)
                reportViewport(chart)
            }
        }
    }
}
