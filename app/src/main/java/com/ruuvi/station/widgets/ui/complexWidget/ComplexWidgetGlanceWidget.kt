package com.ruuvi.station.widgets.ui.complexWidget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.ConfigurationCompat
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.PreviewSizeMode
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.ruuvi.station.R
import com.ruuvi.station.app.ui.theme.ruuviStationFontsSizes
import com.ruuvi.station.dashboard.ui.DashboardActivity
import com.ruuvi.station.tagdetails.ui.SensorCardActivity
import com.ruuvi.station.widgets.data.ComplexWidgetData
import com.ruuvi.station.widgets.data.SensorValue
import com.ruuvi.station.widgets.data.WidgetFontOffsets
import com.ruuvi.station.widgets.data.WidgetType
import com.ruuvi.station.widgets.ui.glance.GlanceColors
import com.ruuvi.station.widgets.ui.glance.GlanceFontUtils
import com.ruuvi.station.widgets.ui.glance.CustomFontText
import com.ruuvi.station.widgets.ui.glance.RefreshButton
import com.ruuvi.station.widgets.ui.glance.WidgetContentPaddingDefaults
import com.ruuvi.station.widgets.ui.glance.WidgetRefreshButtonDefaults
import com.ruuvi.station.widgets.ui.glance.getZoomFactor
import com.ruuvi.station.widgets.ui.glance.scaledBy
import com.ruuvi.station.widgets.ui.glance.toFixedWidgetSp
import com.ruuvi.station.widgets.ui.glance.withUserOffset
import com.ruuvi.station.widgets.ui.simpleWidget.SimpleWidget
import com.ruuvi.station.widgets.update.WidgetRefreshScheduler
import com.ruuvi.station.widgets.update.resolveAppWidgetId
import java.text.NumberFormat
import java.util.Date
import java.util.Locale

object ComplexWidgetGlanceWidget : GlanceAppWidget() {
    override val stateDefinition = PreferencesGlanceStateDefinition

    override val sizeMode = SizeMode.Exact

    override val previewSizeMode: PreviewSizeMode =
        SizeMode.Responsive(setOf(DpSize(360.dp, 220.dp)))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val prefs = currentState<Preferences>()
            val dataJson = prefs[ComplexWidgetPrefKeys.data]
            val sensors = dataJson?.takeIf { it.isNotEmpty() }?.let {
                runCatching {
                    val type = object : TypeToken<List<ComplexWidgetData>>() {}.type
                    Gson().fromJson<List<ComplexWidgetData>>(it, type)
                }.getOrDefault(emptyList())
            }.orEmpty()

            ComplexWidgetContent(
                sensors = sensors,
                fontOffsets = WidgetFontOffsets.decode(prefs[ComplexWidgetPrefKeys.fontOffsets])
            )
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val previewValues = listOf(
            previewSensorValue(WidgetType.TEMPERATURE, 21.5, 1, context),
            previewSensorValue(WidgetType.HUMIDITY, 45.0, 0, context),
            previewSensorValue(WidgetType.PRESSURE, 1000.0, 0, context),
            previewSensorValue(WidgetType.VOLTAGE, 2.96, 2, context)
        )
        val previewSensor = ComplexWidgetData(
            sensorId = "preview",
            timestamp = Date(0),
            displayName = context.getString(R.string.widget_preview_sensor_name),
            sensorValues = previewValues,
            updated = "12:34"
        )

        provideContent {
            ComplexWidgetContent(
                sensors = listOf(previewSensor),
                isPreview = true
            )
        }
    }
}

@Composable
private fun ComplexWidgetContent(
    sensors: List<ComplexWidgetData>,
    isPreview: Boolean = false,
    fontOffsets: WidgetFontOffsets = WidgetFontOffsets.DEFAULT
) {
    val context = LocalContext.current
    val zoomFactor = getZoomFactor(context)
    val typography = complexWidgetTypography(
        scale = if (isPreview) GENERATED_PREVIEW_TYPOGRAPHY_SCALE else 1f,
        offsets = fontOffsets
    )
    val layout = complexWidgetLayoutConfig(
        width = LocalSize.current.width,
        // Larger text needs wider columns; smaller text keeps the default arrangement.
        fontScale = complexWidgetColumnFontScale(fontOffsets),
        maximumColumns = sensors.maxOfOrNull { it.sensorValues.size } ?: 1
    )

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GlanceColors.background)
    ) {
        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(all = layout.outerPadding / zoomFactor)
        ) {
            if (sensors.isEmpty()) {
                Box(
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .clickable(actionStartActivity<DashboardActivity>()),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = context.getString(R.string.widgets_loading),
                        modifier = GlanceModifier.fillMaxWidth(),
                        style = TextStyle(
                            color = GlanceColors.widgetSensorName,
                            fontSize = ruuviStationFontsSizes.extended.toFixedWidgetSp(context),
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        ),
                        maxLines = 1
                    )
                }
            } else if (isPreview) {
                PreviewSensorContent(
                    sensor = sensors.first(),
                    layout = layout,
                    zoomFactor = zoomFactor,
                    typography = typography
                )
            } else {
                LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                    sensors.forEach { sensor ->
                        val openAction = actionRunCallback<OpenComplexWidgetSensorAction>(
                            SimpleWidget.openSensorActionParameters(sensor.sensorId)
                        )

                        item {
                            SensorHeader(
                                sensor,
                                openAction,
                                layout,
                                zoomFactor,
                                typography
                            )
                        }

                        item {
                            Spacer(
                                modifier = GlanceModifier.height(
                                    layout.headerBottomSpacing / zoomFactor
                                )
                            )
                        }

                        items(
                            sensor.sensorValues.chunked(layout.measurementColumns)
                        ) { rowValues ->
                            MeasurementRow(
                                rowValues = rowValues,
                                columnCount = layout.measurementColumns,
                                action = openAction,
                                layout = layout,
                                zoomFactor = zoomFactor,
                                typography = typography
                            )
                        }

                        item {
                            SensorFooter(
                                sensor,
                                openAction,
                                layout,
                                zoomFactor,
                                typography
                            )
                        }
                    }
                }
            }
        }

        RefreshButton(
            backingColor = GlanceColors.background,
            action = actionRunCallback<RefreshComplexWidgetAction>()
        )
    }
}

@Composable
private fun PreviewSensorContent(
    sensor: ComplexWidgetData,
    layout: ComplexWidgetLayoutConfig,
    zoomFactor: Float,
    typography: ComplexWidgetTypography
) {
    val openAction = actionStartActivity<DashboardActivity>()
    Column(modifier = GlanceModifier.fillMaxSize()) {
        SensorHeader(sensor, openAction, layout, zoomFactor, typography)
        Spacer(
            modifier = GlanceModifier.height(
                layout.headerBottomSpacing / zoomFactor
            )
        )
        sensor.sensorValues.chunked(layout.measurementColumns).forEach { rowValues ->
            MeasurementRow(
                rowValues = rowValues,
                columnCount = layout.measurementColumns,
                action = openAction,
                layout = layout,
                zoomFactor = zoomFactor,
                typography = typography
            )
        }
        SensorFooter(sensor, openAction, layout, zoomFactor, typography)
    }
}

private fun previewSensorValue(
    type: WidgetType,
    value: Double,
    fractionDigits: Int,
    context: Context
): SensorValue {
    val locale = ConfigurationCompat.getLocales(context.resources.configuration)[0]
        ?: Locale.getDefault()
    val formattedValue = NumberFormat.getNumberInstance(locale).run {
        minimumFractionDigits = fractionDigits
        maximumFractionDigits = fractionDigits
        format(value)
    }
    return SensorValue(
        type = type,
        sensorValue = formattedValue,
        unit = context.getString(type.unitType.unit)
    )
}

@Composable
private fun SensorHeader(
    sensor: ComplexWidgetData,
    action: Action,
    layout: ComplexWidgetLayoutConfig,
    zoomFactor: Float,
    typography: ComplexWidgetTypography
) {
    val context = LocalContext.current
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(horizontal = layout.horizontalPadding / zoomFactor)
            .padding(top = layout.headerTopPadding / zoomFactor)
            .clickable(action),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = sensor.displayName,
            modifier = GlanceModifier.defaultWeight(),
            style = TextStyle(
                color = GlanceColors.widgetSensorTitle,
                fontSize = typography.sensorName
                    .toFixedWidgetSp(context),
                fontWeight = FontWeight.Bold
            ),
            maxLines = 1
        )
    }
}

@Composable
private fun MeasurementRow(
    rowValues: List<SensorValue>,
    columnCount: Int,
    action: Action,
    layout: ComplexWidgetLayoutConfig,
    zoomFactor: Float,
    typography: ComplexWidgetTypography
) {
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(
                horizontal = layout.horizontalPadding / zoomFactor,
                vertical = layout.rowVerticalPadding / zoomFactor
            )
            .clickable(action)
    ) {
        repeat(columnCount) { columnIndex ->
            if (columnIndex > 0) {
                Spacer(
                    modifier = GlanceModifier.width(
                        layout.measurementColumnSpacing / zoomFactor
                    )
                )
            }

            val value = rowValues.getOrNull(columnIndex)
            if (value == null) {
                Spacer(modifier = GlanceModifier.defaultWeight())
            } else {
                MeasurementItem(
                    value = value,
                    modifier = GlanceModifier.defaultWeight(),
                    layout = layout,
                    zoomFactor = zoomFactor,
                    typography = typography
                )
            }
        }
    }
}

@Composable
private fun SensorFooter(
    sensor: ComplexWidgetData,
    action: Action,
    layout: ComplexWidgetLayoutConfig,
    zoomFactor: Float,
    typography: ComplexWidgetTypography
) {
    val context = LocalContext.current
    val contentEndInset = (layout.outerPadding + layout.horizontalPadding) / zoomFactor
    val timestampEndReservation = calculateComplexTimestampEndReservation(
        contentEndInset = contentEndInset,
        refreshBackingEndInset = WidgetRefreshButtonDefaults.backingEndInset
    )
    Column(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(horizontal = layout.horizontalPadding / zoomFactor)
            .padding(bottom = layout.footerBottomPadding / zoomFactor)
            .clickable(action)
    ) {
        Spacer(modifier = GlanceModifier.height(layout.footerTopSpacing / zoomFactor))
        Row(modifier = GlanceModifier.fillMaxWidth()) {
            Text(
                text = sensor.updated.orEmpty(),
                modifier = GlanceModifier.defaultWeight(),
                style = TextStyle(
                    color = GlanceColors.widgetSensorName,
                    fontSize = typography.updatedTime
                        .toFixedWidgetSp(context)
                ),
                maxLines = 1
            )
            Spacer(
                modifier = GlanceModifier.width(timestampEndReservation)
            )
        }
    }
}

@Composable
private fun MeasurementItem(
    value: SensorValue,
    modifier: GlanceModifier,
    layout: ComplexWidgetLayoutConfig,
    zoomFactor: Float,
    typography: ComplexWidgetTypography
) {
    val context = LocalContext.current
    val valueFontSize = typography.value.toFixedWidgetSp(context)
    val unitFontSize = typography.unit.toFixedWidgetSp(context)
    val descriptionFontSize = typography.measurementName.toFixedWidgetSp(context)
    val valueBaselineOffset = GlanceFontUtils.measureSystemFontBaselineOffset(
        context = context,
        fontSize = valueFontSize,
        bold = true
    )
    val unitBaselineOffset = GlanceFontUtils.measureSystemFontBaselineOffset(
        context = context,
        fontSize = unitFontSize,
        bold = true
    )
    val descriptionBaselineOffset = GlanceFontUtils.measureSystemFontBaselineOffset(
        context = context,
        fontSize = descriptionFontSize,
        bold = false
    )
    // Any of the texts can be the largest one after the user has adjusted the sizes.
    val rowBaselineOffset = maxOf(
        valueBaselineOffset,
        if (value.unit.isNotBlank()) unitBaselineOffset else 0.dp,
        descriptionBaselineOffset
    )
    val valueTopPadding = calculateBaselineTopPadding(rowBaselineOffset, valueBaselineOffset)
    val unitTopPadding = calculateBaselineTopPadding(rowBaselineOffset, unitBaselineOffset)
    val descriptionTopPadding =
        calculateBaselineTopPadding(rowBaselineOffset, descriptionBaselineOffset)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = value.sensorValue,
            modifier = GlanceModifier.padding(top = valueTopPadding),
            style = TextStyle(
                color = GlanceColors.valueColor,
                fontSize = valueFontSize,
                fontWeight = FontWeight.Bold
            ),
            maxLines = 1
        )

        if (value.unit.isNotBlank()) {
            Spacer(
                modifier = GlanceModifier.width(
                    layout.measurementUnitSpacing / zoomFactor
                )
            )
            Text(
                text = value.unit,
                modifier = GlanceModifier.padding(top = unitTopPadding),
                style = TextStyle(
                    color = GlanceColors.widgetSensorName,
                    fontSize = unitFontSize,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1
            )
        }

        Spacer(
            modifier = GlanceModifier.width(
                layout.measurementDescriptionSpacing / zoomFactor
            )
        )
        Text(
            text = context.getString(value.type.unitType.measurementName),
            modifier = GlanceModifier
                .defaultWeight()
                .padding(top = descriptionTopPadding),
            style = TextStyle(
                color = GlanceColors.widgetSensorName,
                fontSize = descriptionFontSize
            ),
            maxLines = 1
        )
    }
}

internal data class ComplexWidgetTypography(
    val sensorName: TextUnit,
    val value: TextUnit,
    val unit: TextUnit,
    val measurementName: TextUnit,
    val updatedTime: TextUnit
)

internal fun complexWidgetTypography(
    scale: Float = 1f,
    offsets: WidgetFontOffsets = WidgetFontOffsets.DEFAULT
) = ComplexWidgetTypography(
    sensorName = ruuviStationFontsSizes.extended.scaledBy(scale).withUserOffset(offsets.sensorName),
    value = ruuviStationFontsSizes.normal.scaledBy(scale).withUserOffset(offsets.value),
    unit = ruuviStationFontsSizes.miniature.scaledBy(scale).withUserOffset(offsets.unit),
    measurementName = ruuviStationFontsSizes.miniature.scaledBy(scale)
        .withUserOffset(offsets.measurementName),
    updatedTime = ruuviStationFontsSizes.small.scaledBy(scale).withUserOffset(offsets.updatedTime)
)

/** The growth of the measurement row texts; smaller texts keep the default column arrangement. */
internal fun complexWidgetColumnFontScale(offsets: WidgetFontOffsets): Float {
    val default = complexWidgetTypography()
    val adjusted = complexWidgetTypography(offsets = offsets)
    return maxOf(
        1f,
        adjusted.value.value / default.value.value,
        maxOf(
            adjusted.unit.value / default.unit.value,
            adjusted.measurementName.value / default.measurementName.value
        )
    )
}

internal fun calculateBaselineTopPadding(
    referenceBaselineOffset: Dp,
    textBaselineOffset: Dp
): Dp = (
    referenceBaselineOffset.value - textBaselineOffset.value
).coerceAtLeast(0f).dp

private val COMPLEX_WIDGET_OUTER_PADDING = WidgetContentPaddingDefaults.outerPadding
private val COMPLEX_WIDGET_HORIZONTAL_PADDING = WidgetContentPaddingDefaults.innerPadding
private val COMPLEX_WIDGET_COLUMN_SPACING = 12.dp
private val COMPLEX_WIDGET_MEASUREMENT_UNIT_SPACING = 2.dp
private val COMPLEX_WIDGET_MEASUREMENT_DESCRIPTION_SPACING = 4.dp
private val COMPLEX_WIDGET_TWO_COLUMN_BASE_WIDTH = 180.dp
private val COMPLEX_WIDGET_THREE_COLUMN_BASE_WIDTH = 316.dp
private const val COMPLEX_WIDGET_MAX_COLUMNS = 6
private const val GENERATED_PREVIEW_TYPOGRAPHY_SCALE = 0.9f

internal fun complexWidgetMeasurementColumns(
    width: Dp,
    fontScale: Float = 1f,
    maximumColumns: Int = COMPLEX_WIDGET_MAX_COLUMNS
): Int {
    if (!width.value.isFinite()) return 1

    val safeMaximumColumns = maximumColumns.coerceIn(1, COMPLEX_WIDGET_MAX_COLUMNS)
    for (columnCount in safeMaximumColumns downTo 2) {
        if (width >= complexWidgetRequiredWidth(columnCount, fontScale)) {
            return columnCount
        }
    }
    return 1
}

internal fun complexWidgetRequiredWidth(
    columnCount: Int,
    fontScale: Float
): Dp {
    require(columnCount in 2..COMPLEX_WIDGET_MAX_COLUMNS)

    val normalizedFontScale =
        fontScale.takeIf { it.isFinite() && it > 0f } ?: 1f
    // Padding and gaps are fixed geometry. Only the text budget grows with the
    // system font setting, so larger text reduces columns without inflating gaps.
    val fixedWidth = complexWidgetFixedWidth(columnCount)
    val fontSensitiveWidth = if (columnCount == 2) {
        COMPLEX_WIDGET_TWO_COLUMN_BASE_WIDTH.value - fixedWidth
    } else {
        val threeColumnTextWidth =
            COMPLEX_WIDGET_THREE_COLUMN_BASE_WIDTH.value - complexWidgetFixedWidth(3)
        (threeColumnTextWidth / 3f) * columnCount
    }

    return (fixedWidth + (fontSensitiveWidth * normalizedFontScale)).dp
}

private fun complexWidgetFixedWidth(columnCount: Int): Float =
    (COMPLEX_WIDGET_OUTER_PADDING.value * 2f) +
        (COMPLEX_WIDGET_HORIZONTAL_PADDING.value * 2f) +
        (COMPLEX_WIDGET_COLUMN_SPACING.value * (columnCount - 1)) +
        (
            COMPLEX_WIDGET_MEASUREMENT_UNIT_SPACING.value +
                COMPLEX_WIDGET_MEASUREMENT_DESCRIPTION_SPACING.value
            ) * columnCount

internal fun calculateComplexTimestampEndReservation(
    contentEndInset: Dp,
    refreshBackingEndInset: Dp
): Dp = (
    refreshBackingEndInset.value - contentEndInset.value
).coerceAtLeast(0f).dp

internal data class ComplexWidgetLayoutConfig(
    val measurementColumns: Int,
    val outerPadding: Dp,
    val horizontalPadding: Dp,
    val headerTopPadding: Dp,
    val headerBottomSpacing: Dp,
    val rowVerticalPadding: Dp,
    val footerTopSpacing: Dp,
    val footerBottomPadding: Dp,
    val measurementColumnSpacing: Dp,
    val measurementUnitSpacing: Dp,
    val measurementDescriptionSpacing: Dp
)

internal fun complexWidgetLayoutConfig(
    width: Dp,
    fontScale: Float = 1f,
    maximumColumns: Int = COMPLEX_WIDGET_MAX_COLUMNS
) = ComplexWidgetLayoutConfig(
    measurementColumns = complexWidgetMeasurementColumns(width, fontScale, maximumColumns),
    outerPadding = COMPLEX_WIDGET_OUTER_PADDING,
    horizontalPadding = COMPLEX_WIDGET_HORIZONTAL_PADDING,
    headerTopPadding = COMPLEX_WIDGET_HORIZONTAL_PADDING,
    headerBottomSpacing = 10.dp,
    rowVerticalPadding = 1.dp,
    footerTopSpacing = 10.dp,
    footerBottomPadding = COMPLEX_WIDGET_HORIZONTAL_PADDING,
    measurementColumnSpacing = COMPLEX_WIDGET_COLUMN_SPACING,
    measurementUnitSpacing = COMPLEX_WIDGET_MEASUREMENT_UNIT_SPACING,
    measurementDescriptionSpacing = COMPLEX_WIDGET_MEASUREMENT_DESCRIPTION_SPACING
)

class RefreshComplexWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val appWidgetId = resolveAppWidgetId(context, glanceId, "Complex") ?: return
        WidgetRefreshScheduler.enqueueComplexRefresh(context, appWidgetId)
    }
}

class OpenComplexWidgetSensorAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val sensorId = SimpleWidget.sensorIdFromParameters(parameters) ?: return
        val appWidgetId = resolveAppWidgetId(context, glanceId, "Complex") ?: return
        SensorCardActivity.createWidgetPendingIntent(context, sensorId, appWidgetId)?.send()
    }
}
