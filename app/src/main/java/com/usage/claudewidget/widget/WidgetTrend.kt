package com.usage.claudewidget.widget

import com.usage.claudewidget.data.Sample
import com.usage.claudewidget.data.UsagePredictor
import com.usage.claudewidget.data.WindowKind
import kotlin.math.abs

/** A point of a trend chart: [x] is the fraction of the window passed (0..1), [pct] the usage. */
data class TrendPoint(val x: Float, val pct: Float)

/**
 * How much of a window of [lengthMs] that resets at [resetMs] has passed, 0..1. Null when there
 * is no active window: the reset time is unknown, already over, or further away than a window.
 */
internal fun elapsedFraction(resetMs: Long, lengthMs: Long, now: Long): Float? {
    val left = resetMs - now
    if (resetMs <= 0L || left <= 0L || left > lengthMs) return null
    return 1f - left.toFloat() / lengthMs
}

/**
 * Usage since the window that resets at [resetMs] opened, ending at the snapshot the widget
 * shows ([util] at [fetchedAt]). It starts at the first fetch seen in the window: what happened
 * before it is unknown, so it isn't drawn. Empty when no window is active.
 */
internal fun trendPoints(
    samples: List<Sample>,
    kind: WindowKind,
    resetMs: Long,
    util: Float,
    fetchedAt: Long,
    now: Long,
): List<TrendPoint> {
    if (elapsedFraction(resetMs, kind.lengthMs, now) == null) return emptyList()
    val start = resetMs - kind.lengthMs
    fun point(t: Long, pct: Float) =
        TrendPoint(((t - start).toFloat() / kind.lengthMs).coerceIn(0f, 1f), pct.coerceIn(0f, 100f))
    return samples
        .filter { it.t < fetchedAt && abs(kind.reset(it) - resetMs) <= UsagePredictor.SAME_RESET_MS }
        .map { point(it.t, kind.util(it)) } + point(fetchedAt, util)
}
