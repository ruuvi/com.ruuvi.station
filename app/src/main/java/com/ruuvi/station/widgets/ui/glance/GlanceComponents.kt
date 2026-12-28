package com.ruuvi.station.widgets.ui.glance

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.util.TypedValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.unit.ColorProvider
import com.ruuvi.station.R

fun getZoomFactor(context: Context): Float {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return 1f

    val currentDensityDpi = context.resources.displayMetrics.densityDpi
    val stableDensityDpi = DisplayMetrics.DENSITY_DEVICE_STABLE
    return if (stableDensityDpi > 0) currentDensityDpi.toFloat() / stableDensityDpi.toFloat() else 1f
}

fun TextUnit.toWidgetSp(context: Context): TextUnit {
    val zoomFactor = getZoomFactor(context)
    return (value / zoomFactor).sp
}

fun TextUnit.toFixedWidgetSp(context: Context): TextUnit {
    val widgetSp = toWidgetSp(context)
    if (!widgetSp.value.isFinite() || widgetSp.value <= 0f) return widgetSp

    val metrics = context.resources.displayMetrics
    val targetPixels = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        widgetSp.value,
        metrics
    )
    if (!targetPixels.isFinite() || targetPixels <= 0f) return widgetSp

    var lowerBound = 0f
    var upperBound = widgetSp.value
    while (
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, upperBound, metrics) < targetPixels
    ) {
        upperBound *= 2f
        if (!upperBound.isFinite()) return widgetSp
    }

    repeat(16) {
        val candidate = (lowerBound + upperBound) / 2f
        if (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, candidate, metrics) < targetPixels) {
            lowerBound = candidate
        } else {
            upperBound = candidate
        }
    }
    return upperBound.sp
}

internal fun TextUnit.scaledBy(scale: Float): TextUnit {
    val safeScale = scale.takeIf { it.isFinite() && it > 0f } ?: 1f
    return (value * safeScale).sp
}

/** Applies a user-selected size change without making the text unreadably small. */
internal fun TextUnit.withUserOffset(offset: Int): TextUnit =
    if (offset == 0) this else (value + offset).coerceAtLeast(minOf(value, MIN_ADJUSTED_FONT_SIZE)).sp

private const val MIN_ADJUSTED_FONT_SIZE = 6f

fun Dp.toWidgetDp(context: Context): Dp = this / getZoomFactor(context)

internal object WidgetRefreshButtonDefaults {
    val touchTargetSize: Dp = 40.dp
    val iconSize: Dp = 16.dp
    val edgePadding: Dp = 12.dp
    val visualEndInset: Dp = iconSize + edgePadding
    val backingSize: Dp = iconSize + 4.dp
    val backingEndInset: Dp = backingSize + edgePadding
}

internal object WidgetContentPaddingDefaults {
    val outerPadding: Dp = 4.dp
    val innerPadding: Dp = WidgetRefreshButtonDefaults.edgePadding - outerPadding
    val edgePadding: Dp = outerPadding + innerPadding
}

@Composable
fun RefreshButton(
    modifier: GlanceModifier = GlanceModifier,
    size: Dp = WidgetRefreshButtonDefaults.touchTargetSize,
    iconSize: Dp = WidgetRefreshButtonDefaults.iconSize,
    paddingBottom: Dp = WidgetRefreshButtonDefaults.edgePadding,
    paddingEnd: Dp = WidgetRefreshButtonDefaults.edgePadding,
    contentAlignment: Alignment = Alignment.BottomEnd,
    backingColor: ColorProvider? = null,
    action: Action
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomEnd
    ) {
        Box(
            modifier = GlanceModifier
                .size(size)
                .padding(bottom = paddingBottom, end = paddingEnd)
                .clickable(action),
            contentAlignment = contentAlignment
        ) {
            if (backingColor == null) {
                RefreshIcon(iconSize)
            } else {
                Box(
                    modifier = GlanceModifier
                        .size(WidgetRefreshButtonDefaults.backingSize)
                        .background(backingColor),
                    contentAlignment = Alignment.BottomEnd
                ) {
                    RefreshIcon(iconSize)
                }
            }
        }
    }
}

@Composable
private fun RefreshIcon(iconSize: Dp) {
    Image(
        provider = ImageProvider(R.drawable.ic_widget_d_update),
        contentDescription = null,
        modifier = GlanceModifier.size(iconSize),
        colorFilter = ColorFilter.tint(GlanceColors.refreshButtonColor)
    )
}
