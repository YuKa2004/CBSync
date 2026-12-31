package com.cbsync.app.media

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.cbsync.app.ble.DebugLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class HeadsetDevice(
    val id: Int,
    val name: String,
    val typeLabel: String,
)

data class HeadsetState(
    val connected: Boolean = false,
    val deviceName: String? = null,
    val devices: List<HeadsetDevice> = emptyList(),
)

/**
 * Event-driven headset/headphone monitor.
 *
 * Uses [AudioManager.registerAudioDeviceCallback] only — there is no polling loop. Tracks wired
 * and Bluetooth output devices (A2DP, SCO, BLE Audio, USB, hearing aids) and publishes a
 * [HeadsetState] whenever the set of connected audio outputs changes.
 */
class HeadsetMonitor(
    context: Context,
    private val log: DebugLog,
) {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(HeadsetState())
    val state: StateFlow<HeadsetState> = _state.asStateFlow()

    private var registered = false

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refresh("added")
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refresh("removed")
        }
    }

    init {
        refreshInitial()
        register()
    }

    /** Re-reads the current outputs once (used on startup / when returning to the app). */
    fun refresh(reason: String = "refresh") {
        val devices = collectHeadsetDevices()
        publish(devices, reason)
    }

    fun close() {
        if (!registered) return
        registered = false
        runCatching { audioManager?.unregisterAudioDeviceCallback(callback) }
    }

    private fun refreshInitial() {
        register()
        refresh("initial")
    }

    private fun register() {
        if (registered) return
        val manager = audioManager ?: return
        runCatching {
            manager.registerAudioDeviceCallback(callback, mainHandler)
            registered = true
        }.onFailure {
            log.add("HEADSET", "Could not observe audio devices: ${it.message}")
        }
    }

    private fun collectHeadsetDevices(): List<HeadsetDevice> {
        val manager = audioManager ?: return emptyList()
        val outputs = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrDefault(emptyArray())
        return outputs
            .filter { it.type in HEADSET_TYPES }
            .map { info ->
                val name = info.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: typeLabel(info.type)
                HeadsetDevice(
                    id = info.id,
                    name = name,
                    typeLabel = typeLabel(info.type),
                )
            }
            .distinctBy { it.id }
    }

    private fun publish(devices: List<HeadsetDevice>, reason: String) {
        val primary = devices.firstOrNull { it.typeLabel.contains("A2DP") }
            ?: devices.firstOrNull { it.typeLabel.contains("BLE") }
            ?: devices.firstOrNull()
        val next = HeadsetState(
            connected = devices.isNotEmpty(),
            deviceName = primary?.name,
            devices = devices,
        )
        if (next == _state.value) return
        _state.value = next
        if (next.connected) {
            val names = next.devices.joinToString(", ") { "${it.name} (${it.typeLabel})" }
            log.add("HEADSET", "Connected: $names [$reason]")
        } else {
            log.add("HEADSET", "No headset connected [$reason]")
        }
    }

    private fun typeLabel(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE Headset"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE Audio"
        AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing Aid"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Headset"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones"
        else -> "Audio Device"
    }

    private companion object {
        val HEADSET_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        )
    }
}
