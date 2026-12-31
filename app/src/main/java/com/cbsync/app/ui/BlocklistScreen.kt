package com.cbsync.app.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.cbsync.app.notifications.BlocklistStore
import com.cbsync.app.notifications.ChatMatchType
import com.cbsync.app.notifications.RecentNotificationEntity
import com.cbsync.app.notifications.matchTypeEnum
import com.cbsync.app.service.RideService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun BlocklistScreen(service: RideService?) {
    val context = LocalContext.current

    if (service == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Starting CBSync service…")
        }
        return
    }

    val scope = rememberCoroutineScope()
    val store = service.blocklistStore
    val appRules by store.appRules.collectAsState()
    val blockedChats by store.blockedChats.collectAsState()
    val recentNotifications by store.recentNotifications.collectAsState()

    var newAppPackage by rememberSaveable { mutableStateOf("") }
    var newChatName by rememberSaveable { mutableStateOf("") }
    var newMatchType by rememberSaveable { mutableStateOf(ChatMatchType.EXACT) }
    var hasNotificationAccess by remember { mutableStateOf(service.mediaBridge.hasNotificationAccess()) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotificationAccess = service.mediaBridge.hasNotificationAccess()
                service.mediaBridge.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val timeFormat = remember {
        SimpleDateFormat("MMM d, HH:mm:ss", Locale.US)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Notifications & Blocklist",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )

        Card(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SettingRow(
                    "Notification access",
                    if (hasNotificationAccess) "Granted" else "Not granted",
                )
                Text(
                    text = "Required for notification filtering, recent-notification picker, " +
                        "Google Maps navigation parsing and active media sessions.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!hasNotificationAccess) {
                    Button(
                        onClick = { openNotificationAccessSettings(context) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Open Notification Access Settings")
                    }
                } else {
                    OutlinedButton(
                        onClick = {
                            hasNotificationAccess = service.mediaBridge.hasNotificationAccess()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Refresh Access Status")
                    }
                }
            }
        }

        // ---- App toggles ----
        Card(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Monitored Apps",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "WhatsApp and Discord are ready by default. Turn an app off to block " +
                        "all of its notifications silently, or add another messaging package below.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (appRules.isEmpty()) {
                    Text("Loading app rules…", style = MaterialTheme.typography.bodySmall)
                }
                appRules.forEach { rule ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = rule.label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "${rule.packageName} · ${if (rule.enabled) "Enabled" else "Blocked"}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        Switch(
                            checked = rule.enabled,
                            onCheckedChange = { checked ->
                                scope.launch { store.setAppEnabled(rule.packageName, checked) }
                            },
                        )
                    }
                }
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = newAppPackage,
                        onValueChange = { newAppPackage = it },
                        label = { Text("Package name") },
                        placeholder = { Text("com.google.android.apps.messaging") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            val pkg = newAppPackage.trim()
                            if (pkg.isEmpty()) return@Button
                            scope.launch {
                                store.addApp(pkg)
                                newAppPackage = ""
                                Toast.makeText(context, "Added $pkg", Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = newAppPackage.isNotBlank(),
                    ) {
                        Text("Add")
                    }
                }
            }
        }

        // ---- Manual blocked chat/group rules ----
        Card(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Blocked Chats / Groups",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Matches EXTRA_CONVERSATION_TITLE / EXTRA_TITLE case-insensitively.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = newChatName,
                    onValueChange = { newChatName = it },
                    label = { Text("Chat or group name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Match:",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    ChatMatchType.entries.forEach { type ->
                        Row(
                            modifier = Modifier
                                .clickable { newMatchType = type }
                                .padding(start = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = newMatchType == type,
                                onClick = { newMatchType = type },
                            )
                            Text(type.label, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Button(
                    onClick = {
                        val name = newChatName.trim()
                        if (name.isEmpty()) return@Button
                        scope.launch {
                            val added = store.addBlockedChat(
                                conversationName = name,
                                packageName = BlocklistStore.GLOBAL_PACKAGE,
                                matchType = newMatchType,
                            )
                            newChatName = ""
                            if (!added) {
                                Toast.makeText(context, "Already blocked", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    enabled = newChatName.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Add Blocked Chat/Group")
                }

                if (blockedChats.isEmpty()) {
                    Text(
                        text = "No blocked chats yet.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    blockedChats.forEach { rule ->
                        val scopeLabel = rule.packageName.ifBlank {
                            "all monitored apps"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = rule.conversationName,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    text = "${rule.matchTypeEnum().label} · $scopeLabel",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            TextButton(
                                onClick = {
                                    scope.launch { store.deleteBlockedChat(rule.id) }
                                },
                            ) {
                                Text("Delete")
                            }
                        }
                    }
                }
            }
        }

        // ---- Recent notifications one-tap block picker ----
        Card(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Recent Notifications",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { scope.launch { store.clearRecentNotifications() } },
                        enabled = recentNotifications.isNotEmpty(),
                    ) {
                        Text("Clear")
                    }
                }
                Text(
                    text = "Last 30 incoming messages (package, chat and time only — message " +
                        "bodies are not stored). Tap Block to block that chat for its app.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (recentNotifications.isEmpty()) {
                    Text(
                        text = "No recent notifications yet.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                recentNotifications.forEach { recent ->
                    RecentNotificationRow(
                        recent = recent,
                        appLabel = runCatching {
                            service.mediaAppSelector.labelFor(recent.packageName)
                        }.getOrDefault(recent.packageName),
                        timeText = timeFormat.format(Date(recent.timestamp)),
                        onBlock = {
                            scope.launch {
                                store.addBlockedChat(
                                    conversationName = recent.conversationTitle,
                                    packageName = recent.packageName,
                                    matchType = ChatMatchType.EXACT,
                                )
                                Toast.makeText(
                                    context,
                                    "Blocked ${recent.conversationTitle}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun RecentNotificationRow(
    recent: RecentNotificationEntity,
    appLabel: String,
    timeText: String,
    onBlock: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = recent.conversationTitle,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "$appLabel (${recent.packageName}) · $timeText",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        OutlinedButton(onClick = onBlock) {
            Text("Block")
        }
    }
}
