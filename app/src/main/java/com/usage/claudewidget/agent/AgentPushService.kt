package com.usage.claudewidget.agent

import android.app.Activity
import android.content.Context
import android.util.Log
import com.usage.claudewidget.widget.UsageWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage
import java.util.concurrent.TimeUnit

/**
 * Receives Claude Code status pushes. A UnifiedPush distributor (ntfy) holds the one
 * connection to the push server and wakes this service for each message, so the app keeps
 * no socket of its own and needs no backend.
 */
class AgentPushService : PushService() {

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val store = AgentStore.get(this)
        store.endpoint = endpoint.url
        store.lastError = null
    }

    override fun onMessage(message: PushMessage, instance: String) {
        // Hooks send plain JSON; a distributor that decrypted Web Push gives us the same bytes.
        val bytes = message.content
        val app = applicationContext
        if (AgentUpdate.isTest(bytes)) {
            AgentNotifier.postTest(app)
            return
        }
        val update = AgentUpdate.parse(bytes) ?: run {
            Log.w(TAG, "Ignoring push that isn't a Claude Code status (${bytes.size} bytes)")
            return
        }
        val transition = AgentStore.get(app).apply(update)
        AgentNotifier.onTransition(app, transition, update.notify)
        scope.launch { runCatching { UsageWidget.updateAll(app) } }
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        AgentStore.get(this).lastError = when (reason) {
            FailedReason.NETWORK -> "No network. Try again."
            FailedReason.ACTION_REQUIRED -> "The push app needs attention: open it and try again."
            FailedReason.VAPID_REQUIRED -> "This push service requires VAPID, which is not supported."
            FailedReason.INTERNAL_ERROR -> "Registration failed. Try again."
        }
    }

    override fun onUnregistered(instance: String) {
        val store = AgentStore.get(this)
        store.endpoint = null
        store.lastError = "Disconnected by the push app."
    }

    companion object {
        private const val TAG = "AgentPush"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}

/** Connecting, disconnecting and testing the push channel, for the settings screen. */
object AgentPush {
    const val NTFY_PACKAGE = "io.heckel.ntfy"
    private const val DISTRIBUTOR_NOTE = "Claude Code status for the Claude Usage widget"

    private val http by lazy {
        OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
    }

    /** Installed UnifiedPush distributors (package names). */
    fun distributors(context: Context): List<String> = UnifiedPush.getDistributors(context)

    /**
     * Picks a distributor (the user's default, or asks) and registers. The endpoint arrives
     * later in [AgentPushService.onNewEndpoint]. [onResult] gets an error message, or null.
     */
    fun connect(activity: Activity, onResult: (String?) -> Unit) {
        val store = AgentStore.get(activity)
        store.lastError = null
        UnifiedPush.tryUseCurrentOrDefaultDistributor(activity) { ok ->
            if (!ok) {
                // No default chosen: fall back to an installed distributor, preferring ntfy.
                val all = distributors(activity)
                val pick = all.firstOrNull { it == NTFY_PACKAGE } ?: all.firstOrNull()
                if (pick == null) {
                    onResult("Install a UnifiedPush app such as ntfy first.")
                    return@tryUseCurrentOrDefaultDistributor
                }
                UnifiedPush.saveDistributor(activity, pick)
            }
            runCatching { UnifiedPush.register(activity, messageForDistributor = DISTRIBUTOR_NOTE) }
                .onSuccess { onResult(null) }
                .onFailure { onResult("Registration failed: ${it.message}") }
        }
    }

    fun disconnect(context: Context) {
        runCatching { UnifiedPush.unregister(context) }
        val store = AgentStore.get(context)
        store.endpoint = null
        store.lastError = null
    }

    fun distributorName(context: Context): String? {
        val pkg = UnifiedPush.getAckDistributor(context) ?: return null
        return runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }

    /** POSTs a test message to our own endpoint, the same way the hooks do. Returns an error, or null. */
    suspend fun sendTest(endpoint: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(endpoint)
                .post("""{"test":"ping"}""".toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { r ->
                if (r.isSuccessful) null else "Push server answered HTTP ${r.code}."
            }
        }.getOrElse { "Could not reach the push server: ${it.message}" }
    }
}
