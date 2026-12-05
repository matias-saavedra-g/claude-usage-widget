package com.usage.claudewidget.agent

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.usage.claudewidget.R
import com.usage.claudewidget.ui.MainActivity

/**
 * Notifications for Claude Code sessions: one per session, replaced as its state changes.
 * "Needs input" is high priority (heads-up); "finished" is normal. Each has its own channel,
 * so the user can also mute either one in the system settings.
 */
object AgentNotifier {
    private const val CHANNEL_INPUT = "agent_input"
    private const val CHANNEL_DONE = "agent_done"
    private const val GROUP = "claude_code"
    private const val TEST_ID = 0x7E57

    fun onTransition(context: Context, t: AgentTransition, notifyAllowed: Boolean, now: Long = System.currentTimeMillis()) {
        val after = t.after
        val id = t.before?.id ?: after?.id ?: return
        val store = AgentStore.get(context)
        when (after?.state) {
            AgentState.WAITING -> {
                if (notifyAllowed && store.notifyWaiting && t.before?.state != AgentState.WAITING) {
                    post(
                        context, id, CHANNEL_INPUT,
                        title = "Claude needs your input",
                        text = after.message.ifBlank { "Waiting for you" },
                        sub = after.label,
                        high = true,
                    )
                }
            }
            AgentState.DONE -> {
                val since = t.before?.workingSince ?: 0L
                val long = since <= 0L || now - since >= AgentRules.DONE_NOTIFY_MIN_MS
                if (notifyAllowed && store.notifyDone && long && t.before?.state != AgentState.DONE) {
                    val took = if (since > 0L) " in ${duration(now - since)}" else ""
                    post(
                        context, id, CHANNEL_DONE,
                        title = "Claude finished$took",
                        text = after.message.ifBlank { "Ready for your next prompt" },
                        sub = after.label,
                        high = false,
                    )
                } else {
                    cancel(context, id)
                }
            }
            // Working again, idle or ended: whatever we said before is no longer true.
            else -> cancel(context, id)
        }
    }

    fun postTest(context: Context) {
        post(context, null, CHANNEL_INPUT, "Claude Code status works", "Test message received through UnifiedPush.", "", high = true)
    }

    fun cancelAll(context: Context) {
        val nm = NotificationManagerCompat.from(context)
        AgentStore.get(context).sessions().forEach { nm.cancel(notificationId(it.id)) }
    }

    private fun cancel(context: Context, sessionId: String) {
        NotificationManagerCompat.from(context).cancel(notificationId(sessionId))
    }

    private fun post(context: Context, sessionId: String?, channel: String, title: String, text: String, sub: String, high: Boolean) {
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return
        ensureChannels(context)
        val open = PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_star)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .apply { if (sub.isNotBlank()) setSubText(sub) }
            .setContentIntent(open)
            .setAutoCancel(true)
            .setGroup(GROUP)
            .setCategory(if (high) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_STATUS)
            .setPriority(if (high) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            nm.notify(sessionId?.let(::notificationId) ?: TEST_ID, n)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted.
        }
    }

    private fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_INPUT, context.getString(R.string.agent_channel_input), NotificationManager.IMPORTANCE_HIGH)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, context.getString(R.string.agent_channel_done), NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    /** Stable per-session ID, away from the app's other notification IDs (5 = reset). */
    private fun notificationId(sessionId: String): Int = 10_000 + (sessionId.hashCode() and 0x3FFFFFFF) % 1_000_000

    private fun duration(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 -> "${s}s"
            s < 3600 -> "${s / 60}m"
            else -> "${s / 3600}h ${s % 3600 / 60}m"
        }
    }
}
