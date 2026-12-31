package com.cbsync.app.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.cbsync.app.data.SecureStore
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class BleManager(
    private val context: Context,
    private val secureStore: SecureStore,
    private val log: DebugLog,
    private val scope: CoroutineScope,
    private val vehicleInfoRepository: VehicleInfoRepository,
) {
    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter
    private val scanner get() = adapter?.bluetoothLeScanner

    private val _state = MutableStateFlow<BleState>(BleState.Idle)
    val state: StateFlow<BleState> = _state.asStateFlow()

    private val _scanResults = MutableStateFlow<List<ScannedDevice>>(emptyList())
    val scanResults: StateFlow<List<ScannedDevice>> = _scanResults.asStateFlow()

    private val _rawButtons = MutableSharedFlow<RawButtonEvent>(extraBufferCapacity = 64)
    val rawButtons: SharedFlow<RawButtonEvent> = _rawButtons.asSharedFlow()

    private val _phoneMode = MutableStateFlow(PhoneMode.UNKNOWN)
    val phoneMode: StateFlow<PhoneMode> = _phoneMode.asStateFlow()

    private val _batteryLevel = MutableStateFlow<Int?>(null)
    val batteryLevel: StateFlow<Int?> = _batteryLevel.asStateFlow()

    private val _lastAddress = MutableStateFlow<String?>(null)
    val lastAddress: StateFlow<String?> = _lastAddress.asStateFlow()

    private val _connectedAddress = MutableStateFlow<String?>(null)
    val connectedAddress: StateFlow<String?> = _connectedAddress.asStateFlow()

    private var gatt: BluetoothGatt? = null
    private var scanning = false
    private var scanStopJob: Job? = null
    private var reconnectJob: Job? = null
    private var keepAliveJob: Job? = null
    private var manualDisconnect = false
    private var reconnectAttempt = 0
    private var lastDeviceAddress: String? = null
    private var phoneRequestId = 0
    private val connectLock = Any()
    private var connectInProgress = false

    @Volatile
    private var servicesDeferred: CompletableDeferred<Boolean>? = null

    private val opMutex = Mutex()
    private val pendingLock = Any()

    private sealed interface PendingOp {
        data class Write(val uuid: UUID, val deferred: CompletableDeferred<Unit>) : PendingOp
        data class Read(val uuid: UUID, val deferred: CompletableDeferred<ByteArray>) : PendingOp
        data class DescriptorWrite(val uuid: UUID, val deferred: CompletableDeferred<Unit>) : PendingOp
        data class Mtu(val deferred: CompletableDeferred<Int>) : PendingOp
    }

    @Volatile
    private var pendingOp: PendingOp? = null

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val name = runCatching { device.name }.getOrNull() ?: result.scanRecord?.deviceName
            val entry = ScannedDevice(
                address = device.address,
                name = name,
                rssi = result.rssi,
                lastSeen = System.currentTimeMillis(),
            )
            val isNew = _scanResults.value.none { it.address == entry.address }
            _scanResults.update { current ->
                (current.filterNot { it.address == entry.address } + entry)
                    .sortedByDescending { it.rssi }
            }
            if (isNew) {
                log.add("SCAN", "Found ${name ?: "(unnamed)"} ${device.address} RSSI=${result.rssi}")
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            log.add("SCAN", "Scan failed (errorCode=$errorCode)")
            _state.update { if (it is BleState.Scanning) BleState.Error("Scan failed ($errorCode)") else it }
        }
    }

    init {
        scope.launch {
            lastDeviceAddress = secureStore.loadLastDeviceAddress()
            _lastAddress.value = lastDeviceAddress
        }
    }

    fun startScan() {
        if (!hasScanPermission()) {
            log.add("SCAN", "Missing BLUETOOTH_SCAN permission")
            _state.value = BleState.Error("Missing Bluetooth scan permission")
            return
        }
        if (gatt != null || _state.value is BleState.Connecting || _state.value is BleState.Reconnecting) {
            log.add("SCAN", "Disconnect the current bike before scanning")
            return
        }
        val currentAdapter = adapter
        if (currentAdapter == null) {
            log.add("SCAN", "Bluetooth adapter unavailable")
            _state.value = BleState.Error("Bluetooth not available")
            return
        }
        if (!currentAdapter.isEnabled) {
            log.add("SCAN", "Bluetooth is turned off")
            _state.value = BleState.Error("Turn on Bluetooth")
            return
        }
        val currentScanner = scanner
        if (currentScanner == null) {
            log.add("SCAN", "BLE scanner unavailable")
            _state.value = BleState.Error("BLE scanner unavailable")
            return
        }
        if (scanning) return

        val filters = FrameCodec.SCAN_SERVICE_UUIDS.map { uuid ->
            ScanFilter.Builder().setServiceUuid(ParcelUuid(uuid)).build()
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        _scanResults.value = emptyList()
        scanning = true
        _state.value = BleState.Scanning
        log.add("SCAN", "Scanning for Stack A services (12s)")
        try {
            currentScanner.startScan(filters, settings, scanCallback)
        } catch (e: SecurityException) {
            scanning = false
            log.add("SCAN", "Scan permission error: ${e.message}")
            _state.value = BleState.Error("Bluetooth permission denied")
            return
        }
        scanStopJob?.cancel()
        scanStopJob = scope.launch {
            delay(12_000)
            stopScan()
        }
    }

    fun stopScan() {
        scanStopJob?.cancel()
        scanStopJob = null
        if (!scanning) return
        scanning = false
        if (hasScanPermission()) {
            runCatching { scanner?.stopScan(scanCallback) }
        }
        log.add("SCAN", "Scan stopped")
        if (_state.value is BleState.Scanning) {
            _state.value = BleState.Idle
        }
    }

    fun connect(address: String, name: String? = null) {
        synchronized(connectLock) {
            val state = _state.value
            val transitioning = state is BleState.Connecting ||
                state is BleState.Discovering ||
                state is BleState.Authenticating ||
                state is BleState.Subscribing
            if (connectInProgress || transitioning) {
                log.add("BLE", "Ignoring connect request: connection already in progress")
                return
            }
            connectInProgress = true
        }
        scope.launch {
            try {
                manualDisconnect = false
                reconnectAttempt = 0
                cancelReconnect()
                connectInternal(address, name, isReconnect = false)
            } finally {
                synchronized(connectLock) { connectInProgress = false }
            }
        }
    }

    fun disconnect() {
        scope.launch {
            manualDisconnect = true
            cancelReconnect()
            stopKeepAlive()
            stopScan()
            closeCurrentGatt("Disconnected by user")
            _state.value = BleState.Disconnected
            log.add("BLE", "Disconnected by user")
        }
    }

    fun forgetBike() {
        scope.launch {
            manualDisconnect = true
            cancelReconnect()
            stopKeepAlive()
            stopScan()
            closeCurrentGatt("Forgot bike")
            secureStore.clearAll()
            lastDeviceAddress = null
            _lastAddress.value = null
            _connectedAddress.value = null
            _phoneMode.value = PhoneMode.UNKNOWN
            _batteryLevel.value = null
            vehicleInfoRepository.reset()
            _state.value = BleState.Idle
            log.add("BLE", "Forgot bike: cleared stored AES key and saved address")
        }
    }

    fun requestPhoneMode() {
        scope.launch { requestPhoneModeInternal() }
    }

    fun close() {
        manualDisconnect = true
        cancelReconnect()
        stopKeepAlive()
        stopScan()
        closeCurrentGatt("Service closed")
        _connectedAddress.value = null
        _batteryLevel.value = null
        _phoneMode.value = PhoneMode.UNKNOWN
        vehicleInfoRepository.reset()
        _state.value = BleState.Idle
    }

    private fun cancelReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
    }

    private fun stopKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = null
    }

    private suspend fun connectInternal(address: String, name: String?, isReconnect: Boolean) {
        if (!hasConnectPermission()) {
            log.add("BLE", "Missing BLUETOOTH_CONNECT permission")
            _state.value = BleState.Error("Missing Bluetooth connect permission")
            return
        }
        val currentAdapter = adapter
        if (currentAdapter == null) {
            log.add("BLE", "Bluetooth adapter unavailable")
            _state.value = BleState.Error("Bluetooth not available")
            return
        }
        if (!currentAdapter.isEnabled) {
            log.add("BLE", "Bluetooth is turned off")
            _state.value = BleState.Error("Turn on Bluetooth")
            return
        }

        stopScan()
        closeCurrentGatt("Reconnecting")
        servicesDeferred = null
        _connectedAddress.value = null
        _batteryLevel.value = null
        _phoneMode.value = PhoneMode.UNKNOWN
        vehicleInfoRepository.reset()
        _state.value = if (isReconnect) BleState.Connecting else BleState.Connecting

        lastDeviceAddress = address
        _lastAddress.value = address
        runCatching { secureStore.saveLastDeviceAddress(address) }

        val device = try {
            currentAdapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            log.add("BLE", "Invalid device address: $address")
            _state.value = BleState.Error("Invalid device address")
            return
        }
        val label = name ?: address
        log.add("BLE", "Connecting to $label ($address)")
        val callback = createGattCallback()
        val newGatt = try {
            @Suppress("DEPRECATION")
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            log.add("BLE", "Connect permission error: ${e.message}")
            _state.value = BleState.Error("Bluetooth permission denied")
            return
        }
        if (newGatt == null) {
            log.add("BLE", "connectGatt returned null")
            _state.value = BleState.Error("Could not initiate connection")
            scheduleReconnect()
            return
        }
        gatt = newGatt
    }

    private fun closeCurrentGatt(reason: String) {
        val current = gatt ?: return
        gatt = null
        servicesDeferred?.complete(false)
        servicesDeferred = null
        failPending(reason)
        runCatching { current.disconnect() }
        runCatching { current.close() }
    }

    private fun failPending(reason: String) {
        val op = synchronized(pendingLock) {
            val current = pendingOp
            pendingOp = null
            current
        }
        when (op) {
            is PendingOp.Write -> op.deferred.completeExceptionally(IOException(reason))
            is PendingOp.Read -> op.deferred.completeExceptionally(IOException(reason))
            is PendingOp.DescriptorWrite -> op.deferred.completeExceptionally(IOException(reason))
            is PendingOp.Mtu -> op.deferred.completeExceptionally(IOException(reason))
            null -> Unit
        }
    }

    private fun scheduleReconnect() {
        if (manualDisconnect) return
        val address = lastDeviceAddress ?: return
        if (reconnectJob?.isActive == true) return
        val attempt = ++reconnectAttempt
        val delayMs = minOf(30_000L, 1_000L shl minOf(attempt - 1, 5))
        _state.value = BleState.Reconnecting(attempt, delayMs)
        log.add("BLE", "Reconnect in ${delayMs}ms (attempt $attempt, address=$address)")
        reconnectJob = scope.launch {
            delay(delayMs)
            reconnectJob = null
            if (manualDisconnect) return@launch
            val currentAdapter = adapter
            if (currentAdapter == null || !currentAdapter.isEnabled) {
                log.add("BLE", "Bluetooth off/unavailable during reconnect")
                scheduleReconnect()
                return@launch
            }
            log.add("BLE", "Reconnect attempt #$attempt")
            synchronized(connectLock) {
                if (connectInProgress || gatt != null) {
                    log.add("BLE", "Reconnect skipped: GATT connection already active or in progress")
                    return@launch
                }
                connectInProgress = true
            }
            try {
                connectInternal(address, null, isReconnect = true)
            } finally {
                synchronized(connectLock) { connectInProgress = false }
            }
        }
    }

    private fun createGattCallback(): BluetoothGattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(
            bluetoothGatt: BluetoothGatt,
            status: Int,
            newState: Int,
        ) {
            if (bluetoothGatt !== gatt) {
                runCatching { bluetoothGatt.close() }
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                log.add("BLE", "GATT connected (status=$status)")
                _connectedAddress.value = bluetoothGatt.device.address
                manualDisconnect = false
                scope.launch { handleGattConnected(bluetoothGatt) }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                log.add("BLE", "GATT disconnected (status=$status, state=$newState)")
                servicesDeferred?.complete(false)
                servicesDeferred = null
                failPending("GATT disconnected")
                if (gatt === bluetoothGatt) {
                    gatt = null
                    stopKeepAlive()
                    runCatching { bluetoothGatt.close() }
                    _connectedAddress.value = null
                }
                if (manualDisconnect) {
                    _state.value = BleState.Disconnected
                } else {
                    scheduleReconnect()
                }
            }
        }

        override fun onServicesDiscovered(bluetoothGatt: BluetoothGatt, status: Int) {
            if (bluetoothGatt !== gatt) return
            servicesDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onMtuChanged(bluetoothGatt: BluetoothGatt, mtu: Int, status: Int) {
            if (bluetoothGatt !== gatt) return
            val opener = synchronized(pendingLock) {
                val current = pendingOp
                if (current is PendingOp.Mtu) {
                    pendingOp = null
                    current
                } else {
                    null
                }
            }
            opener?.deferred?.complete(mtu)
            log.add("BLE", "MTU changed to $mtu (status=$status)")
        }

        override fun onCharacteristicWrite(
            bluetoothGatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (bluetoothGatt !== gatt) return
            val op = synchronized(pendingLock) {
                val current = pendingOp
                if (current is PendingOp.Write && current.uuid == characteristic.uuid) {
                    pendingOp = null
                    current
                } else {
                    null
                }
            } ?: return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                op.deferred.complete(Unit)
            } else {
                op.deferred.completeExceptionally(IOException("Write ${characteristic.uuid} failed status=$status"))
            }
        }

        override fun onDescriptorWrite(
            bluetoothGatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (bluetoothGatt !== gatt) return
            val op = synchronized(pendingLock) {
                val current = pendingOp
                if (current is PendingOp.DescriptorWrite && current.uuid == descriptor.uuid) {
                    pendingOp = null
                    current
                } else {
                    null
                }
            } ?: return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                op.deferred.complete(Unit)
            } else {
                op.deferred.completeExceptionally(IOException("Descriptor write failed status=$status"))
            }
        }

        override fun onCharacteristicRead(
            bluetoothGatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            handleCharacteristicRead(bluetoothGatt, characteristic, value, status)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicRead(
            bluetoothGatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            @Suppress("DEPRECATION")
            val value = characteristic.value?.copyOf() ?: ByteArray(0)
            handleCharacteristicRead(bluetoothGatt, characteristic, value, status)
        }

        override fun onCharacteristicChanged(
            bluetoothGatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            handleNotification(bluetoothGatt, characteristic, value)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            bluetoothGatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            @Suppress("DEPRECATION")
            val value = characteristic.value?.copyOf() ?: return
            handleNotification(bluetoothGatt, characteristic, value)
        }
    }

    private fun handleCharacteristicRead(
        bluetoothGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        status: Int,
    ) {
        if (bluetoothGatt !== gatt) return
        val op = synchronized(pendingLock) {
            val current = pendingOp
            if (current is PendingOp.Read && current.uuid == characteristic.uuid) {
                pendingOp = null
                current
            } else {
                null
            }
        } ?: return
        if (status == BluetoothGatt.GATT_SUCCESS) {
            op.deferred.complete(value)
        } else {
            op.deferred.completeExceptionally(IOException("Read ${characteristic.uuid} failed status=$status"))
        }
    }

    private fun handleNotification(
        bluetoothGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ) {
        if (bluetoothGatt !== gatt) return
        log.add("RX RAW", "${shortUuid(characteristic.uuid)} ${FrameCodec.hex(value)}")
        when (characteristic.uuid) {
            FrameCodec.CHAR_BUTTONS -> handleButtonNotification(value)
            FrameCodec.CHAR_DATA_CONTROL -> {
                val hex = FrameCodec.hex(value)
                val receipt = FrameCodec.parseReceipt(value)
                if (receipt != null) {
                    log.add("RX DATA", "$hex  ->  ${receipt.describe()}")
                } else {
                    log.add("RX DATA", "$hex")
                }
            }
            FrameCodec.CHAR_ASSIGNMENT_CONTROL -> {
                val hex = FrameCodec.hex(value)
                val result = FrameCodec.parseAssignmentResult(value)
                if (result != null) {
                    log.add("RX ASSIGN", "$hex  ->  ${result.describe()}")
                } else {
                    log.add("RX ASSIGN", "$hex")
                }
            }
            FrameCodec.CHAR_BATTERY_LEVEL -> {
                val level = value.firstOrNull()?.let { it.toInt() and 0xFF }
                if (level != null) {
                    _batteryLevel.value = level
                    log.add("BATTERY", "Level=$level%")
                }
            }
            FrameCodec.CHAR_DRIVING_INFO -> {
                log.add("RX DRIVING", FrameCodec.hex(value))
            }
            else -> {
                log.add("RX", "${shortUuid(characteristic.uuid)} ${FrameCodec.hex(value)}")
            }
        }
    }

    private fun handleButtonNotification(value: ByteArray) {
        if (value.isEmpty()) return
        val raw = value[0].toInt() and 0xFF
        val hex = FrameCodec.hex(value)
        val button = FrameCodec.decodeButton(raw)
        val decoded = button?.displayName ?: "UNKNOWN"
        log.add("RX BUTTON", "$hex  ->  $decoded")
        when (button) {
            FrameCodec.ButtonCode.MODE_SAB -> _phoneMode.value = PhoneMode.PHONE
            FrameCodec.ButtonCode.MODE_HU -> _phoneMode.value = PhoneMode.SCOOTER
            else -> Unit
        }
        _rawButtons.tryEmit(
            RawButtonEvent(
                raw = raw,
                rawHex = hex,
                timestamp = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun handleGattConnected(bluetoothGatt: BluetoothGatt) {
        try {
            _state.value = BleState.Discovering
            log.add("BLE", "Discovering services...")
            if (!discoverServices(bluetoothGatt)) {
                throw IOException("Service discovery failed")
            }
            val securityService = bluetoothGatt.getService(FrameCodec.SERVICE_SECURITY)
                ?: throw IOException("Stack A security service missing")
            val securityControl = securityService.getCharacteristic(FrameCodec.CHAR_SECURITY_CONTROL)
                ?: throw IOException("Security ControlPoint missing")
            val securityDataSource = securityService.getCharacteristic(FrameCodec.CHAR_SECURITY_DATA_SOURCE)
                ?: throw IOException("Security DataSource missing")
            val securityStatus = securityService.getCharacteristic(FrameCodec.CHAR_SECURITY_STATUS)
                ?: throw IOException("Security Status missing")

            val dataService = bluetoothGatt.getService(FrameCodec.SERVICE_DATA_COMM)
                ?: throw IOException("Stack A data comm service missing")
            val dataControl = dataService.getCharacteristic(FrameCodec.CHAR_DATA_CONTROL)
                ?: throw IOException("Data ControlPoint missing")
            val buttons = dataService.getCharacteristic(FrameCodec.CHAR_BUTTONS)
                ?: throw IOException("Button/Function Source missing")

            val assignmentService = bluetoothGatt.getService(FrameCodec.SERVICE_ASSIGNMENT)
                ?: throw IOException("Assignment service missing")
            val assignmentControl = assignmentService.getCharacteristic(FrameCodec.CHAR_ASSIGNMENT_CONTROL)
                ?: throw IOException("Assignment Control missing")

            log.add(
                "BLE",
                "Stack A characteristics found (data comm, security, assignment, buttons)",
            )

            val mtuResult = runCatching { requestMtuBlocking(bluetoothGatt, 512) }
            log.add("BLE", "Requested MTU 512 -> ${mtuResult.getOrElse { "failed (${it.message})" }}")

            _state.value = BleState.Authenticating
            authenticate(
                bluetoothGatt = bluetoothGatt,
                securityControl = securityControl,
                securityDataSource = securityDataSource,
                securityStatus = securityStatus,
            )

            _state.value = BleState.Subscribing
            enableNotifications(bluetoothGatt, dataControl)
            log.add("BLE", "Subscribed Data.ControlPoint receipts")

            dataService.getCharacteristic(FrameCodec.CHAR_DRIVING_INFO)?.let { drivingInfo ->
                runCatching { enableNotifications(bluetoothGatt, drivingInfo) }
                    .onSuccess { log.add("BLE", "Subscribed DrivingInfo") }
                    .onFailure { log.add("BLE", "DrivingInfo subscribe failed: ${it.message}") }
            }

            enableNotifications(bluetoothGatt, assignmentControl)
            log.add("BLE", "Subscribed Assignment.Control results")
            sendAssignments(bluetoothGatt, assignmentControl)

            enableNotifications(bluetoothGatt, buttons)
            log.add("BLE", "Subscribed Button/Function Source")

            readVehicleInfo(bluetoothGatt)
            readDeviceInfo(bluetoothGatt)
            setupBattery(bluetoothGatt)

            reconnectAttempt = 0
            _state.value = BleState.Ready
            log.add("BLE", "Ready: handshake complete, buttons active")
            startKeepAlive(bluetoothGatt)

            // Request phone-screen mode after setup, matching the verified baseline flow.
            scope.launch {
                delay(300)
                requestPhoneModeInternal()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            log.add("BLE", "Setup failed: ${t.message ?: t.javaClass.simpleName}")
            if (manualDisconnect) return
            _state.value = BleState.Error(t.message ?: "Setup failed")
            if (gatt === bluetoothGatt) {
                closeCurrentGatt("Setup failed")
            }
            scheduleReconnect()
        }
    }

    private suspend fun discoverServices(bluetoothGatt: BluetoothGatt): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        servicesDeferred = deferred
        if (!bluetoothGatt.discoverServices()) {
            servicesDeferred = null
            throw IOException("discoverServices() returned false")
        }
        return withTimeout(7_000) { deferred.await() }
    }

    private suspend fun authenticate(
        bluetoothGatt: BluetoothGatt,
        securityControl: BluetoothGattCharacteristic,
        securityDataSource: BluetoothGattCharacteristic,
        securityStatus: BluetoothGattCharacteristic,
    ) {
        val statusBytes = runCatching { readCharacteristic(bluetoothGatt, securityStatus) }.getOrNull()
        val secured = statusBytes?.firstOrNull()?.let { (it.toInt() and 0xFF) == 1 } ?: false
        log.add(
            "SEC",
            "Security.Status raw=${statusBytes?.let { FrameCodec.hex(it) } ?: "(read failed)"} -> unit_has_key=$secured",
        )

        var key = secureStore.loadBikeKey()
        if (key != null && !secured) {
            log.add("SEC", "Stored key found but bike reports no key; clearing stale key")
            secureStore.clearBikeKey()
            key = null
        }

        if (key == null) {
            if (secured) {
                throw HondaCryptoException(
                    "Bike already holds a pairing key; delete pairing on the bike or reset it before pairing",
                )
            }
            log.add("SEC", "No stored key; starting RSA-1024 pairing (not logging key material)")
            val keyPair = withContext(Dispatchers.Default) { HondaCrypto.generateRsaKeyPair() }
            val exchangeWrite = HondaCrypto.buildRsaExchangeWrite(keyPair)
            log.add("TX SEC", "RSA modulus write (${exchangeWrite.size} bytes, redacted)")
            writeCharacteristic(
                bluetoothGatt,
                securityControl,
                exchangeWrite,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
            )
            val response = readWithRetry(
                bluetoothGatt = bluetoothGatt,
                characteristic = securityDataSource,
                minSize = 128,
                attempts = 10,
                delayMs = 250,
                label = "RSA response",
            )
            val aesKey = withContext(Dispatchers.Default) {
                HondaCrypto.parseSecureExchangeResponse(keyPair.private, response)
            }
            secureStore.saveBikeKey(aesKey)
            key = aesKey
            log.add("SEC", "RSA response accepted: AES-128 key CRC OK, stored in encrypted DataStore (redacted)")
        } else {
            log.add("SEC", "Using stored bike AES key (redacted)")
        }

        val validationWrite = HondaCrypto.buildValidationWrite(key)
        log.add("TX SEC", "Key validation write (${validationWrite.size} bytes, redacted)")
        writeCharacteristic(
            bluetoothGatt,
            securityControl,
            validationWrite,
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
        )
        val validationResponse = readWithRetry(
            bluetoothGatt = bluetoothGatt,
            characteristic = securityDataSource,
            minSize = 18,
            attempts = 8,
            delayMs = 250,
            label = "validation response",
        )
        val result = HondaCrypto.parseValidationResponse(key, validationResponse)
        log.add("SEC", "Key validation successful; increment counter=${result.counter}")
    }

    private suspend fun readWithRetry(
        bluetoothGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        minSize: Int,
        attempts: Int,
        delayMs: Long,
        label: String,
    ): ByteArray {
        var lastSize = 0
        repeat(attempts) { attempt ->
            val data = runCatching { readCharacteristic(bluetoothGatt, characteristic) }.getOrNull()
            if (data != null) {
                lastSize = data.size
                if (data.size >= minSize) return data
                log.add("SEC", "$label attempt ${attempt + 1}: ${data.size} bytes (waiting)")
            }
            delay(delayMs)
        }
        throw IOException("$label unavailable (last size=$lastSize)")
    }

    private suspend fun sendAssignments(
        bluetoothGatt: BluetoothGatt,
        assignmentControl: BluetoothGattCharacteristic,
    ) {
        var requestId = 1
        for (volumeUp in listOf(true, false)) {
            val label = if (volumeUp) "VOLUME_UP" else "VOLUME_DOWN"
            val packet = FrameCodec.buildVolumeAssignment(requestId, volumeUp)
            log.add(
                "TX ASSIGN",
                "volume $label id=$requestId hex=${FrameCodec.hex(packet)}",
            )
            writeCharacteristic(
                bluetoothGatt,
                assignmentControl,
                packet,
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
            )
            delay(80)
            requestId++
        }
        val functions = listOf(
            FrameCodec.ButtonCode.PREVIOUS,
            FrameCodec.ButtonCode.NEXT,
            FrameCodec.ButtonCode.BACK,
            FrameCodec.ButtonCode.SELECT,
            FrameCodec.ButtonCode.VOLUME_MUTE,
            FrameCodec.ButtonCode.MENU,
            FrameCodec.ButtonCode.MODE_SAB,
            FrameCodec.ButtonCode.MODE_HU,
        )
        for (button in functions) {
            val packet = FrameCodec.buildFunctionAssignment(requestId, button.raw)
            log.add(
                "TX ASSIGN",
                "function ${button.displayName} id=$requestId hex=${FrameCodec.hex(packet)}",
            )
            writeCharacteristic(
                bluetoothGatt,
                assignmentControl,
                packet,
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
            )
            delay(80)
            requestId++
        }
        val end = FrameCodec.buildEndAssignment()
        log.add("TX ASSIGN", "end assignment hex=${FrameCodec.hex(end)}")
        writeCharacteristic(
            bluetoothGatt,
            assignmentControl,
            end,
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
        )
    }

    /**
     * Hook for the notification/navigation pipeline. Sends a cluster-indicator frame only when
     * the protocol flag in [UnverifiedLcdFrames] is enabled after live capture; otherwise logs it.
     */
    fun forwardClusterAlert(kind: FrameCodec.ClusterAlertKind, active: Boolean) {
        val frame = UnverifiedLcdFrames.buildAlertIconFrame(kind, active)
        if (frame == null) {
            log.add(
                "BLE",
                "Cluster ${kind.label} icon ${if (active) "ON" else "OFF"} " +
                    "(unverified LCD frame disabled)",
            )
            return
        }
        sendUnverifiedDataFrame(frame, "cluster ${kind.label} icon")
    }

    fun forwardNavigationUpdate(maneuver: String, distanceText: String?, roadName: String?) {
        val frame = UnverifiedLcdFrames.buildNavigationFrame(maneuver, distanceText, roadName)
        val summary = listOfNotNull(
            maneuver.takeIf { it.isNotBlank() },
            roadName?.takeIf { it.isNotBlank() }?.let { "onto $it" },
            distanceText?.takeIf { it.isNotBlank() }?.let { "in $it" },
        ).joinToString(" ")
        if (frame == null) {
            log.add("BLE", "Nav display update: $summary (unverified LCD frame disabled)")
            return
        }
        sendUnverifiedDataFrame(frame, "navigation $summary")
    }

    private fun sendUnverifiedDataFrame(frame: ByteArray, label: String) {
        scope.launch {
            val currentGatt = gatt
            if (currentGatt == null || _state.value != BleState.Ready) {
                log.add("BLE", "Skipped $label frame: bike not ready")
                return@launch
            }
            val dataControl = currentGatt.getService(FrameCodec.SERVICE_DATA_COMM)
                ?.getCharacteristic(FrameCodec.CHAR_DATA_CONTROL)
            if (dataControl == null) {
                log.add("BLE", "Skipped $label frame: Data.ControlPoint missing")
                return@launch
            }
            val hex = FrameCodec.hex(frame)
            runCatching {
                writeCharacteristic(
                    currentGatt,
                    dataControl,
                    frame,
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
                )
            }.onSuccess {
                log.add("TX DATA", "$label hex=$hex")
            }.onFailure {
                log.add("BLE", "$label write failed: ${it.message}")
            }
        }
    }

    private suspend fun requestPhoneModeInternal() {
        val currentGatt = gatt ?: return
        if (_state.value != BleState.Ready) return
        val dataControl = currentGatt.getService(FrameCodec.SERVICE_DATA_COMM)
            ?.getCharacteristic(FrameCodec.CHAR_DATA_CONTROL) ?: return
        val requestId = phoneRequestId
        phoneRequestId = (phoneRequestId + 1) and 0xFF
        val packet = FrameCodec.buildPhoneModeRequest(requestId)
        log.add("TX DATA", "phone-mode request id=$requestId hex=${FrameCodec.hex(packet)}")
        runCatching {
            writeCharacteristic(
                currentGatt,
                dataControl,
                packet,
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
            )
        }.onFailure {
            log.add("DATA", "Phone-mode request failed: ${it.message}")
        }
    }

    private suspend fun readVehicleInfo(bluetoothGatt: BluetoothGatt) {
        val service = bluetoothGatt.getService(FrameCodec.SERVICE_VEHICLE_INFO)
        if (service == null) {
            log.add("INFO", "Vehicle Information service not present")
            return
        }
        val entries = listOf(
            "vehicleType" to FrameCodec.CHAR_VEHICLE_TYPE,
            "displayCapability" to FrameCodec.CHAR_DISPLAY_CAPABILITY,
            "switchType" to FrameCodec.CHAR_SWITCH_TYPE,
            "categoryId" to FrameCodec.CHAR_CATEGORY_ID,
            "seriesCode" to FrameCodec.CHAR_SERIES_CODE,
            "destinationId" to FrameCodec.CHAR_DESTINATION_ID,
        )
        for ((label, uuid) in entries) {
            val characteristic = service.getCharacteristic(uuid) ?: continue
            val data = runCatching { readCharacteristic(bluetoothGatt, characteristic) }.getOrNull()
            if (data != null) {
                val hex = FrameCodec.hex(data)
                log.add("INFO", "$label=$hex")
                vehicleInfoRepository.update { info ->
                    when (label) {
                        "vehicleType" -> info.copy(vehicleType = hex)
                        "displayCapability" -> info.copy(displayCapability = hex)
                        "switchType" -> info.copy(switchType = hex)
                        "categoryId" -> info.copy(categoryId = hex)
                        "seriesCode" -> info.copy(seriesCode = hex)
                        "destinationId" -> info.copy(destinationId = hex)
                        else -> info
                    }
                }
            } else {
                log.add("INFO", "$label read failed")
            }
        }
    }

    private suspend fun readDeviceInfo(bluetoothGatt: BluetoothGatt) {
        val service = bluetoothGatt.getService(FrameCodec.SERVICE_DEVICE_INFO) ?: run {
            log.add("INFO", "Device Information service not present")
            return
        }
        val entries = listOf(
            "modelNumber" to FrameCodec.CHAR_DIS_MODEL_NUMBER,
            "serialNumber" to FrameCodec.CHAR_DIS_SERIAL_NUMBER,
            "firmwareRevision" to FrameCodec.CHAR_DIS_FIRMWARE_REVISION,
            "hardwareRevision" to FrameCodec.CHAR_DIS_HARDWARE_REVISION,
            "softwareRevision" to FrameCodec.CHAR_DIS_SOFTWARE_REVISION,
            "manufacturer" to FrameCodec.CHAR_DIS_MANUFACTURER_NAME,
        )
        for ((label, uuid) in entries) {
            val characteristic = service.getCharacteristic(uuid) ?: continue
            val data = runCatching { readCharacteristic(bluetoothGatt, characteristic) }.getOrNull()
            if (data != null) {
                val text = data.toString(Charsets.UTF_8).trim()
                log.add("INFO", "$label=$text")
                vehicleInfoRepository.update { info ->
                    when (label) {
                        "modelNumber" -> info.copy(modelNumber = text)
                        "serialNumber" -> info.copy(serialNumber = text)
                        "firmwareRevision" -> info.copy(firmwareRevision = text)
                        "hardwareRevision" -> info.copy(hardwareRevision = text)
                        "softwareRevision" -> info.copy(softwareRevision = text)
                        "manufacturer" -> info.copy(manufacturer = text)
                        else -> info
                    }
                }
            } else {
                log.add("INFO", "$label read failed")
            }
        }
    }

    private suspend fun setupBattery(bluetoothGatt: BluetoothGatt) {
        val characteristic = bluetoothGatt.getService(FrameCodec.SERVICE_BATTERY)
            ?.getCharacteristic(FrameCodec.CHAR_BATTERY_LEVEL) ?: return
        runCatching { readCharacteristic(bluetoothGatt, characteristic) }
            .getOrNull()
            ?.firstOrNull()
            ?.let {
                val level = it.toInt() and 0xFF
                _batteryLevel.value = level
                log.add("BATTERY", "Initial level=$level%")
            }
        runCatching { enableNotifications(bluetoothGatt, characteristic) }
            .onFailure { log.add("BATTERY", "Battery notify subscribe failed: ${it.message}") }
    }

    private fun startKeepAlive(bluetoothGatt: BluetoothGatt) {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive && gatt === bluetoothGatt && _state.value == BleState.Ready) {
                delay(15_000)
                if (gatt !== bluetoothGatt || _state.value != BleState.Ready) break
                val securityStatus = bluetoothGatt.getService(FrameCodec.SERVICE_SECURITY)
                    ?.getCharacteristic(FrameCodec.CHAR_SECURITY_STATUS)
                val status = if (securityStatus != null) {
                    runCatching { readCharacteristic(bluetoothGatt, securityStatus) }.getOrNull()
                } else {
                    null
                }
                if (status != null) {
                    log.add("KEEPALIVE", "Security.Status=${FrameCodec.hex(status)}")
                } else {
                    val battery = bluetoothGatt.getService(FrameCodec.SERVICE_BATTERY)
                        ?.getCharacteristic(FrameCodec.CHAR_BATTERY_LEVEL)
                    if (battery != null) {
                        val data = runCatching { readCharacteristic(bluetoothGatt, battery) }.getOrNull()
                        val level = data?.firstOrNull()?.let { it.toInt() and 0xFF }
                        if (level != null) {
                            _batteryLevel.value = level
                            log.add("KEEPALIVE", "Battery=$level%")
                        } else {
                            log.add("KEEPALIVE", "Read failed; waiting for GATT disconnect")
                        }
                    }
                }
            }
        }
    }

    private suspend fun enableNotifications(
        bluetoothGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
    ) {
        if (!bluetoothGatt.setCharacteristicNotification(characteristic, true)) {
            throw IOException("setCharacteristicNotification failed for ${characteristic.uuid}")
        }
        val descriptor = characteristic.getDescriptor(FrameCodec.CCCD)
            ?: throw IOException("CCCD missing for ${characteristic.uuid}")
        writeDescriptor(
            bluetoothGatt,
            descriptor,
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE,
        )
    }

    private suspend fun requestMtuBlocking(bluetoothGatt: BluetoothGatt, mtu: Int): Int {
        return opMutex.withLock {
            val deferred = CompletableDeferred<Int>()
            val op = PendingOp.Mtu(deferred)
            synchronized(pendingLock) { pendingOp = op }
            try {
                if (!bluetoothGatt.requestMtu(mtu)) {
                    throw IOException("requestMtu returned false")
                }
                withTimeout(5_000) { deferred.await() }
            } finally {
                synchronized(pendingLock) {
                    if (pendingOp === op) pendingOp = null
                }
            }
        }
    }

    private suspend fun writeCharacteristic(
        bluetoothGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: Int,
    ) {
        opMutex.withLock {
            val deferred = CompletableDeferred<Unit>()
            val op = PendingOp.Write(characteristic.uuid, deferred)
            synchronized(pendingLock) { pendingOp = op }
            try {
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    bluetoothGatt.writeCharacteristic(characteristic, value, writeType) ==
                        BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run {
                        characteristic.writeType = writeType
                        characteristic.value = value
                        bluetoothGatt.writeCharacteristic(characteristic)
                    }
                }
                if (!started) {
                    throw IOException("writeCharacteristic start failed for ${characteristic.uuid}")
                }
                withTimeout(5_000) { deferred.await() }
            } finally {
                synchronized(pendingLock) {
                    if (pendingOp === op) pendingOp = null
                }
            }
        }
    }

    private suspend fun readCharacteristic(
        bluetoothGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
    ): ByteArray {
        return opMutex.withLock {
            val deferred = CompletableDeferred<ByteArray>()
            val op = PendingOp.Read(characteristic.uuid, deferred)
            synchronized(pendingLock) { pendingOp = op }
            try {
                val started = bluetoothGatt.readCharacteristic(characteristic)
                if (!started) {
                    throw IOException("readCharacteristic start failed for ${characteristic.uuid}")
                }
                withTimeout(5_000) { deferred.await() }
            } finally {
                synchronized(pendingLock) {
                    if (pendingOp === op) pendingOp = null
                }
            }
        }
    }

    private suspend fun writeDescriptor(
        bluetoothGatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ) {
        opMutex.withLock {
            val deferred = CompletableDeferred<Unit>()
            val op = PendingOp.DescriptorWrite(descriptor.uuid, deferred)
            synchronized(pendingLock) { pendingOp = op }
            try {
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    bluetoothGatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run {
                        @Suppress("DEPRECATION")
                        descriptor.value = value
                        bluetoothGatt.writeDescriptor(descriptor)
                    }
                }
                if (!started) {
                    throw IOException("writeDescriptor start failed for ${descriptor.uuid}")
                }
                withTimeout(5_000) { deferred.await() }
            } finally {
                synchronized(pendingLock) {
                    if (pendingOp === op) pendingOp = null
                }
            }
        }
    }

    private fun hasScanPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasConnectPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    private fun shortUuid(uuid: UUID): String = uuid.toString().substring(0, 8)
}
