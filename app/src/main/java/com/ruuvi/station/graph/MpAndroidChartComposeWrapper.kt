package com.ruuvi.station.graph

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.ruuvi.station.graph.model.ChartContainer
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
internal fun ChartViewPrototype(
    chartGroup: HistoryChartGroup,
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
) = key(chartGroup, unitType) {
    val context = LocalContext.current
    val title = stringResource(id = unitType.measurementName).substringBefore(" (")
    val icon = unitType.iconRes
    var description by remember(unitsConverter, unitType) { mutableStateOf("") }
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
                            unitsConverter.getUnitStringForUnitType(unitType)
                        },
                        color = RuuviStationTheme.colors.buttonText
                    )
                }

                if (showChartStats) {
                    Text(
                        modifier = Modifier.padding(
                            top = RuuviStationTheme.dimensions.tiny,
                            bottom = RuuviStationTheme.dimensions.small
                        ),
                        color = White50,
                        fontFamily = ruuviStationFonts.mulishRegular,
                        fontSize = ruuviStationFontsSizes.petite.limitScaleTo(1.5f),
                        text = description,
                    )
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
                .padding(horizontal = RuuviStationTheme.dimensions.medium),
            factory = { context ->
                Timber.d("ChartView AndroidView - factory")
                var markerDismissed = false

                val chart = LineChart(context)
                setupChart(chart, unitsConverter, unitType)
                applyChartStyle(context, chart)
                normalizeOffsets(chart)
                chartGroup.register(chart, unitType)
                chart.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    setLabelCount(context, chart)
                }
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
                            longPressActive = false
                        }
                    }

                    longPressActive
                }

                chart
            },
            onReset = null,
            onRelease = { chartGroup.release(it, unitType) },
            update = { view ->
                Timber.d("ChartView AndroidView - update $from pointsCount = ${chartData.size}")

                val latest = ChartFrame(from, to)
                val frame = chartGroup.frameFor(from, to)
                if (chartGroup.needsData(view, frame, latest)) {
                    val data = chartGroup.entriesFor(unitType, chartData.inFrame(from, frame), frame != latest)
                    addDataToChart(context, data, view, "", graphDrawDots, limits, frame.from, frame.to)
                    (view.marker as ChartMarkerView).getFrom = { frame.from }
                    chartGroup.shown(view, frame)
                }

                if (view.data != null) {
                    val x = sharedX.value
                    if (x != null) {
                        view.highlightValue(x, 0, false)
                    } else {
                        view.highlightValue(null, false)
                    }
                }

                view.post {
                    // The entries the chart shows, which are in its frame rather than in chartData's.
                    val shownEntries = view.data?.getDataSetByIndex(0)?.let { set ->
                        (0 until set.entryCount).map(set::getEntryForIndex)
                    } ?: chartData
                    description = getChartDescription(
                        context,
                        view,
                        shownEntries,
                        unitsConverter,
                        unitType
                    )
                }

            }
        )
    }
}

/**
 * The entries measured from [dataFrom], as x values in [frame]: shifted to its start and without the
 * ones after its end, which a chart frozen in an older frame does not show yet.
 */
internal fun MutableList<Entry>.inFrame(dataFrom: Long, frame: ChartFrame): MutableList<Entry> {
    if (isEmpty()) return this
    val shift = (dataFrom - frame.from).toFloat()
    val end = (frame.to - frame.from).toFloat()
    if (shift == 0f && last().x <= end) return this
    return mapNotNullTo(mutableListOf()) { entry ->
        val x = entry.x + shift
        if (x <= end) Entry(x, entry.y) else null
    }
}

/**
 * [fresh] after the entries in [older] that come before all of it. In a frame that no longer
 * follows the history, those are the readings the rolling period has since dropped.
 */
internal fun withOlderEntries(older: List<Entry>?, fresh: MutableList<Entry>): MutableList<Entry> {
    if (older.isNullOrEmpty()) return fresh
    val firstFresh = fresh.firstOrNull()?.x ?: return older.toMutableList()
    val kept = older.takeWhile { it.x < firstFresh }
    return if (kept.isEmpty()) fresh else (kept + fresh).toMutableList()
}

fun getChartDescription(
    context: Context,
    lineChart: LineChart,
    chartData: List<Entry>,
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
    to: Long
) {
    Timber.d("ChartView - addDataToChart")
    val set = LineDataSet(data, label)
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

    chart.setXAxisRenderer(
        CustomXAxisRenderer(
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
    chart.axisLeft.axisMinimum = set.yMin - 1f
    chart.axisLeft.axisMaximum = set.yMax + 1f
    chart.axisLeft.setDrawTopYLabelEntry(false)
    chart.axisLeft.valueFormatter = object : IAxisValueFormatter {
        override fun getFormattedValue(p0: Double, p1: AxisBase?): String {
            return formatDoubleToString(p0)
        }
    }

    chart.data = LineData(set)
    chart.data.isHighlightEnabled = true
    chart.xAxis.valueFormatter = object : IAxisValueFormatter {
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
private fun normalizeOffsets(chart: LineChart) {
    val computePaint = Paint(1)
    computePaint.typeface = chart.axisLeft.typeface
    computePaint.textSize = chart.axisLeft.textSize
    val computeSize = Utils.calcTextSize(computePaint, "0,000.00")
    val computeHeight = Utils.calcTextHeight(computePaint, "Q").toFloat()

    val offsetLeft = computeSize.width * 1.1f
    val offsetBottom = computeHeight * 2
    val offsetTop = offsetBottom / 2f
    val offsetRight = offsetBottom / 2f

    Timber.d("Offsets top = $offsetTop bottom = $offsetBottom left = $offsetLeft right = $offsetRight computeSize = $computeSize computeHeight = $computeHeight")

    chart.setViewPortOffsets(offsetLeft, offsetTop, offsetRight, offsetBottom)
}

/** The time range a chart's x values are measured in: x = timestamp - from, up to to - from. */
internal data class ChartFrame(val from: Long, val to: Long)

// Compose owns each LineChart. Only the viewport survives disposal of a lazy item.
internal class HistoryChartGroup {
    private val charts = mutableSetOf<LineChart>()
    private val savedTransforms = mutableMapOf<UnitType, Matrix>()
    private val shared = FloatArray(9).also { Matrix().getValues(it) }
    private val values = FloatArray(9)
    private val shownFrames = mutableMapOf<LineChart, ChartFrame>()

    // One frame for every chart of the group, so the shared pan and highlight mean the same time in
    // each of them. It follows each history update unless the charts are panned away from its end;
    // then it stays, and a chart created later shows the new data in it.
    private var frame: ChartFrame? = null

    // The entries of each unit in the frame, from every history update whether the unit's chart is
    // mounted or not. Every update leaves out the readings that have dropped out of the rolling
    // period, so a chart created in a frame frozen by a pan takes those from here: it then shows
    // what a chart mounted all along still shows.
    private val frameEntries = mutableMapOf<UnitType, List<Entry>>()

    // Whether the shared pan stops short of the end of the frame, where every chart's x axis ends.
    // It is set by the user's pans and zooms only, not from the charts that happen to be mounted:
    // their newest readings differ, and it outlasts them, like the shared pan does. When every chart
    // is released at once, such as when the chart size changes the list, the first new chart asks
    // for its frame before it is registered, and has to get the frozen one its restored pan was
    // made in.
    private var panned = false

    fun reset() {
        savedTransforms.clear()
        frameEntries.clear()
        frame = null
        panned = false
        Matrix().getValues(shared)
        charts.forEach { it.fitScreen() }
    }

    /** The frame [chart] has to show for an update whose data runs from [from] to [to]. */
    fun frameFor(from: Long, to: Long): ChartFrame {
        val current = frame
        if (current != null && panned) return current
        return ChartFrame(from, to).also {
            if (it != current) frameEntries.clear()
            frame = it
        }
    }

    /**
     * Keeps every unit of a history update in the frame, so charts that are not mounted yet, or
     * are off screen, still have the readings later updates leave out.
     */
    fun record(containers: List<ChartContainer>) {
        for (container in containers) {
            val data = container.data ?: continue
            val from = container.from ?: continue
            val to = container.to ?: continue
            val frame = frameFor(from, to)
            entriesFor(container.unitType, data.inFrame(from, frame), frame != ChartFrame(from, to))
        }
    }

    /**
     * The entries [unit]'s chart shows: [fresh], already in the frame, and when the frame is
     * [frozen], before it the older entries the chart was given in this frame.
     */
    fun entriesFor(unit: UnitType, fresh: MutableList<Entry>, frozen: Boolean): MutableList<Entry> {
        val entries = if (frozen) withOlderEntries(frameEntries[unit], fresh) else fresh
        frameEntries[unit] = entries
        return entries
    }

    fun needsData(chart: LineChart, frame: ChartFrame, latest: ChartFrame): Boolean =
        chart.data == null || frame == latest || shownFrames[chart] != frame

    fun shown(chart: LineChart, frame: ChartFrame) {
        shownFrames[chart] = frame
    }

    fun release(chart: LineChart, unit: UnitType) {
        chart.onChartGestureListener = null
        shownFrames.remove(chart)
        if (charts.remove(chart)) {
            savedTransforms[unit] = Matrix(chart.viewPortHandler.matrixTouch)
        }
    }

    // A pixel short of the right edge: as far right as the pan goes, the viewport shows the end.
    private fun stopsBeforeEnd(chart: LineChart): Boolean {
        val viewport = chart.viewPortHandler
        return viewport.transX > -viewport.contentWidth() * (viewport.scaleX - 1f) + 1f
    }

    private fun applyHorizontal(chart: LineChart) {
        val matrix = chart.viewPortHandler.matrixTouch
        matrix.getValues(values)
        values[Matrix.MSCALE_X] = shared[Matrix.MSCALE_X]
        values[Matrix.MTRANS_X] = shared[Matrix.MTRANS_X]
        values[Matrix.MSKEW_X] = shared[Matrix.MSKEW_X]
        matrix.setValues(values)
        chart.viewPortHandler.refresh(matrix, chart, true)
    }

    private fun synchronizeCharts(source: LineChart) {
        source.viewPortHandler.matrixTouch.getValues(shared)
        panned = stopsBeforeEnd(source)
        charts.forEach { if (it !== source) applyHorizontal(it) }
    }

    fun register(chart: LineChart, unit: UnitType) {
        // Lazy prefetch can lay out a chart at 0 x 0, which would clamp its pan to zero.
        chart.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (chart.width > 0 && chart.height > 0 && charts.add(chart)) {
                savedTransforms.remove(unit)?.let { chart.viewPortHandler.matrixTouch.set(it) }
                applyHorizontal(chart)
            }
        }
        chart.onChartGestureListener = object : OnChartGestureListener {
            override fun onChartGestureEnd(
                me: MotionEvent?,
                lastPerformedGesture: ChartTouchListener.ChartGesture?
            ) {
                charts.forEach {
                    it.setTouchEnabled(true)
                }
                synchronizeCharts(chart)
            }

            override fun onChartFling(me1: MotionEvent?, me2: MotionEvent?, velocityX: Float, velocityY: Float) {}
            override fun onChartSingleTapped(me: MotionEvent?) {}
            override fun onChartGestureStart(
                me: MotionEvent?,
                lastPerformedGesture: ChartTouchListener.ChartGesture?
            ) {
                charts.forEach {
                    if (it !== chart) it.setTouchEnabled(false)
                }
            }

            override fun onChartScale(me: MotionEvent?, scaleX: Float, scaleY: Float) {
                synchronizeCharts(chart)
            }

            override fun onChartLongPressed(me: MotionEvent?) {}
            override fun onChartDoubleTapped(me: MotionEvent?) {}
            override fun onChartTranslate(me: MotionEvent?, dX: Float, dY: Float) {
                synchronizeCharts(chart)
            }
        }
    }
}
