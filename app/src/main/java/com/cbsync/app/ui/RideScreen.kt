package com.cbsync.app.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.cbsync.app.ble.BleState
import com.cbsync.app.ble.PhoneMode
import com.cbsync.app.service.RideService
import kotlinx.coroutines.launch

@Composable
fun RideScreen(service: RideService?) {
    val context = LocalContext.current

    if (service == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Starting CBSync service…")
        }
        return
    }

    val scope = rememberCoroutineScope()
    val bleState by service.bleManager.state.collectAsState()
    val scanResults by service.bleManager.scanResults.collectAsState()
    val battery by service.bleManager.batteryLevel.collectAsState()
    val phoneMode by service.bleManager.phoneMode.collectAsState()
    val lastAddress by service.bleManager.lastAddress.collectAsState()
    val connectedAddress by service.bleManager.connectedAddress.collectAsState()
    val vehicleInfo by service.vehicleInfoRepository.info.collectAsState()
    val mediaState by service.mediaBridge.state.collectAsState()
    val headsetState by service.headsetMonitor.state.collectAsState()
    val settings by service.settingsStore.settings.collectAsState()
    val activeNav by service.activeNav.collectAsState()

    var selectedAddress by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var permissionsGranted by remember { mutableStateOf(hasBlePermissions(context)) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionsGranted = hasBlePermissions(context)
                service.headsetMonitor.refresh("resume")
                service.mediaBridge.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun ensureForegroundService() {
        ContextCompat.startForegroundService(context, Intent(context, RideService::class.java))
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        val granted = hasBlePermissions(context)
        permissionsGranted = granted
        val action = pendingAction
        pendingAction = null
        if (granted) {
            ensureForegroundService()
            action?.invoke()
        }
    }

    fun runWithPermissions(action: () -> Unit) {
        if (hasBlePermissions(context)) {
            permissionsGranted = true
            ensureForegroundService()
            action()
        } else {
            pendingAction = action
            permissionLauncher.launch(requiredBleRuntimePermissions())
        }
    }

    val scannedDevice = scanResults.firstOrNull { it.address == selectedAddress }
        ?: scanResults.firstOrNull()
    val effectiveAddress = scannedDevice?.address ?: lastAddress
    val effectiveName = scannedDevice?.name ?: "HONDA BTU"
    val isTransitioning = bleState is BleState.Connecting ||
        bleState is BleState.Discovering ||
        bleState is BleState.Authenticating ||
        bleState is BleState.Subscribing

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader(
            title = "Ride",
            subtitle = if (permissionsGranted) {
                "Connected-device control for your CB350 H'ness"
            } else {
                "Grant Nearby devices permission to connect"
            },
        )

        if (!permissionsGranted) {
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Bluetooth permissions needed",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Text(
                        "CBSync needs Nearby devices permission to scan for and connect to HONDA BTU.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Button(
                        onClick = {
                            permissionLauncher.launch(requiredBleRuntimePermissions())
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Grant Permissions")
                    }
                }
            }
        }

        BikeStatusCard(
            bleState = bleState,
            battery = battery,
            phoneMode = phoneMode,
            address = connectedAddress ?: lastAddress,
        )

        ElevatedSectionCard(
            title = "Headset",
            subtitle = "Bluetooth audio & helmet intercom",
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = headsetState.deviceName ?: "No headset connected",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (headsetState.connected) {
                            headsetState.devices.joinToString(", ") { "${it.name} (${it.typeLabel})" }
                        } else {
                            "Connect Bluetooth headphones or intercom for spoken alerts"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(
                    text = if (headsetState.connected) "Audio ready" else "Not connected",
                    containerColor = if (headsetState.connected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (headsetState.connected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }

        PrimaryConnectCard(
            bleState = bleState,
            effectiveAddress = effectiveAddress,
            isTransitioning = isTransitioning,
            permissionsGranted = permissionsGranted,
            onConnect = {
                val address = effectiveAddress ?: return@PrimaryConnectCard
                runWithPermissions { service.connectNow(address, effectiveName) }
            },
            onDisconnect = { runWithPermissions { service.bleManager.disconnect() } },
            onScan = { runWithPermissions { service.bleManager.startScan() } },
            onStopScan = { service.bleManager.stopScan() },
            onGrant = { permissionLauncher.launch(requiredBleRuntimePermissions()) },
        )

        if (bleState is BleState.Scanning || scanResults.isNotEmpty()) {
            ScanResultsCard(
                devices = scanResults,
                selectedAddress = effectiveAddress,
                onSelect = { selectedAddress = it.address },
            )
        }

        NowPlayingCard(
            mediaState = mediaState,
            onPlayPause = { service.mediaBridge.togglePlayPause() },
            onPrevious = { service.mediaBridge.previousTrack() },
            onNext = { service.mediaBridge.nextTrack() },
            onMute = { service.mediaBridge.toggleMute() },
        )

        activeNav?.let { nav ->
            NavigationCard(nav = nav)
        }

        ElevatedSectionCard(title = "Quick Toggles") {
            SwitchSettingRow(
                title = "Auto-Connect",
                subtitle = "Wake and connect automatically when HONDA BTU powers on",
                checked = settings.autoConnectEnabled,
                onCheckedChange = { checked ->
                    scope.launch {
                        service.settingsStore.setAutoConnectEnabled(checked)
                        if (checked) service.connectSavedBike()
                    }
                },
            )
            HorizontalDivider()
            SwitchSettingRow(
                title = "Spoken Alerts",
                subtitle = "Announce messages and navigation prompts via TTS",
                checked = settings.spokenAlertsEnabled,
                onCheckedChange = { checked ->
                    scope.launch { service.settingsStore.setSpokenAlertsEnabled(checked) }
                },
            )
        }

        if (vehicleInfo.manufacturer != null || vehicleInfo.modelNumber != null) {
            ElevatedSectionCard(title = "Vehicle Identity") {
                vehicleInfo.manufacturer?.let { InfoRow("Manufacturer", it) }
                vehicleInfo.modelNumber?.let { InfoRow("Model", it) }
                vehicleInfo.seriesCode?.let { InfoRow("Series code", it) }
                vehicleInfo.vehicleType?.let { InfoRow("Vehicle type", it) }
            }
        }

        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun BikeStatusCard(
    bleState: BleState,
    battery: Int?,
    phoneMode: PhoneMode,
    address: String?,
) {
    val ready = bleState is BleState.Ready
    val modeLabel = when (phoneMode) {
        PhoneMode.PHONE -> "MODE_SAB"
        PhoneMode.SCOOTER -> "MODE_HU"
        PhoneMode.UNKNOWN -> "MODE —"
    }
    ElevatedSectionCard(
        title = "Bike",
        subtitle = "HONDA BTU · CB350 H'ness",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "HONDA BTU",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = address ?: "Not paired yet",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusPill(
                text = bleState.label,
                containerColor = if (ready) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
                contentColor = if (ready) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                },
            )
        }

        HorizontalDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Battery",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = battery?.let { "$it%" } ?: "—",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Ride mode",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                StatusPill(
                    text = modeLabel,
                    containerColor = if (phoneMode == PhoneMode.PHONE) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (phoneMode == PhoneMode.PHONE) {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
        if (battery != null) {
            LinearProgressIndicator(
                progress = { (battery.coerceIn(0, 100)) / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(50)),
            )
        }
    }
}

@Composable
private fun PrimaryConnectCard(
    bleState: BleState,
    effectiveAddress: String?,
    isTransitioning: Boolean,
    permissionsGranted: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onScan: () -> Unit,
    onStopScan: () -> Unit,
    onGrant: () -> Unit,
) {
    val scanning = bleState is BleState.Scanning
    val ready = bleState is BleState.Ready
    val reconnecting = bleState is BleState.Reconnecting

    ElevatedSectionCard(title = "Connection") {
        when {
            ready -> {
                Button(
                    onClick = onDisconnect,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text("Disconnect", fontWeight = FontWeight.SemiBold)
                }
            }
            isTransitioning || reconnecting -> {
                Button(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text(
                        text = if (reconnecting) bleState.label else "Connecting…",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            effectiveAddress != null && !scanning -> {
                Button(
                    onClick = onConnect,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text("Connect", fontWeight = FontWeight.SemiBold)
                }
            }
            scanning -> {
                OutlinedButton(
                    onClick = onStopScan,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text("Stop Scan", fontWeight = FontWeight.SemiBold)
                }
            }
            else -> {
                Button(
                    onClick = if (permissionsGranted) onScan else onGrant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text(
                        text = if (permissionsGranted) "Scan for Bike" else "Grant Permissions",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        if (effectiveAddress != null && !ready && !isTransitioning && !reconnecting && !scanning) {
            TextButton(onClick = onScan, modifier = Modifier.fillMaxWidth()) {
                Text("Scan for bikes")
            }
        }
        if (scanning && effectiveAddress != null) {
            TextButton(onClick = onStopScan, modifier = Modifier.fillMaxWidth()) {
                Text("Stop Scan")
            }
        }
    }
}

@Composable
private fun ScanResultsCard(
    devices: List<com.cbsync.app.ble.ScannedDevice>,
    selectedAddress: String?,
    onSelect: (com.cbsync.app.ble.ScannedDevice) -> Unit,
) {
    ElevatedSectionCard(
        title = "Scanned Bikes",
        subtitle = if (devices.isEmpty()) "Scanning for Stack A bikes…" else "Tap a bike to select",
    ) {
        if (devices.emptyToNull() == null) return@ElevatedSectionCard
        Column(
            modifier = Modifier
                .heightIn(max = 170.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            devices.forEach { device ->
                val selected = device.address == selectedAddress
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelect(device) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = device.name ?: "(unnamed)",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                        Text(
                            text = device.address,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    StatusPill(
                        text = if (selected) "Selected · ${device.rssi} dBm" else "${device.rssi} dBm",
                        containerColor = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        contentColor = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun NowPlayingCard(
    mediaState: com.cbsync.app.media.MediaState,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onMute: () -> Unit,
) {
    ElevatedSectionCard(title = "Now Playing", subtitle = "Handlebar media controls") {
        val hasTrack = !mediaState.title.isNullOrBlank()
        Text(
            text = if (hasTrack) mediaState.title!! else "Nothing playing",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Text(
            text = if (hasTrack) {
                listOfNotNull(mediaState.artist, mediaState.activeAppLabel)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                    .ifBlank { "Unknown artist" }
            } else {
                mediaState.activeAppLabel ?: "Play something on your phone"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onPrevious,
                modifier = Modifier.weight(1f),
            ) {
                Text("Prev")
            }
            Button(
                onClick = onPlayPause,
                modifier = Modifier.weight(1f),
            ) {
                Text(if (mediaState.isPlaying) "Pause" else "Play")
            }
            OutlinedButton(
                onClick = onNext,
                modifier = Modifier.weight(1f),
            ) {
                Text("Next")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val volume = mediaState.volumePercent?.let { pct ->
                if (mediaState.isMuted) "$pct% (muted)" else "$pct%"
            } ?: "—"
            Text(
                text = "Volume $volume",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onMute) {
                Text(if (mediaState.isMuted) "Unmute" else "Mute")
            }
        }
    }
}

@Composable
private fun NavigationCard(nav: com.cbsync.app.notifications.NavEvent) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Navigation",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                nav.distanceText?.let { distance ->
                    Text(
                        text = distance,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Text(
                text = nav.maneuverText.ifBlank { nav.maneuver.label },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            nav.roadName?.takeIf { it.isNotBlank() }?.let { road ->
                Text(
                    text = road,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                text = "Maneuver: ${nav.maneuver.label}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun <T> List<T>.emptyToNull(): List<T>? = if (isEmpty()) null else this
