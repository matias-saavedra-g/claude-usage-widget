package com.usage.claudewidget.widget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.usage.claudewidget.data.Sample
import com.usage.claudewidget.data.UsageHistory
import com.usage.claudewidget.data.UsageSnapshot
import com.usage.claudewidget.data.Window
import com.usage.claudewidget.data.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Data behind the pace marker and the trend charts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetTrendTest {

    private val hour = 3_600_000L
    private val length = WindowKind.FIVE_HOUR.lengthMs
    private val now = 1_800_000_000_000L

    @Test
    fun elapsedOnlyInsideAnActiveWindow() {
        assertEquals(0.6f, elapsedFraction(now + 2 * hour, length, now)!!, 1e-4f)
        assertEquals(0f, elapsedFraction(now + length, length, now)!!, 1e-4f)
        assertNull("unknown reset", elapsedFraction(0L, length, now))
        assertNull("already reset", elapsedFraction(now, length, now))
        assertNull("further than a window", elapsedFraction(now + length + 1, length, now))
    }

    @Test
    fun trendKeepsOnlyTheCurrentWindow() {
        val reset = now + 2 * hour // opened 3 h ago
        fun s(t: Long, pct: Float, r: Long) = Sample(t, pct, r, 50f, now + 24 * hour)
        val samples = listOf(
            s(now - 4 * hour, 95f, reset - length), // previous window
            s(now - 2 * hour, 10f, reset + 300), // reset times drift by milliseconds
            s(now - hour, 20f, reset),
            s(now, 30f, reset), // the snapshot itself: not drawn twice
        )
        val points = trendPoints(samples, WindowKind.FIVE_HOUR, reset, 30f, now, now)
        assertEquals(listOf(10f, 20f, 30f), points.map { it.pct })
        assertEquals(listOf(0.2f, 0.4f, 0.6f), points.map { Math.round(it.x * 1000) / 1000f })

        assertTrue(trendPoints(samples, WindowKind.FIVE_HOUR, now - 1, 30f, now, now).isEmpty())
        assertEquals(1, trendPoints(emptyList(), WindowKind.FIVE_HOUR, reset, 30f, now, now).size)
    }

    @Test
    fun recentReadsTheTailAcrossChunks() {
        val history = UsageHistory.get(ApplicationProvider.getApplicationContext<Context>())
        assertTrue(history.recent(0L).isEmpty())
        // About 150 KB: more than one 64 KB chunk.
        val rows = 3000
        for (i in 0 until rows) {
            val t = now - (rows - 1 - i) * 60_000L
            history.append(UsageSnapshot(Window(i % 100f, now + hour), Window(1f, now + 24 * hour), t))
        }
        for (count in listOf(1, 10, 2000, rows)) {
            val since = now - (count - 1) * 60_000L
            assertEquals(history.load().filter { it.t >= since }, history.recent(since))
            assertEquals(count, history.recent(since).size)
        }
        assertEquals(rows, history.recent(0L).size)
    }
}
