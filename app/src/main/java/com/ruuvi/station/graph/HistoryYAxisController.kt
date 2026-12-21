package com.ruuvi.station.graph

import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import com.github.mikephil.charting.charts.LineChart
import kotlin.math.abs

/** Owns automatic Y fitting independently of page arrivals and the touch matrix. */
internal class HistoryYAxisController(private val chart: LineChart) {
    private var pending: Runnable? = null
    private var animator: ValueAnimator? = null
    private var destination: Pair<Float, Float>? = null

    fun cancel() {
        pending?.let(chart::removeCallbacks)
        pending = null
        animator?.cancel()
        animator = null
        destination = null
    }

    fun update(exact: Pair<Double, Double>?, drawn: Pair<Double, Double>?, moving: Boolean, reset: Boolean) {
        val exactRange = padded(exact)
        val drawnRange = padded(drawn)
        if (reset) {
            cancel()
            (exactRange ?: drawnRange)?.let(::apply)
            return
        }
        if (moving || chart.viewPortHandler.scaleY > 1.001f) { cancel(); return }
        val current = chart.axisLeft.axisMinimum to chart.axisLeft.axisMaximum
        // Missing/partial statistics must never shrink back to a sampled range.
        // New peaks can still expand the range during an initial progressive load.
        val target = exactRange ?: drawnRange?.let {
            minOf(current.first, it.first) to maxOf(current.second, it.second)
        } ?: run { cancel(); return }
        if (destination == target) return
        val span = current.second - current.first
        val raw = exact ?: drawn
        if (span > 0 && abs(target.first - current.first) <= span * .05f &&
            abs(target.second - current.second) <= span * .05f &&
            raw != null && raw.first >= current.first && raw.second <= current.second) {
            cancel()
            return
        }
        cancel()
        destination = target
        val work = Runnable {
            pending = null
            if (chart.data == null || chart.viewPortHandler.scaleY > 1.001f) { cancel(); return@Runnable }
            val start = chart.axisLeft.axisMinimum to chart.axisLeft.axisMaximum
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 220
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    if (chart.data == null || chart.viewPortHandler.scaleY > 1.001f) {
                        this@HistoryYAxisController.cancel()
                    } else {
                        val fraction = it.animatedValue as Float
                        this@HistoryYAxisController.apply((start.first + (target.first - start.first) * fraction) to
                            (start.second + (target.second - start.second) * fraction))
                    }
                }
                start()
            }
        }
        pending = work
        chart.postDelayed(work, 150)
    }

    private fun padded(values: Pair<Double, Double>?) = values?.takeIf {
            it.first.isFinite() && it.second.isFinite() && it.first <= it.second
        }?.let { (it.first - 1).toFloat() to (it.second + 1).toFloat() }

    private fun apply(range: Pair<Float, Float>) {
        chart.axisLeft.axisMinimum = range.first
        chart.axisLeft.axisMaximum = range.second
        chart.notifyDataSetChanged()
        chart.invalidate()
    }
}
