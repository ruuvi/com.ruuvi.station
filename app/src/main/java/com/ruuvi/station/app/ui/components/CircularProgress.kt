package com.ruuvi.station.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ruuvi.station.app.ui.theme.RuuviStationTheme
import com.ruuvi.station.app.ui.theme.ruuviStationFonts
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun CircularGradientProgress(
    progress: Float,
    progressText: String,
    lineColor: Color,
    modifier: Modifier = Modifier,
    progressTextColor: Color = Color.White,
    // Kept apart from progressTextColor: an alert colours only the score, not "/maximum".
    maximumTextColor: Color = Color.White,
    size: Dp = 140.dp,
    maximum: Int = 100,
) {
    val density = LocalDensity.current

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(size)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp)
        ) {
            val strokeWidth = with(density) { 6.dp.toPx() }
            val size = this.size.minDimension
            val radius = size / 2
            val startAngle = 135f
            val endAngle = 270f
            val sweepAngle = endAngle * (progress / 100f)
            val rect = Rect(Offset.Zero, Size(size, size))
            val dotRadius = strokeWidth / 2


            // Draw background arc
            drawArc(
                color = Color.Black.copy(alpha = 0.8f),
                startAngle = startAngle,
                sweepAngle = endAngle,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Square)
            )

            // Draw progress arc with gradient
            drawArc(
                color = lineColor.copy(alpha = 0.8f),
                startAngle = startAngle,
                sweepAngle = sweepAngle,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Square)
            )

            val angleInRadians = Math.toRadians((startAngle + (endAngle * progress / 100f) +
                    (if (progress == 0f) -2.5 else 2.5))).toFloat()
            val dotX = rect.center.x + (radius ) * cos(angleInRadians)
            val dotY = rect.center.y + (radius ) * sin(angleInRadians)

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        lineColor,
                        lineColor,
                        lineColor.copy(alpha = 0.8f),
                        lineColor.copy(alpha = 0.3f),
                        Color.Transparent
                    ),
                radius = dotRadius * 2.5f,
                center = Offset(dotX, dotY)
                ),
                radius = dotRadius * 2.7f,
                center = Offset(dotX, dotY)
            )

            // Solid inner circle
            drawCircle(
                color = lineColor,
                radius = dotRadius,
                center = Offset(dotX, dotY)
            )
        }

        // Centered Label
        Text(
            text = progressText,
            fontSize = RuuviStationTheme.fontSizes.bigValue.fixedSp(),
            fontFamily = ruuviStationFonts.oswaldBold,
            color = progressTextColor,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        Box(contentAlignment = Alignment.BottomCenter,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 4.dp)
        ) {
            Text(
                text = "/$maximum",
                fontSize = RuuviStationTheme.fontSizes.big.fixedSp(),
                fontFamily = ruuviStationFonts.oswaldRegular,
                color = maximumTextColor,
                modifier = Modifier
            )
        }
    }
}


@Preview
@Composable
fun CircularGradientProgressPreview0(
    modifier: Modifier = Modifier.background(color = Color(0xFF083C3D))
) {
    CircularGradientProgress(
        progress = 0f,
        progressText = "0",
        lineColor = Color.Red,
        modifier = modifier
    )
}

@Preview
@Composable
fun CircularGradientProgressPreview25(
    modifier: Modifier = Modifier.background(color = Color(0xFF083C3D))
) {
    CircularGradientProgress(
        progress = 25f,
        progressText = "25",
        lineColor = Color.Red,
        modifier = modifier
    )
}

@Preview
@Composable
fun CircularGradientProgressPreview(
    modifier: Modifier = Modifier.background(color = Color(0xFF083C3D))
) {
    CircularGradientProgress(
        progress = 50f,
        progressText = "50",
        lineColor = Color.Yellow,
        modifier = modifier
    )
}

@Preview
@Composable
fun CircularGradientProgressPreview75(
    modifier: Modifier = Modifier.background(color = Color(0xFF083C3D))
) {
    CircularGradientProgress(
        progress = 75f,
        progressText = "75",
        lineColor = Color.Green,
        modifier = modifier
    )
}

@Preview
@Composable
fun CircularGradientProgressPreview100(
    modifier: Modifier = Modifier.background(color = Color(0xFF083C3D))
) {
    CircularGradientProgress(
        progress = 100f,
        progressText = "100",
        lineColor = Color.Green,
        modifier = modifier
    )
}
