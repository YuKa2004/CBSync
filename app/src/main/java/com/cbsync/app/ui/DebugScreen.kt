package com.cbsync.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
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
import com.cbsync.app.ble.PhoneMode
import com.cbsync.app.ble.ScannedDevice
import com.cbsync.app.ble.VehicleInfo
import com.cbsync.app.service.RideService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun requiredPermissions(): Array<String> {
    val list = mutableListOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.ACCESS_FINE_LOCATION,
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        list += Manifest.permission.POST_NOTIFICATIONS
    }
    return list.toTypedArray()
}

private fun hasBlePermissions(context: Context): Boolean {
    val required = listOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
    )
    return required.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
}

@Composable
fun DebugScreen(service: RideService?) {
    val context = LocalContext.current

    if (service == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Starting CBSync service…")
        }
        return
    }

    val bleState by service.bleManager.state.collectAsState()
    val scanResults by service.bleManager.scanResults.collectAsState()
    val logEntries by service.log.entries.collectAsState()
    val vehicleInfo by service.vehicleInfoRepository.info.collectAsState()
    val batteryLevel by service.bleManager.batteryLevel.collectAsState()
    val lastAddress by service.bleManager.lastAddress.collectAsState()
    val connectedAddress by service.bleManager.connectedAddress.collectAsState()
    val phoneMode by service.bleManager.phoneMode.collectAsState()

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
            permissionLauncher.launch(requiredPermissions())
        }
    }

    val effectiveAddress = selectedAddress
        ?: scanResults.firstOrNull()?.address
        ?: lastAddress
    val effectiveName = scanResults.firstOrNull { it.address == effectiveAddress }?.name
    val isBusy = bleState is BleState.Scanning ||
        bleState is BleState.Connecting ||
        bleState is BleState.Discovering ||
        bleState is BleState.Authenticating ||
        bleState is BleState.Subscribing ||
        bleState is BleState.Reconnecting

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "CBSync — Stack A Debug",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusRow("State", bleState.label)
                if (connectedAddress != null) {
                    StatusRow("Device", connectedAddress!!)
                } else if (lastAddress != null) {
                    StatusRow("Last bike", lastAddress!!)
                }
                StatusRow("Phone mode", phoneMode.label)
                StatusRow("Battery", batteryLevel?.let { "$it%" } ?: "—")
                StatusRow(
                    "BLE permissions",
                    if (permissionsGranted) "Granted" else "Missing",
                )
                if (!permissionsGranted) {
                    TextButton(
                        onClick = { permissionLauncher.launch(requiredPermissions()) },
                    ) {
                        Text("Grant Permissions")
                    }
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
                        service.bleManager.connect(address, effectiveName)
                    }
                },
                enabled = effectiveAddress != null && bleState !is BleState.Scanning,
                modifier = Modifier.weight(1f),
            ) {
                Text("Connect")
            }
            OutlinedButton(
                onClick = { service.bleManager.forgetBike() },
                modifier = Modifier.weight(1f),
            ) {
                Text("Forget Bike")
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
                text = "Log (${logEntries.size})",
                style = MaterialTheme.typography.titleSmall,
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
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SimulatedButtonsCard(onRawOpcode: (Int) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Simulated handlebar buttons (tap / double-tap / hold)",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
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
            .height(52.dp)
            .clip(RoundedCornerShape(10.dp))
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
private fun StatusRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(0.35f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(0.65f),
        )
    }
}

@Composable
private fun ScanResultsList(
    devices: List<ScannedDevice>,
    selectedAddress: String?,
    onSelect: (ScannedDevice) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .heightIn(max = 130.dp)
                .verticalScroll(rememberScrollState())
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = "Scanned bikes (tap to select)",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
            devices.forEach { device ->
                val selected = device.address == selectedAddress
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (selected) MaterialTheme.colorScheme.primaryContainer
                            else Color.Transparent,
                        )
                        .clickable { onSelect(device) }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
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
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .heightIn(max = 170.dp)
                .verticalScroll(rememberScrollState())
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Vehicle / Device Info",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            rows.forEach { (label, value) -> StatusRow(label, value) }
        }
    }
}

@Composable
private fun LogList(
    entries: List<com.cbsync.app.ble.LogEntry>,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(entries.size) {
        if (entries.isNotEmpty()) {
            listState.animateScrollToItem(entries.lastIndex)
        }
    }
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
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
