package com.usage.claudewidget.agent

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Claude Code status, pushed by hooks on the user's computers (and Termux) through UnifiedPush.
 *
 * Each Claude Code session reports its own state; the widget shows one light for all of them.
 * Wire format (JSON, see claude-code-plugin/scripts/widget-status.sh):
 * `{"v":1,"session":"…","host":"pc","project":"repo","state":"working","message":"…","notify":true,"ts":1733370000123}`
 */
enum class AgentState(val wire: String) {
    /** Claude is running a turn. */
    WORKING("working"),
    /** Claude is blocked on the user: a permission prompt or a question. */
    WAITING("waiting"),
    /** The turn just finished; Claude is ready for the next prompt. */
    DONE("done"),
    /** Session open with nothing going on (new session, or idle after an interrupted turn). */
    IDLE("idle"),
    /** The session closed. */
    ENDED("ended");

    companion object {
        fun fromWire(s: String?): AgentState? = entries.firstOrNull { it.wire == s }
    }
}

/** What the widget's status light shows, aggregated over every live session. */
enum class AgentLight(val label: String) {
    NONE("No sessions"),
    /** Green: every session is ready for a prompt. */
    READY("Ready"),
    /** Red: at least one session is working and none needs input. */
    WORKING("Working"),
    /** Yellow: at least one session needs input. Takes priority over WORKING. */
    WAITING("Needs input"),
}

data class AgentSession(
    val id: String,
    val host: String,
    val project: String,
    val state: AgentState,
    val message: String,
    /** Sender's timestamp (ms). Orders updates of one session that arrive out of order. */
    val sentAt: Long,
    /** When this phone received the last update (ms). Drives expiry. */
    val receivedAt: Long,
    /** When the current WORKING stretch started (receive time, ms), or 0. */
    val workingSince: Long,
) {
    val label: String get() = listOf(host, project).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "Claude Code" }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("host", host).put("project", project).put("state", state.wire)
        .put("message", message).put("sentAt", sentAt).put("receivedAt", receivedAt)
        .put("workingSince", workingSince)

    companion object {
        fun fromJson(o: JSONObject): AgentSession? {
            val state = AgentState.fromWire(o.optString("state")) ?: return null
            return AgentSession(
                id = o.optString("id").ifEmpty { return null },
                host = o.optString("host"),
                project = o.optString("project"),
                state = state,
                message = o.optString("message"),
                sentAt = o.optLong("sentAt"),
                receivedAt = o.optLong("receivedAt"),
                workingSince = o.optLong("workingSince"),
            )
        }
    }
}

/** One decoded push message from a hook. */
data class AgentUpdate(
    val session: String,
    val host: String,
    val project: String,
    val state: AgentState,
    val message: String,
    val notify: Boolean,
    val sentAt: Long,
) {
    companion object {
        /** Max length kept for free-text fields; push payloads are small and so are widgets. */
        private const val MAX_TEXT = 200

        /** Parses a hook payload; null if it isn't one (or is from a newer, incompatible format). */
        fun parse(bytes: ByteArray): AgentUpdate? = runCatching {
            val o = JSONObject(String(bytes, Charsets.UTF_8))
            if (o.optInt("v", 1) != 1) return null
            val state = AgentState.fromWire(o.optString("state")) ?: return null
            AgentUpdate(
                session = o.optString("session").take(MAX_TEXT).ifEmpty { return null },
                host = o.optString("host").take(MAX_TEXT),
                project = o.optString("project").take(MAX_TEXT),
                state = state,
                message = o.optString("message").take(MAX_TEXT),
                notify = o.optBoolean("notify", true),
                sentAt = o.optLong("ts", 0L),
            )
        }.getOrNull()

        /** True for the app's own "Send test" message. */
        fun isTest(bytes: ByteArray): Boolean = runCatching {
            JSONObject(String(bytes, Charsets.UTF_8)).optString("test").isNotEmpty()
        }.getOrDefault(false)
    }
}

/** Result of applying an update: the session before and after, for the notifier. */
data class AgentTransition(val before: AgentSession?, val after: AgentSession?)

object AgentRules {
    /** Sessions with no update for this long are dropped (a crashed or closed terminal sends nothing). */
    const val SESSION_TTL_MS = 12 * 60 * 60 * 1000L

    /** Turns shorter than this don't get a "finished" notification: you were probably watching. */
    const val DONE_NOTIFY_MIN_MS = 20_000L

    fun light(sessions: Collection<AgentSession>): AgentLight = when {
        sessions.any { it.state == AgentState.WAITING } -> AgentLight.WAITING
        sessions.any { it.state == AgentState.WORKING } -> AgentLight.WORKING
        sessions.any { it.state == AgentState.DONE || it.state == AgentState.IDLE } -> AgentLight.READY
        else -> AgentLight.NONE
    }

    fun live(sessions: Collection<AgentSession>, now: Long): List<AgentSession> =
        sessions.filter { it.state != AgentState.ENDED && now - it.receivedAt < SESSION_TTL_MS }

    /**
     * Applies [u] to [current] (the session's stored record, if any). Returns null for the
     * session when it ended, and [current] unchanged for an update older than the stored one.
     */
    fun apply(current: AgentSession?, u: AgentUpdate, now: Long): AgentSession? {
        if (current != null && u.sentAt > 0 && u.sentAt < current.sentAt) return current
        if (u.state == AgentState.ENDED) return null
        val workingSince = when {
            u.state != AgentState.WORKING -> current?.workingSince ?: 0L
            current?.state == AgentState.WORKING || current?.state == AgentState.WAITING ->
                current.workingSince.takeIf { it > 0 } ?: now
            else -> now
        }
        return AgentSession(
            id = u.session,
            host = u.host.ifBlank { current?.host.orEmpty() },
            project = u.project.ifBlank { current?.project.orEmpty() },
            state = u.state,
            message = u.message,
            sentAt = maxOf(u.sentAt, current?.sentAt ?: 0L),
            receivedAt = now,
            workingSince = workingSince,
        )
    }
}

/**
 * Plain prefs (not the encrypted Storage) so the widget and the push service can read them
 * cheaply, and so tests can use them. Nothing here is secret except the endpoint URL, which
 * only lets someone push a status to this phone.
 */
class AgentStore private constructor(private val prefs: SharedPreferences) {

    /** UnifiedPush endpoint the hooks POST to, or null when not connected. */
    var endpoint: String?
        get() = prefs.getString(KEY_ENDPOINT, null)
        set(v) = prefs.edit().putString(KEY_ENDPOINT, v).apply()

    /** Last registration problem, shown in the app; cleared on a new endpoint. */
    var lastError: String?
        get() = prefs.getString(KEY_ERROR, null)
        set(v) = prefs.edit().putString(KEY_ERROR, v).apply()

    var notifyWaiting: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_WAITING, true)
        set(v) = prefs.edit().putBoolean(KEY_NOTIFY_WAITING, v).apply()

    var notifyDone: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_DONE, true)
        set(v) = prefs.edit().putBoolean(KEY_NOTIFY_DONE, v).apply()

    /** Every stored session, including expired ones; use [live] for display. */
    fun sessions(): List<AgentSession> {
        val raw = prefs.getString(KEY_SESSIONS, null) ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { AgentSession.fromJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun live(now: Long = System.currentTimeMillis()): List<AgentSession> =
        AgentRules.live(sessions(), now).sortedByDescending { it.receivedAt }

    fun light(now: Long = System.currentTimeMillis()): AgentLight = AgentRules.light(live(now))

    /** Applies one update and prunes expired sessions. Synchronized: pushes can arrive back to back. */
    @Synchronized
    fun apply(u: AgentUpdate, now: Long = System.currentTimeMillis()): AgentTransition {
        val all = AgentRules.live(sessions(), now).associateBy { it.id }.toMutableMap()
        val before = all[u.session]
        val after = AgentRules.apply(before, u, now)
        if (after == null) all.remove(u.session) else all[u.session] = after
        save(all.values)
        return AgentTransition(before, after)
    }

    fun clearSessions() {
        prefs.edit().remove(KEY_SESSIONS).apply()
    }

    private fun save(sessions: Collection<AgentSession>) {
        val a = JSONArray()
        // Bound the list: a misbehaving sender could otherwise grow it without limit.
        sessions.sortedByDescending { it.receivedAt }.take(MAX_SESSIONS).forEach { a.put(it.toJson()) }
        prefs.edit().putString(KEY_SESSIONS, a.toString()).apply()
    }

    /** Emits Unit on every change, starting with one right away. */
    fun changes(): Flow<Unit> = callbackFlow {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        prefs.registerOnSharedPreferenceChangeListener(l)
        trySend(Unit)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(l) }
    }

    companion object {
        private const val KEY_ENDPOINT = "endpoint"
        private const val KEY_ERROR = "last_error"
        private const val KEY_SESSIONS = "sessions"
        private const val KEY_NOTIFY_WAITING = "notify_waiting"
        private const val KEY_NOTIFY_DONE = "notify_done"
        private const val MAX_SESSIONS = 32

        @Volatile private var instance: AgentStore? = null

        fun get(context: Context): AgentStore = instance ?: synchronized(this) {
            instance ?: AgentStore(
                context.applicationContext.getSharedPreferences("agent_status", Context.MODE_PRIVATE)
            ).also { instance = it }
        }
    }
}
