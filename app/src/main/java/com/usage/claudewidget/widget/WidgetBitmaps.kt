package com.usage.claudewidget.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Mask size for a trend chart, picked close to the proportions it is shown at: the launcher
 * stretches the mask to fit, which would also stretch the line's thickness.
 */
enum class ChartShape(val w: Int, val h: Int, val stroke: Float) {
    WIDE(480, 192, 6f),
    COMPACT(240, 240, 9f),
    LARGE(480, 360, 6f),
}

/**
 * White-on-transparent masks for the gauges Glance has no component for (rings, vertical bars,
 * pace markers and trend charts). The widget tints them with theme color resources, so they follow light/dark and
 * wallpaper colors like the rest of the widget, without re-rendering.
 *
 * Masks are ALPHA_8 (one byte per pixel; the tint supplies the color) and cached, so the same
 * instance is shared by every responsive layout and sent to the launcher once. A rings widget
 * uses at most nine 384 px masks, about 1.3 MB, and a trend widget less, well inside the launcher's bitmap budget
 * (screen width x height x 4 x 1.5 bytes, about 5.5 MB even on a 720p phone).
 */
object WidgetBitmaps {

    /** Ring canvas edge in pixels; the launcher scales it to fit (ContentScale.Fit). */
    private const val RING_PX = 384

    /** Ring stroke as a fraction of the canvas edge. */
    const val RING_STROKE = 0.11f

    /** Vertical bar mask height; stretched with ContentScale.FillBounds, so only the ratio matters. */
    private const val BAR_PX = 400

    private val cache = LruCache<String, Bitmap>(48)

    /** Trend masks change with every fetch, so they don't push the gauges out of [cache]. */
    private val trendCache = LruCache<Pair<List<TrendPoint>, ChartShape>, Bitmap>(8)

    /**
     * Arc from 12 o'clock, clockwise, covering [pct] percent. [inset] (0..0.5) shrinks the ring
     * toward the center, for concentric rings that share one canvas.
     */
    fun ring(pct: Int, inset: Float = 0f): Bitmap {
        val p = pct.coerceIn(0, 100)
        return cached("ring:$p:$inset") {
            draw(RING_PX, RING_PX) { c, paint ->
                if (p == 0) return@draw
                val r = ringRect(inset)
                if (p >= 100) c.drawOval(r, paint) else c.drawArc(r, -90f, 360f * p / 100f, false, paint)
            }
        }
    }

    /** Full-circle track behind [ring]. */
    fun ringTrack(inset: Float = 0f): Bitmap = cached("track:$inset") {
        draw(RING_PX, RING_PX) { c, paint -> c.drawOval(ringRect(inset), paint) }
    }

    /** Vertical bar: the bottom [pct] percent is opaque. */
    fun columnFill(pct: Int): Bitmap {
        val p = pct.coerceIn(0, 100)
        return cached("col:$p") {
            Bitmap.createBitmap(1, BAR_PX, Bitmap.Config.ALPHA_8).also { bmp ->
                val filled = BAR_PX * p / 100f
                if (filled > 0f) {
                    Canvas(bmp).drawRect(0f, BAR_PX - filled, 1f, BAR_PX.toFloat(), Paint().apply { color = Color.WHITE })
                }
            }
        }
    }

    /**
     * Pace marker for a bar: a line across it at [at] (0..1) of its length, [thickness] of the
     * length wide. Kept whole at both ends.
     */
    fun barTick(at: Float, thickness: Float, vertical: Boolean): Bitmap {
        val p = (at * 100).roundToInt().coerceIn(0, 100)
        val t = thickness.coerceIn(0f, 1f)
        return cached("tick:$p:$t:$vertical") {
            val bmp = if (vertical) Bitmap.createBitmap(1, BAR_PX, Bitmap.Config.ALPHA_8)
            else Bitmap.createBitmap(BAR_PX, 1, Bitmap.Config.ALPHA_8)
            val half = BAR_PX * t / 2f
            val c = (BAR_PX * (if (vertical) 100 - p else p) / 100f).coerceIn(half, BAR_PX - half)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            if (vertical) Canvas(bmp).drawRect(0f, c - half, 1f, c + half, paint)
            else Canvas(bmp).drawRect(c - half, 0f, c + half, 1f, paint)
            bmp
        }
    }

    /** Pace marker for a ring: a radial line across the stroke, [thickness] of the canvas wide. */
    fun ringTick(at: Float, thickness: Float): Bitmap {
        val p = (at * 100).roundToInt().coerceIn(0, 100)
        return cached("rtick:$p:$thickness") {
            draw(RING_PX, RING_PX) { c, paint ->
                paint.strokeWidth = RING_PX * thickness
                paint.strokeCap = Paint.Cap.BUTT
                val a = Math.toRadians(360.0 * p / 100 - 90)
                val mid = RING_PX / 2f
                val inner = mid - RING_PX * (RING_STROKE + 0.02f)
                val dx = cos(a).toFloat()
                val dy = sin(a).toFloat()
                c.drawLine(mid + inner * dx, mid + inner * dy, mid + mid * dx, mid + mid * dy, paint)
            }
        }
    }

    /** Usage line over a lighter area, on a frame of the whole window by 0..100%. */
    fun trend(points: List<TrendPoint>, shape: ChartShape): Bitmap = synchronized(trendCache) {
        val key = points to shape
        trendCache.get(key) ?: drawTrend(points, shape).also { trendCache.put(key, it) }
    }

    private fun drawTrend(points: List<TrendPoint>, shape: ChartShape): Bitmap =
        draw(shape.w, shape.h) { c, paint ->
            if (points.isEmpty()) return@draw
            val s = shape.stroke
            // Inset by half the stroke, so the line isn't cut in half at 0% and 100%.
            fun x(p: TrendPoint) = s / 2 + p.x * (shape.w - s)
            fun y(p: TrendPoint) = s / 2 + (1 - p.pct / 100f) * (shape.h - s)
            if (points.size == 1) {
                // First fetch of a window: a dot, since there is no line to draw yet.
                paint.style = Paint.Style.FILL
                val r = s * 1.5f
                c.drawCircle(x(points[0]).coerceIn(r, shape.w - r), y(points[0]).coerceIn(r, shape.h - r), r, paint)
                return@draw
            }
            val line = Path().apply {
                moveTo(x(points[0]), y(points[0]))
                for (p in points) lineTo(x(p), y(p))
            }
            val area = Path(line).apply {
                lineTo(x(points.last()), shape.h.toFloat())
                lineTo(x(points[0]), shape.h.toFloat())
                close()
            }
            paint.style = Paint.Style.FILL
            paint.alpha = 90
            c.drawPath(area, paint)
            paint.style = Paint.Style.STROKE
            paint.alpha = 255
            paint.strokeWidth = s
            paint.strokeJoin = Paint.Join.ROUND
            c.drawPath(line, paint)
        }

    /** Dashed diagonal from 0% at the start of the window to 100% at the reset. */
    fun paceLine(shape: ChartShape): Bitmap = cached("pace:$shape") {
        draw(shape.w, shape.h) { c, paint ->
            paint.strokeWidth = shape.stroke * 0.6f
            paint.strokeCap = Paint.Cap.BUTT
            paint.pathEffect = DashPathEffect(floatArrayOf(shape.stroke * 2.5f, shape.stroke * 2f), 0f)
            // A path, not drawLine: hardware-independent dashing.
            c.drawPath(Path().apply { moveTo(0f, shape.h.toFloat()); lineTo(shape.w.toFloat(), 0f) }, paint)
        }
    }

    private fun ringRect(inset: Float): RectF {
        val stroke = RING_PX * RING_STROKE
        val pad = stroke / 2f + RING_PX * inset
        return RectF(pad, pad, RING_PX - pad, RING_PX - pad)
    }

    private inline fun draw(w: Int, h: Int, block: (Canvas, Paint) -> Unit): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = w * RING_STROKE
            strokeCap = Paint.Cap.ROUND
        }
        block(Canvas(bmp), paint)
        return bmp
    }

    private inline fun cached(key: String, create: () -> Bitmap): Bitmap =
        synchronized(cache) { cache.get(key) ?: create().also { cache.put(key, it) } }
}
