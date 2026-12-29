package com.keepebble.companion.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.keepebble.companion.core.ObeliskUiState
import com.keepebble.companion.core.PebbleModuleSummary
import com.keepebble.companion.obelisk.ObeliskHistoryEntry
import com.keepebble.companion.obelisk.ObeliskSettings
import java.text.DateFormat
import java.util.Date

private val ObeliskTeal = Color(0xFF00AAAA)
private val ObeliskTealDark = Color(0xFF005555)
private val ObeliskGlow = Color(0xFFAAFFFF)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ObeliskScreen(
    summary: PebbleModuleSummary?,
    state: ObeliskUiState,
    onBack: () -> Unit,
    onUpdateSettings: ((ObeliskSettings) -> ObeliskSettings) -> Unit,
    onLaunchWatchapp: () -> Unit,
    onPrewarmContext: () -> Unit,
    onSubmitPrompt: (String) -> Unit,
    onClearHistory: () -> Unit,
    onRequestWriteCalendar: () -> Unit,
    onRequestSmsPerm: () -> Unit,
    onRequestContactsPerm: () -> Unit,
) {
    val context = LocalContext.current
    val s = state.settings
    val st = state.status
    var promptInput by remember { mutableStateOf("") }

    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = RxCharcoal,
                        titleContentColor = RxTextPrimary,
                        navigationIconContentColor = RxTextPrimary,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(ObeliskTealDark),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = ObeliskGlow,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("Obelisk", fontWeight = FontWeight.Bold)
                                Text(
                                    text = summary?.detailMetric ?: "Fast voice Gemini assistant",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = RxTextSecondary,
                                )
                            }
                        }
                    },
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(ObeliskTeal),
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Spacer(Modifier.height(4.dp)) }

            // Overview + Quick Actions + Test Prompt
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = RxCharcoal,
                    border = BorderStroke(1.dp, ObeliskTealDark),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Obelisk Bridge", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    text = "Voice AI with timers, alarms, SMS/Gmail context & Clairvoyance quests.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = s.enabled,
                                onCheckedChange = { en -> onUpdateSettings { it.copy(enabled = en) } },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.Black,
                                    checkedTrackColor = ObeliskTeal,
                                ),
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onLaunchWatchapp,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ObeliskTeal,
                                    contentColor = Color.Black,
                                ),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Open on Watch", fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = onPrewarmContext,
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, ObeliskTealDark),
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp), tint = ObeliskGlow)
                                Spacer(Modifier.width(6.dp))
                                Text("Prewarm", color = RxTextPrimary)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = promptInput,
                                onValueChange = { promptInput = it },
                                label = { Text("Ask Obelisk") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    val q = promptInput.trim()
                                    if (q.isNotEmpty()) {
                                        promptInput = ""
                                        onSubmitPrompt(q)
                                    }
                                },
                                enabled = promptInput.isNotBlank() && !state.thinking,
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Send prompt",
                                    tint = if (promptInput.isNotBlank() && !state.thinking) ObeliskTeal else RxTextSecondary,
                                )
                            }
                        }

                        state.lastStatusNote?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (note.startsWith("Error")) RxErrorRed else ObeliskGlow,
                            )
                        }
                    }
                }
            }

            // Integration Readiness Chips
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = RxCharcoal,
                    border = BorderStroke(1.dp, RxBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Integrations", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ReadinessChip("Gemini Key", st.hasGeminiKey)
                            ReadinessChip("Clairvoyance", st.hasClairvoyanceLink)
                            ReadinessChip("SMS (${st.cachedSmsCount})", st.hasSmsPerm, onClick = if (!st.hasSmsPerm) onRequestSmsPerm else null)
                            ReadinessChip("Contacts", st.hasContactsPerm, onClick = if (!st.hasContactsPerm) onRequestContactsPerm else null)
                            ReadinessChip("Calendar Write", st.hasCalendarWritePerm, onClick = if (!st.hasCalendarWritePerm) onRequestWriteCalendar else null)
                            ReadinessChip("Google Keep", st.hasKeepSignedIn)
                            ReadinessChip(
                                "DND / Mute",
                                st.hasDndPolicyAccess,
                                onClick = if (!st.hasDndPolicyAccess) {
                                    {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        }
                                    }
                                } else null,
                            )
                        }
                    }
                }
            }

            // Behavior & Context Settings
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = RxCharcoal,
                    border = BorderStroke(1.dp, RxBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Behavior & Sources", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                        ObeliskToggleRow(
                            title = "Clairvoyance Quest Prompts",
                            subtitle = "Automatically prompt in Clairvoyance 30s after detecting a task",
                            checked = s.clairvoyanceQuestPromptsEnabled,
                            onChange = { v -> onUpdateSettings { it.copy(clairvoyanceQuestPromptsEnabled = v) } },
                        )
                        ObeliskToggleRow(
                            title = "Auto-Open Links & Long Replies",
                            subtitle = "Open links, image searches & long answers on Android",
                            checked = s.autoOpenOnPhone,
                            onChange = { v -> onUpdateSettings { it.copy(autoOpenOnPhone = v) } },
                        )
                        ObeliskToggleRow(
                            title = "Instant Fast-Path Commands",
                            subtitle = "Handle timers, alarms, mute & watchapp launches locally (<100ms)",
                            checked = s.fastPathEnabled,
                            onChange = { v -> onUpdateSettings { it.copy(fastPathEnabled = v) } },
                        )
                        HorizontalDivider(color = RxBorder)
                        ObeliskToggleRow(
                            title = "SMS Context",
                            subtitle = "Answer questions about recent texts (last 21 days)",
                            checked = s.useSmsContext,
                            onChange = { v -> onUpdateSettings { it.copy(useSmsContext = v) } },
                        )
                        ObeliskToggleRow(
                            title = "Gmail Context",
                            subtitle = "Reuse cached Gmail snippets from Clairvoyance or Core",
                            checked = s.useGmailContext,
                            onChange = { v -> onUpdateSettings { it.copy(useGmailContext = v) } },
                        )
                        ObeliskToggleRow(
                            title = "Calendar & Keep Context",
                            subtitle = "Read upcoming events and shopping/grocery lists",
                            checked = s.useCalendarContext && s.useKeepContext,
                            onChange = { v ->
                                onUpdateSettings { it.copy(useCalendarContext = v, useKeepContext = v) }
                            },
                        )
                    }
                }
            }

            // Conversation History header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Conversation History (${state.history.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = ObeliskGlow,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.history.isNotEmpty()) {
                        TextButton(onClick = onClearHistory) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp), tint = RxTextSecondary)
                            Spacer(Modifier.width(4.dp))
                            Text("Clear", color = RxTextSecondary)
                        }
                    }
                }
            }

            if (state.history.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = RxCharcoal,
                        border = BorderStroke(1.dp, RxBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "No conversations yet. Open Obelisk on your Pebble and press Select to speak, or ask above.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            } else {
                items(state.history, key = { it.turnId }) { entry ->
                    HistoryCard(
                        entry = entry,
                        highlighted = entry.turnId == state.highlightedTurnId,
                        onOpenUrl = { url ->
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                    )
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun ReadinessChip(label: String, ok: Boolean, onClick: (() -> Unit)? = null) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (ok) ObeliskTealDark.copy(alpha = 0.55f) else RxCharcoalElevated,
        border = BorderStroke(1.dp, if (ok) ObeliskTeal else RxAmber),
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    ) {
        Text(
            text = if (ok) "OK · $label" else "Tap · $label",
            style = MaterialTheme.typography.labelSmall,
            color = if (ok) ObeliskGlow else RxAmber,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun ObeliskToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = ObeliskTeal,
            ),
        )
    }
}

@Composable
private fun HistoryCard(
    entry: ObeliskHistoryEntry,
    highlighted: Boolean,
    onOpenUrl: (String) -> Unit,
) {
    var expanded by remember(entry.turnId, highlighted) { mutableStateOf(highlighted) }
    val timeStr = remember(entry.timestampMs) {
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(entry.timestampMs))
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = RxCharcoal,
        border = BorderStroke(1.dp, if (highlighted) ObeliskTeal else RxBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.prompt,
                    fontWeight = FontWeight.Bold,
                    color = RxTextPrimary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${timeStr} · ${entry.latencyMs}ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (entry.usedFastPath) ObeliskGlow else RxTextSecondary,
                )
            }
            Text(
                text = entry.watchReply,
                style = MaterialTheme.typography.bodyMedium,
                color = ObeliskGlow,
            )
            if (entry.actionBadge.isNotBlank() || !entry.questTitle.isNullOrBlank()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (entry.actionBadge.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = ObeliskTealDark,
                        ) {
                            Text(
                                text = entry.actionBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (!entry.questTitle.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = RxRedContainer,
                        ) {
                            Text(
                                text = "Quest: ${entry.questTitle}",
                                style = MaterialTheme.typography.labelSmall,
                                color = RxTextPrimary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
            if (expanded && entry.phoneDetail.isNotBlank()) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = RxBorder)
                Text(
                    text = entry.phoneDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = RxTextSecondary,
                )
            }
            if (!entry.openUrl.isNullOrBlank()) {
                TextButton(
                    onClick = { onOpenUrl(entry.openUrl) },
                ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp), tint = ObeliskTeal)
                    Spacer(Modifier.width(4.dp))
                    Text("Open link", color = ObeliskTeal)
                }
            }
        }
    }
}
