package com.usage.claudewidget.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.usage.claudewidget.R
import com.usage.claudewidget.agent.AgentLight
import com.usage.claudewidget.agent.AgentNotifier
import com.usage.claudewidget.agent.AgentPush
import com.usage.claudewidget.agent.AgentRules
import com.usage.claudewidget.agent.AgentSession
import com.usage.claudewidget.agent.AgentState
import com.usage.claudewidget.agent.AgentStore
import com.usage.claudewidget.widget.UsageWidget
import kotlinx.coroutines.launch

private const val PLUGIN_HELP =
    "On each computer (and in Termux), run in Claude Code:\n" +
        "/plugin marketplace add matias-saavedra-g/claude-usage-widget\n" +
        "/plugin install claude-widget-status@claude-usage-widget\n" +
        "Then save the URL below in ~/.claude/claude-widget-url, or set it as CLAUDE_WIDGET_URL."

private data class AgentUi(
    val endpoint: String?,
    val error: String?,
    val distributor: String?,
    val hasDistributor: Boolean,
    val sessions: List<AgentSession>,
    val light: AgentLight,
    val notifyWaiting: Boolean,
    val notifyDone: Boolean,
)

private fun readAgentUi(context: Context, store: AgentStore): AgentUi {
    val live = store.live()
    return AgentUi(
        endpoint = store.endpoint,
        error = store.lastError,
        distributor = AgentPush.distributorName(context),
        hasDistributor = AgentPush.distributors(context).isNotEmpty(),
        sessions = live,
        light = AgentRules.light(live),
        notifyWaiting = store.notifyWaiting,
        notifyDone = store.notifyDone,
    )
}

/** Connects Claude Code hooks to the widget's status light and notifications. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentSection() {
    val context = LocalContext.current
    val store = remember { AgentStore.get(context) }
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }

    // Follows pushes and registration results as they land.
    val ui by produceState(readAgentUi(context, store)) {
        store.changes().collect { value = readAgentUi(context, store) }
    }

    Section(
        title = "Claude Code status",
        body = "Hooks in Claude Code on your computers and in Termux report each session here: " +
            "a light on the widget (red working, yellow needs input, green ready) and " +
            "notifications. Messages travel through UnifiedPush, delivered by the ntfy app, so " +
            "no server of your own is needed. Turn the light on in each widget's settings.",
    ) {
        val endpoint = ui.endpoint
        when {
            !ui.hasDistributor && endpoint == null -> {
                Text(
                    "Install ntfy (or another UnifiedPush app) to receive the messages.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                FilledTonalButton(onClick = { openNtfyStore(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Get ntfy")
                }
            }
            endpoint == null -> {
                Button(
                    onClick = {
                        val activity = context.findActivity() ?: return@Button
                        message = "Connecting…"
                        AgentPush.connect(activity) { err -> message = err ?: "Waiting for the push app…" }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Connect") }
            }
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LightDot(ui.light)
                    Text(
                        "${ui.light.label} · via ${ui.distributor ?: "UnifiedPush"}",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Text("Push URL", style = MaterialTheme.typography.labelLarge)
                SelectionContainer {
                    Text(endpoint, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { copy(context, "Push URL", endpoint) }) { Text("Copy URL") }
                    OutlinedButton(onClick = { share(context, endpoint) }) { Text("Share") }
                    OutlinedButton(onClick = {
                        scope.launch {
                            message = "Sending test…"
                            message = AgentPush.sendTest(endpoint) ?: "Test sent: a notification should appear."
                        }
                    }) { Text("Send test") }
                }
                Text(
                    PLUGIN_HELP,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        copy(context, "Setup command", "mkdir -p ~/.claude && printf '%s\\n' '$endpoint' > ~/.claude/claude-widget-url")
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Copy setup command (bash, Termux)") }

                SwitchRow("Notify when Claude needs input", ui.notifyWaiting) { store.notifyWaiting = it }
                SwitchRow("Notify when Claude finishes", ui.notifyDone) { store.notifyDone = it }

                if (ui.sessions.isEmpty()) {
                    Text(
                        "No sessions yet. Start Claude Code on a computer with the plugin installed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text("Sessions", style = MaterialTheme.typography.labelLarge)
                    ui.sessions.forEach { SessionRow(it) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (ui.sessions.isNotEmpty()) {
                        TextButton(onClick = {
                            AgentNotifier.cancelAll(context)
                            store.clearSessions()
                            scope.launch { UsageWidget.updateAll(context) }
                        }) { Text("Clear sessions") }
                    }
                    TextButton(onClick = {
                        AgentPush.disconnect(context)
                        message = "Disconnected. Hooks posting to the old URL no longer reach this phone."
                    }) { Text("Disconnect") }
                }
            }
        }
        val status = ui.error ?: message
        if (status.isNotEmpty()) {
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, onValueChange = onChange, role = Role.Switch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SessionRow(s: AgentSession) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LightDot(
            when (s.state) {
                AgentState.WORKING -> AgentLight.WORKING
                AgentState.WAITING -> AgentLight.WAITING
                else -> AgentLight.READY
            }
        )
        Column(Modifier.weight(1f)) {
            Text(s.label, style = MaterialTheme.typography.bodyMedium)
            val detail = when (s.state) {
                AgentState.WORKING -> "Working"
                AgentState.WAITING -> s.message.ifBlank { "Needs input" }
                AgentState.DONE -> "Finished"
                AgentState.IDLE -> "Ready"
                AgentState.ENDED -> "Ended"
            }
            Text(
                "$detail · ${ago(System.currentTimeMillis() - s.receivedAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LightDot(light: AgentLight) {
    val color = when (light) {
        AgentLight.WORKING -> colorResource(R.color.agent_working)
        AgentLight.WAITING -> colorResource(R.color.agent_waiting)
        AgentLight.READY -> colorResource(R.color.agent_ready)
        AgentLight.NONE -> Color.Gray
    }
    Box(Modifier.size(12.dp).background(color, CircleShape))
}

private fun ago(ms: Long): String {
    val m = ms / 60_000
    return when {
        m < 1 -> "just now"
        m < 60 -> "${m}m ago"
        else -> "${m / 60}h ${m % 60}m ago"
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun copy(context: Context, label: String, text: String) {
    val clip = ClipData.newPlainText(label, text)
    // The URL lets anyone push to this phone: keep it out of clipboard previews.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }
}

private fun share(context: Context, url: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
    context.startActivity(Intent.createChooser(send, "Send the push URL to your computer"))
}

private fun openNtfyStore(context: Context) {
    val pkg = AgentPush.NTFY_PACKAGE
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/$pkg/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
