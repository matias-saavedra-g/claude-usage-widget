package com.usage.claudewidget.widget

import android.content.Context
import android.text.format.DateFormat
import androidx.glance.GlanceId
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import com.usage.claudewidget.data.AuthState
import com.usage.claudewidget.data.Sample
import com.usage.claudewidget.data.Storage
import com.usage.claudewidget.data.UsageHistory
import com.usage.claudewidget.data.WindowKind
import java.util.Date
import kotlin.math.roundToInt

class UsageWidget : GlanceAppWidget() {

    // One layout per size class (see WidgetSizes); Glance picks the largest that fits.
    override val sizeMode = SizeMode.Responsive(WidgetSizes.responsive)

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        provideContent {
            GlanceTheme {
                // Read inside the composition so updates pick up new data and settings.
                val config = WidgetConfigStore.get(context).get(appWidgetId)
                UsageWidgetContent(readState(context, config), config)
            }
        }
    }

    companion object {
        suspend fun updateAll(context: Context) = UsageWidget().updateAll(context)

        /** Samples behind the trend charts, kept until the next fetch. */
        @Volatile private var trendSamples: Pair<Long, List<Sample>>? = null

        /** The composition runs once per size class, so the history is read once per fetch. */
        private fun samplesFor(context: Context, fetchedAt: Long): List<Sample> {
            trendSamples?.let { (key, samples) -> if (key == fetchedAt) return samples }
            // The chart is optional; a history that can't be read must not break the widget.
            return runCatching {
                UsageHistory.get(context).recent(fetchedAt - WindowKind.WEEKLY.lengthMs)
            }.getOrDefault(emptyList()).also { trendSamples = fetchedAt to it }
        }

        /** [config] decides whether the history for the trend charts is read. */
        fun readState(context: Context, config: WidgetConfig = WidgetConfig.DEFAULT): WidgetState {
            val s = Storage.get(context)
            val now = System.currentTimeMillis()
            val samples = if (config.style == WidgetStyle.TREND && s.hasSnapshot) samplesFor(context, s.fetchedAt) else null
            fun trend(kind: WindowKind, util: Float, reset: Long) =
                samples?.let { trendPoints(it, kind, reset, util, s.fetchedAt, now) }.orEmpty()
            return WidgetState(
                needsLogin = !s.isLoggedIn || s.authState == AuthState.NEEDS_LOGIN,
                hasData = s.hasSnapshot,
                fiveHourPct = s.fiveHourUtil.coerceAtLeast(0f).roundToInt(),
                fiveHourResets = TimeFmt.resetsIn(s.fiveHourReset, now),
                sevenDayPct = s.sevenDayUtil.coerceAtLeast(0f).roundToInt(),
                sevenDayResets = TimeFmt.resetsIn(s.sevenDayReset, now),
                stale = TimeFmt.isStale(s.fetchedAt, now),
                updatedAt = if (s.fetchedAt > 0L) DateFormat.getTimeFormat(context).format(Date(s.fetchedAt)) else "",
                fiveHourElapsed = elapsedFraction(s.fiveHourReset, WindowKind.FIVE_HOUR.lengthMs, now),
                sevenDayElapsed = elapsedFraction(s.sevenDayReset, WindowKind.WEEKLY.lengthMs, now),
                fiveHourTrend = trend(WindowKind.FIVE_HOUR, s.fiveHourUtil, s.fiveHourReset),
                sevenDayTrend = trend(WindowKind.WEEKLY, s.sevenDayUtil, s.sevenDayReset),
            )
        }
    }
}
