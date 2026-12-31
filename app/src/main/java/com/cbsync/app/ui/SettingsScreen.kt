package com.cbsync.app.ui

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
fun SettingsScreen(
    service: RideService?,
    onOpenDeveloper: () -> Unit = {},
) {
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
    val headsetState by service.headsetMonitor.state.collectAsState()
    val companionState by service.companionManager.state.collectAsState()
    val lastAddress by service.bleManager.lastAddress.collectAsState()
    val connectedAddress by service.bleManager.connectedAddress.collectAsState()
    var appsRefresh by remember { mutableStateOf(0) }
    var assistantRefresh by remember { mutableStateOf(0) }
    var permissionRefresh by remember { mutableStateOf(0) }
    var pendingPermissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }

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
    val notificationAccess by produceState(
        initialValue = service.mediaBridge.hasNotificationAccess(),
        key1 = permissionRefresh,
    ) {
        value = service.mediaBridge.hasNotificationAccess()
    }
    val missingPermissions = remember(permissionRefresh) {
        missingRuntimePermissions(context)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        permissionRefresh++
        val action = pendingPermissionAction
        pendingPermissionAction = null
        if (hasBlePermissions(context)) action?.invoke()
    }

    val associationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        service.companionManager.onAssociationResult(
            success = result.resultCode == Activity.RESULT_OK,
            observe = service.settingsStore.settings.value.autoConnectEnabled,
        )
        permissionRefresh++
    }

    fun requestMissingPermissions() {
        val missing = missingRuntimePermissions(context)
        if (missing.isEmpty()) {
            permissionRefresh++
        } else {
            pendingPermissionAction = null
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    fun runWithBlePermissions(action: () -> Unit) {
        if (hasBlePermissions(context)) {
            action()
        } else {
            pendingPermissionAction = action
            permissionLauncher.launch(requiredBleRuntimePermissions())
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                service.mediaBridge.refresh()
                service.headsetMonitor.refresh("resume")
                service.companionManager.refresh()
                assistantRefresh++
                permissionRefresh++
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
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader(
            title = "Settings",
            subtitle = "Media, voice, dual-device coexistence and diagnostics",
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

        TtsCard(
            service = service,
            ttsStatus = ttsStatus,
            settings = settings,
            scope = scope,
        )

        DualDeviceCard(
            service = service,
            settings = settings,
            headsetState = headsetState,
            companionState = companionState,
            lastAddress = connectedAddress ?: lastAddress,
            scope = scope,
            onAssociate = {
                runWithBlePermissions {
                    service.companionManager.associateBike(
                        requestedAddress = connectedAddress ?: lastAddress,
                        displayName = "HONDA BTU",
                        observeAfterAssociation = settings.autoConnectEnabled,
                        onIntentSender = { intentSender ->
                            associationLauncher.launch(
                                IntentSenderRequest.Builder(intentSender).build(),
                            )
                        },
                        onAssociated = {
                            permissionRefresh++
                        },
                    )
                }
            },
        )

        PermissionsCard(
            context = context,
            service = service,
            missingRuntimePermissions = missingPermissions,
            notificationAccess = notificationAccess,
            overlayGranted = overlayGranted,
            onRequestMissing = { requestMissingPermissions() },
            onRefresh = { permissionRefresh++ },
        )

        GestureMappingCard()

        AssistantCard(
            service = service,
            overlayGranted = overlayGranted,
            assistantAvailable = assistantAvailable,
            onRefresh = { assistantRefresh++ },
        )

        DeveloperCard(onClick = onOpenDeveloper)
        Spacer(Modifier.height(8.dp))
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
    ElevatedSectionCard(
        title = "Media App",
        subtitle = "Choose which player the handlebar media keys control",
    ) {
        InfoRow(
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
        InfoRow("Mode", settings.mediaAppMode.label)
        InfoRow("Active player", mediaState.activeAppLabel ?: "None")
        if (!mediaState.title.isNullOrBlank()) {
            InfoRow(
                "Track",
                listOfNotNull(mediaState.title, mediaState.artist)
                    .filter { it.isNotBlank() }
                    .joinToString(" — "),
            )
        }
        InfoRow("Playback", if (mediaState.isPlaying) "Playing" else "Paused / idle")
        InfoRow(
            "Volume",
            mediaState.volumePercent?.let { pct ->
                if (mediaState.isMuted) "$pct% (muted)" else "$pct%"
            } ?: "—",
        )
        InfoRow("Active sessions", mediaState.sessionCount.toString())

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

        SwitchSettingRow(
            title = "Show all installed apps",
            subtitle = "Include modded/patched apps that don't advertise standard media intents.",
            checked = settings.showAllApps,
            onCheckedChange = { checked ->
                scope.launch { service.settingsStore.setShowAllApps(checked) }
            },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Preferred app",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = settings.preferredPackage?.let { pkg ->
                    "${service.mediaAppSelector.labelFor(pkg)} ($pkg)"
                } ?: "None selected",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp),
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
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                discoveredApps.forEach { app ->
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
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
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
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TtsCard(
    service: RideService,
    ttsStatus: com.cbsync.app.media.TtsStatus,
    settings: com.cbsync.app.data.AppSettings,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    ElevatedSectionCard(
        title = "TTS Voice",
        subtitle = "Prefer a connected headset; speech uses navigation-guidance audio focus and never forces HFP SCO",
    ) {
        InfoRow("Engine", ttsStatus.backend.label)
        InfoRow(
            "Voice model",
            when {
                ttsStatus.modelInstalled -> "Installed (${ttsStatus.modelType ?: "ONNX"})"
                else -> "Not installed — Android TTS fallback"
            },
        )
        ttsStatus.modelDir?.let { InfoRow("Model folder", it) }
        InfoRow(
            "Sherpa-ONNX runtime",
            if (ttsStatus.sherpaLibraryAvailable) "Available" else "Not bundled",
        )
        InfoRow(
            "Android TextToSpeech",
            if (ttsStatus.androidTtsReady) "Ready" else "Initializing / unavailable",
        )
        InfoRow("Speaking", if (ttsStatus.speaking) "Yes" else "No")
        ttsStatus.lastError?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        HorizontalDivider()

        SwitchSettingRow(
            title = "Spoken alerts",
            subtitle = "Announce incoming messages and alerts via TTS",
            checked = settings.spokenAlertsEnabled,
            onCheckedChange = { checked ->
                scope.launch { service.settingsStore.setSpokenAlertsEnabled(checked) }
            },
        )
        SwitchSettingRow(
            title = "Speak Google Maps directions",
            subtitle = "Announce parsed turn-by-turn prompts",
            checked = settings.spokenNavigationEnabled,
            onCheckedChange = { checked ->
                scope.launch { service.settingsStore.setSpokenNavigationEnabled(checked) }
            },
        )

        HorizontalDivider()
        Text(
            text = "Place a Piper/Kokoro sherpa-onnx model folder containing model.onnx and " +
                "tokens.txt (plus espeak-ng-data/ or voices.bin) in:",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                Text("Speak Test")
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

@Composable
private fun DualDeviceCard(
    service: RideService,
    settings: com.cbsync.app.data.AppSettings,
    headsetState: com.cbsync.app.media.HeadsetState,
    companionState: com.cbsync.app.companion.CompanionState,
    lastAddress: String?,
    scope: kotlinx.coroutines.CoroutineScope,
    onAssociate: () -> Unit,
) {
    val timeoutOptions = listOf(30, 60, 120, 300)
    ElevatedSectionCard(
        title = "Dual-Device & Auto-Connect",
        subtitle = "Bike + Bluetooth headset coexistence and zero-drain wake-up",
    ) {
        InfoRow(
            "Headset",
            if (headsetState.connected) {
                headsetState.deviceName ?: "Connected"
            } else {
                "Not connected"
            },
        )

        SwitchSettingRow(
            title = "Speak alerts only when headset connected",
            subtitle = "Default ON — skip message and navigation TTS without a headset/headphone",
            checked = settings.speakAlertsOnlyWithHeadset,
            onCheckedChange = { checked ->
                scope.launch { service.settingsStore.setSpeakAlertsOnlyWithHeadset(checked) }
            },
        )
        SwitchSettingRow(
            title = "Auto-resume music when Bike + Headset connect",
            subtitle = "Default OFF — start playback when both links are ready",
            checked = settings.autoResumeMusicOnConnect,
            onCheckedChange = { checked ->
                scope.launch { service.settingsStore.setAutoResumeMusicOnConnect(checked) }
            },
        )

        HorizontalDivider()

        SwitchSettingRow(
            title = "Auto-Connect (background wake-up)",
            subtitle = "Uses Android CompanionDeviceManager to wake CBSync when HONDA BTU powers on",
            checked = settings.autoConnectEnabled,
            onCheckedChange = { checked ->
                scope.launch {
                    service.settingsStore.setAutoConnectEnabled(checked)
                    if (checked) service.connectSavedBike()
                }
            },
        )

        val associatedAddress = lastAddress?.takeIf { companionState.isAssociated(it) }
            ?: companionState.associations.firstOrNull()?.address
        InfoRow(
            "Companion association",
            when {
                !companionState.available -> "Unavailable — BLE scan/connect fallback"
                associatedAddress != null ->
                    "Associated (${associatedAddress.uppercase()})"
                else -> "Not associated — BLE scan/connect fallback"
            },
        )
        Text(
            text = "If CompanionDeviceManager is unavailable or association is declined, " +
                "CBSync falls back to normal BLE scan/connect. You can associate again after " +
                "pairing the bike once.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = onAssociate,
            enabled = companionState.available,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                if (associatedAddress != null) {
                    "Update Association for Background Wake-Up"
                } else {
                    "Associate Bike for Background Wake-Up"
                },
            )
        }

        HorizontalDivider()

        Text(
            text = "Auto-sleep when disconnected",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "Stops RideService after this long without a bike connection instead of retrying indefinitely.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            timeoutOptions.forEach { seconds ->
                FilterChip(
                    selected = settings.autoSleepTimeoutSec == seconds,
                    onClick = {
                        scope.launch { service.settingsStore.setAutoSleepTimeoutSec(seconds) }
                    },
                    label = {
                        Text(if (seconds >= 60) "${seconds / 60} min" else "${seconds}s")
                    },
                )
            }
        }
    }
}

@Composable
private fun PermissionsCard(
    context: Context,
    service: RideService,
    missingRuntimePermissions: List<String>,
    notificationAccess: Boolean,
    overlayGranted: Boolean,
    onRequestMissing: () -> Unit,
    onRefresh: () -> Unit,
) {
    val bleGranted = hasBlePermissions(context)
    val locationGranted = hasLocationPermission(context)
    val notificationsGranted = hasPostNotificationsPermission(context)
    val missingCount = listOf(
        !bleGranted,
        !locationGranted,
        !notificationsGranted,
        !notificationAccess,
    ).count { it }

    ElevatedSectionCard(
        title = "Permissions Health Check",
        subtitle = if (missingCount == 0) {
            "All essential permissions granted"
        } else {
            "$missingCount essential permission${if (missingCount == 1) "" else "s"} missing"
        },
    ) {
        PermissionHealthRow(
            title = "Nearby devices (Bluetooth)",
            granted = bleGranted,
            detail = "Scan, connect and communicate with HONDA BTU",
            actionLabel = if (missingRuntimePermissions.isNotEmpty()) "Grant" else null,
            onAction = onRequestMissing,
        )
        PermissionHealthRow(
            title = "Location",
            granted = locationGranted,
            detail = "BLE scan fallback visibility",
            actionLabel = if (missingRuntimePermissions.isNotEmpty()) "Grant" else null,
            onAction = onRequestMissing,
        )
        PermissionHealthRow(
            title = "Notifications",
            granted = notificationsGranted,
            detail = "Foreground ride-service notification",
            actionLabel = if (missingRuntimePermissions.isNotEmpty()) "Grant" else null,
            onAction = onRequestMissing,
        )
        PermissionHealthRow(
            title = "Notification access",
            granted = notificationAccess,
            detail = "Notification filtering, Maps navigation and media sessions",
            actionLabel = "Open",
            onAction = { openNotificationAccessSettings(context) },
        )
        PermissionHealthRow(
            title = "Background assistant launch",
            granted = overlayGranted,
            detail = "Draw over other apps (Android 14/15 reliability)",
            actionLabel = "Open",
            onAction = { service.assistantTrigger.openOverlaySettings() },
        )

        if (missingRuntimePermissions.isNotEmpty()) {
            Button(
                onClick = onRequestMissing,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Grant Missing Runtime Permissions")
            }
        } else {
            TextButton(
                onClick = onRefresh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Refresh Permission Status")
            }
        }
    }
}

@Composable
private fun PermissionHealthRow(
    title: String,
    granted: Boolean,
    detail: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            StatusPill(
                text = if (granted) "OK" else "Missing",
                containerColor = if (granted) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.errorContainer
                },
                contentColor = if (granted) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onErrorContainer
                },
            )
            if (!granted && actionLabel != null && onAction != null) {
                TextButton(onClick = onAction) {
                    Text(actionLabel)
                }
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
    ElevatedSectionCard(
        title = "Voice Assistant",
        subtitle = "Long-press Select on the handlebar",
    ) {
        InfoRow(
            "Background assistant launch",
            if (overlayGranted) "Allowed (Draw over other apps)" else "Not allowed",
        )
        InfoRow(
            "Default voice assistant",
            if (assistantAvailable) "Available" else "No handler found",
        )
        Text(
            text = "Long-press Select on the handlebar (or hold Simulated Select on the " +
                "Developer / BLE Debug screen) stops current speech and opens the phone's default " +
                "assistant via ACTION_VOICE_COMMAND, falling back to ACTION_ASSIST. On Android " +
                "14/15, allow \"Draw over other apps\" so launching works while the phone is " +
                "locked or in a pocket.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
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

@Composable
private fun GestureMappingCard() {
    ElevatedSectionCard(
        title = "Gesture Mapping",
        subtitle = "Short press / double tap / long press · 250 ms double-tap window; buttons without a double-tap action fire immediately",
    ) {
        GestureMapping.rows.forEach { row ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = row.control,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Short: ${row.short.description} · Double: ${row.double.description} · Long: ${row.long.description}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun DeveloperCard(onClick: () -> Unit) {
    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Developer / BLE Debug",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Raw HEX log, simulated handlebar buttons, vehicle info, scan/connect controls",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "Open",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
internal fun SettingRow(label: String, value: String) {
    InfoRow(label, value, labelWeight = 0.42f)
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
