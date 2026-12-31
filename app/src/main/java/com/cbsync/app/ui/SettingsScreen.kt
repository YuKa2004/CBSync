package com.cbsync.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.cbsync.app.data.MediaAppMode
import com.cbsync.app.input.GestureMapping
import com.cbsync.app.media.MediaAppInfo
import com.cbsync.app.notifications.RideNotificationListener
import com.cbsync.app.service.RideService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(service: RideService?) {
    val context = LocalContext.current

    if (service == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Starting CBSync service…")
        }
        return
    }

    val scope = rememberCoroutineScope()
    val settings by service.settingsStore.settings.collectAsState()
    val mediaState by service.mediaBridge.state.collectAsState()
    val ttsStatus by service.ttsEngine.status.collectAsState()
    var appsRefresh by remember { mutableStateOf(0) }
    var assistantRefresh by remember { mutableStateOf(0) }
    val discoveredApps by produceState(
        initialValue = emptyList<MediaAppInfo>(),
        key1 = settings.showAllApps,
        key2 = appsRefresh,
    ) {
        value = withContext(Dispatchers.IO) {
            service.mediaAppSelector.discoverApps(settings.showAllApps)
        }
    }
    val overlayGranted by produceState(
        initialValue = service.assistantTrigger.hasOverlayPermission(),
        key1 = assistantRefresh,
    ) {
        value = service.assistantTrigger.hasOverlayPermission()
    }
    val assistantAvailable by produceState(
        initialValue = service.assistantTrigger.isAssistantAvailable(),
        key1 = assistantRefresh,
    ) {
        value = service.assistantTrigger.isAssistantAvailable()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                service.mediaBridge.refresh()
                assistantRefresh++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        service.mediaBridge.refresh()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )

        MediaAppCard(
            service = service,
            context = context,
            mediaState = mediaState,
            settings = settings,
            discoveredApps = discoveredApps,
            scope = scope,
            onRefreshApps = { appsRefresh++ },
        )

        TtsCard(service = service, ttsStatus = ttsStatus)

        NavigationAnnouncementCard(service = service, settings = settings, scope = scope)

        AssistantCard(
            service = service,
            overlayGranted = overlayGranted,
            assistantAvailable = assistantAvailable,
            onRefresh = { assistantRefresh++ },
        )

        GestureMappingCard()
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun MediaAppCard(
    service: RideService,
    context: Context,
    mediaState: com.cbsync.app.media.MediaState,
    settings: com.cbsync.app.data.AppSettings,
    discoveredApps: List<MediaAppInfo>,
    scope: kotlinx.coroutines.CoroutineScope,
    onRefreshApps: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Media App",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            SettingRow(
                "Notification access",
                if (mediaState.hasNotificationAccess) "Granted" else "Not granted",
            )
            if (!mediaState.hasNotificationAccess) {
                Text(
                    text = "Notification access is required to observe active media sessions and control playback. " +
                        "Preferred App launcher dispatch still works without it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Button(
                    onClick = { openNotificationAccessSettings(context) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Open Notification Access Settings")
                }
            }
            SettingRow("Mode", settings.mediaAppMode.label)
            SettingRow("Active player", mediaState.activeAppLabel ?: "None")
            if (!mediaState.title.isNullOrBlank()) {
                SettingRow(
                    "Track",
                    listOfNotNull(mediaState.title, mediaState.artist)
                        .filter { it.isNotBlank() }
                        .joinToString(" — "),
                )
            }
            SettingRow("Playback", if (mediaState.isPlaying) "Playing" else "Paused / idle")
            SettingRow(
                "Volume",
                mediaState.volumePercent?.let { pct ->
                    if (mediaState.isMuted) "$pct% (muted)" else "$pct%"
                } ?: "—",
            )
            SettingRow("Active sessions", mediaState.sessionCount.toString())

            HorizontalDivider()

            ModeOption(
                title = MediaAppMode.AUTO.label,
                description = "Controls whichever MediaSession is currently active or most recently used.",
                selected = settings.mediaAppMode == MediaAppMode.AUTO,
                onSelect = {
                    scope.launch { service.settingsStore.setMediaAppMode(MediaAppMode.AUTO) }
                },
            )
            ModeOption(
                title = MediaAppMode.PREFERRED.label,
                description = "Always targets the selected app; launches/dispatches play if it has no active session.",
                selected = settings.mediaAppMode == MediaAppMode.PREFERRED,
                onSelect = {
                    scope.launch { service.settingsStore.setMediaAppMode(MediaAppMode.PREFERRED) }
                },
            )

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Show all installed apps", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Include modded/patched apps that don't advertise standard media intents.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = settings.showAllApps,
                    onCheckedChange = { checked ->
                        scope.launch { service.settingsStore.setShowAllApps(checked) }
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Preferred app:",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = settings.preferredPackage?.let { pkg ->
                        "${service.mediaAppSelector.labelFor(pkg)} ($pkg)"
                    } ?: "None selected",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 6.dp),
                )
            }
            if (settings.preferredPackage != null) {
                TextButton(
                    onClick = {
                        scope.launch { service.settingsStore.setPreferredPackage(null) }
                    },
                ) {
                    Text("Clear preferred app")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Select preferred app (${discoveredApps.size})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRefreshApps) { Text("Refresh") }
            }

            if (discoveredApps.isEmpty()) {
                Text(
                    text = if (settings.showAllApps) {
                        "No launchable apps found."
                    } else {
                        "No standard media apps found. Enable \"Show all installed apps\" to pick any app."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp),
                ) {
                    items(discoveredApps, key = { it.packageName }) { app ->
                        val selected = settings.preferredPackage == app.packageName
                        val tags = buildList {
                            if (app.hasMediaBrowser) add("MediaBrowserService")
                            if (app.hasMediaButton) add("MediaButton")
                            if (!app.isMediaApp && app.isLauncher) add("App")
                        }.joinToString(" · ")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch {
                                        service.settingsStore.setPreferredPackage(app.packageName)
                                    }
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    scope.launch {
                                        service.settingsStore.setPreferredPackage(app.packageName)
                                    }
                                },
                            )
                            Column(Modifier.weight(1f)) {
                                Text(app.label, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = listOf(app.packageName, tags)
                                        .filter { it.isNotBlank() }
                                        .joinToString("  "),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeOption(
    title: String,
    description: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(description, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun TtsCard(service: RideService, ttsStatus: com.cbsync.app.media.TtsStatus) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = "TTS Engine",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            SettingRow("Engine", ttsStatus.backend.label)
            SettingRow(
                "Voice model",
                when {
                    ttsStatus.modelInstalled ->
                        "Installed (${ttsStatus.modelType ?: "ONNX"})"
                    else -> "Not installed — Android TTS fallback"
                },
            )
            ttsStatus.modelDir?.let { SettingRow("Model folder", it) }
            SettingRow(
                "Sherpa-ONNX runtime",
                if (ttsStatus.sherpaLibraryAvailable) "Available" else "Not bundled",
            )
            SettingRow(
                "Android TextToSpeech",
                if (ttsStatus.androidTtsReady) "Ready" else "Initializing / unavailable",
            )
            SettingRow("Speaking", if (ttsStatus.speaking) "Yes" else "No")
            ttsStatus.lastError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            HorizontalDivider()
            Text(
                text = "Place a Piper/Kokoro sherpa-onnx model folder containing model.onnx and " +
                    "tokens.txt (plus espeak-ng-data/ or voices.bin) in:",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = ttsStatus.searchDirs.firstOrNull() ?: "",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        service.ttsEngine.speak(
                            "This is a CBSync test announcement. Media controls are ready.",
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Speak Test Announcement")
                }
                OutlinedButton(
                    onClick = { service.ttsEngine.stop() },
                ) {
                    Text("Stop")
                }
            }
            TextButton(onClick = { service.ttsEngine.refreshModelStatus() }) {
                Text("Refresh Model Status")
            }
        }
    }
}

@Composable
private fun NavigationAnnouncementCard(
    service: RideService,
    settings: com.cbsync.app.data.AppSettings,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Navigation & Alerts",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Speak Google Maps directions", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Announce parsed turn-by-turn prompts via TTS in addition to the Debug log.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = settings.spokenNavigationEnabled,
                    onCheckedChange = { checked ->
                        scope.launch {
                            service.settingsStore.setSpokenNavigationEnabled(checked)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun AssistantCard(
    service: RideService,
    overlayGranted: Boolean,
    assistantAvailable: Boolean,
    onRefresh: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Voice Assistant",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            SettingRow(
                "Background assistant launch",
                if (overlayGranted) "Allowed (Draw over other apps)" else "Not allowed",
            )
            SettingRow(
                "Default voice assistant",
                if (assistantAvailable) "Available" else "No handler found",
            )
            Text(
                text = "Long-press Select on the handlebar (or hold Simulated Select on the Debug " +
                    "screen) stops current speech and opens the phone's default assistant via " +
                    "ACTION_VOICE_COMMAND, falling back to ACTION_ASSIST. On Android 14/15, " +
                    "allow \"Draw over other apps\" so launching works while the phone is " +
                    "locked or in a pocket.",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(
                onClick = { service.assistantTrigger.trigger() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Test Voice Assistant")
            }
            OutlinedButton(
                onClick = { service.assistantTrigger.openOverlaySettings() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Allow background assistant launch")
            }
            TextButton(onClick = onRefresh) {
                Text("Refresh Voice Assistant Status")
            }
        }
    }
}

@Composable
private fun GestureMappingCard() {
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Current Gesture Mapping",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Short press / double tap / long press",
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider()
            GestureMapping.rows.forEach { row ->
                Column(Modifier.padding(vertical = 2.dp)) {
                    Text(
                        text = row.control,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Short: ${row.short.description}\nDouble: ${row.double.description}\nLong: ${row.long.description}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(0.42f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(0.58f),
        )
    }
}

internal fun openNotificationAccessSettings(context: Context) {
    val component = ComponentName(context, RideNotificationListener::class.java)
    val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
        putExtra(
            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
            component.flattenToString(),
        )
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(detail) }
        .onFailure { runCatching { context.startActivity(list) } }
}
