package com.cbsync.app.ble

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

sealed interface BleState {
    data object Idle : BleState
    data object Scanning : BleState
    data object Connecting : BleState
    data object Discovering : BleState
    data object Authenticating : BleState
    data object Subscribing : BleState
    data object Ready : BleState
    data class Reconnecting(val attempt: Int, val delayMs: Long) : BleState
    data class Error(val message: String) : BleState
    data object Disconnected : BleState

    val label: String
        get() = when (this) {
            Idle -> "Idle"
            Scanning -> "Scanning"
            Connecting -> "Connecting"
            Discovering -> "Discovering services"
            Authenticating -> "Authenticating"
            Subscribing -> "Setting up channels"
            Ready -> "Ready"
            is Reconnecting -> "Reconnecting (#$attempt in ${delayMs / 1000}s)"
            is Error -> "Error: $message"
            Disconnected -> "Disconnected"
        }
}

data class ScannedDevice(
    val address: String,
    val name: String?,
    val rssi: Int,
    val lastSeen: Long,
)

data class RawButtonEvent(
    val raw: Int,
    val rawHex: String,
    val timestamp: Long,
)

enum class PhoneMode(val label: String) {
    UNKNOWN("Unknown"),
    SCOOTER("Scooter / HU mode"),
    PHONE("Phone / SAB mode"),
}

data class LogEntry(
    val timestamp: Long,
    val tag: String,
    val message: String,
) {
    fun format(): String = "${TIME_FORMAT.format(Date(timestamp))} [$tag] $message"

    companion object {
        private val TIME_FORMAT = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }
}

/**
 * In-memory, bounded debug log. Secrets (AES keys, raw key-exchange plaintext) are never added here.
 */
class DebugLog(private val maxEntries: Int = 1500) {
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    private val onceKeys = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    fun add(tag: String, message: String) {
        val entry = LogEntry(System.currentTimeMillis(), tag, message)
        _entries.update { old ->
            val next = old + entry
            if (next.size > maxEntries) next.takeLast(maxEntries) else next
        }
    }

    /**
     * Adds [message] only once per process for [key]. Used for noisy startup/status lines that
     * would otherwise repeat every time the foreground service is recreated.
     */
    fun addOnce(key: String, tag: String, message: String) {
        if (!onceKeys.add(key)) return
        add(tag, message)
    }

    fun clear() {
        _entries.value = emptyList()
    }

    fun exportText(): String = _entries.value.joinToString("\n") { it.format() }

    companion object {
        /** Process-wide log shared by RideService, the notification listener and other modules. */
        val shared: DebugLog by lazy { DebugLog() }
    }
}
