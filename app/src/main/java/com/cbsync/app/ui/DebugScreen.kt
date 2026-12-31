package com.cbsync.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.cbsync.app.ble.BleState
import com.cbsync.app.ble.FrameCodec.ButtonCode
import com.cbsync.app.ble.LogEntry
import com.cbsync.app.ble.ScannedDevice
import com.cbsync.app.ble.VehicleInfo
import com.cbsync.app.service.RideService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugScreen(service: RideService?, onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    BackHandler(enabled = onBack != null) { onBack?.invoke() }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Developer / BLE Debug") },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        if (service == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text("Starting CBSync service…")
            }
            return@Scaffold
        }

        val bleState by service.bleManager.state.collectAsState()
        val scanResults by service.bleManager.scanResults.collectAsState()
        val logEntries by service.log.entries.collectAsState()
        val vehicleInfo by service.vehicleInfoRepository.info.collectAsState()
        val batteryLevel by service.bleManager.batteryLevel.collectAsState()
        val lastAddress by service.bleManager.lastAddress.collectAsState()
        val connectedAddress by service.bleManager.connectedAddress.collectAsState()
        val phoneMode by service.bleManager.phoneMode.collectAsState()
        val companionState by service.companionManager.state.collectAsState()

        var selectedAddress by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
        var permissionsGranted by remember { mutableStateOf(hasBlePermissions(context)) }

        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    permissionsGranted = hasBlePermissions(context)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        fun ensureForegroundService() {
            ContextCompat.startForegroundService(
                context,
                Intent(context, RideService::class.java),
            )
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
        val effectiveAddress = selectedAddress
            ?: scannedDevice?.address
            ?: lastAddress
        val effectiveName = scannedDevice?.name
        val isBusy = bleState is BleState.Scanning ||
            bleState is BleState.Connecting ||
            bleState is BleState.Discovering ||
            bleState is BleState.Authenticating ||
            bleState is BleState.Subscribing ||
            bleState is BleState.Reconnecting

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ElevatedSectionCard(title = "BLE Diagnostics") {
                InfoRow("State", bleState.label)
                if (connectedAddress != null) {
                    InfoRow("Device", connectedAddress!!)
                } else if (lastAddress != null) {
                    InfoRow("Last bike", lastAddress!!)
                }
                InfoRow("Phone mode", phoneMode.label)
                InfoRow("Battery", batteryLevel?.let { "$it%" } ?: "—")
                InfoRow(
                    "Companion wake",
                    if (companionState.isAssociated(connectedAddress ?: lastAddress)) {
                        "Associated"
                    } else {
                        "Not associated"
                    },
                )
                InfoRow(
                    "BLE permissions",
                    if (permissionsGranted) "Granted" else "Missing",
                )
                if (!permissionsGranted) {
                    TextButton(
                        onClick = { permissionLauncher.launch(requiredBleRuntimePermissions()) },
                    ) {
                        Text("Grant Permissions")
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        if (bleState is BleState.Scanning) {
                            service.bleManager.stopScan()
                        } else {
                            runWithPermissions { service.bleManager.startScan() }
                        }
                    },
                    enabled = !isBusy || bleState is BleState.Scanning,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (bleState is BleState.Scanning) "Stop Scan" else "Scan")
                }
                Button(
                    onClick = {
                        val address = effectiveAddress ?: return@Button
                        runWithPermissions {
                            service.connectNow(address, effectiveName)
                        }
                    },
                    enabled = effectiveAddress != null && bleState !is BleState.Scanning,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Connect")
                }
                OutlinedButton(
                    onClick = { service.forgetBike() },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Forget")
                }
            }

            if (scanResults.isNotEmpty()) {
                ScanResultsList(
                    devices = scanResults,
                    selectedAddress = selectedAddress,
                    onSelect = { selectedAddress = it.address },
                )
            }

            VehicleInfoCard(vehicleInfo)

            // Holding the simulated Select button emits repeated SELECT opcodes, which the
            // ButtonRouter resolves to LONG_PRESS -> AssistantTrigger (same as real handlebar).
            SimulatedButtonsCard(onRawOpcode = { raw -> service.buttonRouter.onRawOpcode(raw) })

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Raw HEX Log (${logEntries.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("CBSync debug log", service.log.exportText()),
                        )
                        Toast.makeText(
                            context,
                            "Copied ${logEntries.size} log lines",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                ) {
                    Text("Copy Log")
                }
                TextButton(onClick = { service.log.clear() }) {
                    Text("Clear")
                }
            }

            LogList(
                entries = logEntries,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp),
            )
        }
    }
}

@Composable
private fun SimulatedButtonsCard(onRawOpcode: (Int) -> Unit) {
    ElevatedSectionCard(
        title = "Simulated Handlebar Buttons",
        subtitle = "Tap / double-tap / hold — Select hold triggers the voice assistant",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SimulatedButton(
                label = "Up",
                button = ButtonCode.VOLUME_UP,
                onRawOpcode = onRawOpcode,
                modifier = Modifier.weight(1f),
            )
            SimulatedButton(
                label = "Down",
                button = ButtonCode.VOLUME_DOWN,
                onRawOpcode = onRawOpcode,
                modifier = Modifier.weight(1f),
            )
            SimulatedButton(
                label = "Back",
                button = ButtonCode.BACK,
                onRawOpcode = onRawOpcode,
                modifier = Modifier.weight(1f),
            )
            SimulatedButton(
                label = "Select",
                button = ButtonCode.SELECT,
                onRawOpcode = onRawOpcode,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SimulatedButton(
    label: String,
    button: ButtonCode,
    onRawOpcode: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pressed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (pressed) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.secondaryContainer,
            )
            .pointerInput(button) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    onRawOpcode(button.raw)
                    val holdRepeats: Job = scope.launch {
                        repeat(2) {
                            delay(110L)
                            onRawOpcode(button.raw)
                        }
                    }
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        holdRepeats.cancel()
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            color = if (pressed) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
private fun ScanResultsList(
    devices: List<ScannedDevice>,
    selectedAddress: String?,
    onSelect: (ScannedDevice) -> Unit,
) {
    ElevatedSectionCard(
        title = "Scanned Bikes",
        subtitle = "Tap to select",
    ) {
        Column(
            modifier = Modifier
                .heightIn(max = 120.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            devices.forEach { device ->
                val selected = device.address == selectedAddress
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primaryContainer
                            else Color.Transparent,
                        )
                        .clickable { onSelect(device) }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = device.name ?: "(unnamed)",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${device.address}  ${device.rssi} dBm",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
private fun VehicleInfoCard(info: VehicleInfo) {
    val rows = buildList {
        info.vehicleType?.let { add("Vehicle type" to it) }
        info.displayCapability?.let { add("Display capability" to it) }
        info.switchType?.let { add("Switch type" to it) }
        info.categoryId?.let { add("Category ID" to it) }
        info.seriesCode?.let { add("Series code" to it) }
        info.destinationId?.let { add("Destination ID" to it) }
        info.modelNumber?.let { add("Model" to it) }
        info.serialNumber?.let { add("Serial" to it) }
        info.firmwareRevision?.let { add("Firmware" to it) }
        info.hardwareRevision?.let { add("Hardware" to it) }
        info.softwareRevision?.let { add("Software" to it) }
        info.manufacturer?.let { add("Manufacturer" to it) }
    }
    if (rows.isEmpty()) return
    ElevatedSectionCard(title = "Vehicle / Device Info") {
        Column(
            modifier = Modifier
                .heightIn(max = 150.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            rows.forEach { (label, value) -> InfoRow(label, value) }
        }
    }
}

@Composable
private fun LogList(
    entries: List<LogEntry>,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(entries.size) {
        if (entries.isNotEmpty()) {
            listState.scrollToItem(entries.lastIndex)
        }
    }
    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No log entries yet",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(8.dp),
            ) {
                itemsIndexed(entries) { _, entry ->
                    Text(
                        text = entry.format(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                    )
                }
            }
        }
    }
}
