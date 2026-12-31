package com.cbsync.app.companion

import android.bluetooth.le.ScanFilter
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.cbsync.app.ble.DebugLog
import java.util.Locale
import java.util.regex.Pattern
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CompanionAssociation(
    val address: String,
    val displayName: String?,
)

data class CompanionState(
    val available: Boolean = false,
    val associations: List<CompanionAssociation> = emptyList(),
) {
    fun isAssociated(address: String?): Boolean =
        !address.isNullOrBlank() &&
            associations.any { it.address.equals(address, ignoreCase = true) }
}

/**
 * Wraps [CompanionDeviceManager] for zero-drain bike presence wake-ups.
 *
 * When the bike is associated and [CompanionDeviceManager.startObservingDevicePresence] is active,
 * Android binds [BikePresenceService] and calls `onDeviceAppeared(address)` as soon as the CB350
 * powers on, allowing [RideService][com.cbsync.app.service.RideService] to be started from the
 * background. If CDM is unavailable or association is declined, normal BLE scan/connect remains
 * the fallback path.
 */
class BikeCompanionManager(
    context: Context,
    private val log: DebugLog,
) {
    private val appContext = context.applicationContext
    private val cdm: CompanionDeviceManager? =
        appContext.getSystemService(CompanionDeviceManager::class.java)

    private val _state = MutableStateFlow(CompanionState(available = cdm != null))
    val state: StateFlow<CompanionState> = _state.asStateFlow()

    private val observedLock = Any()
    private val observedAddresses = mutableSetOf<String>()

    init {
        refresh()
    }

    fun refresh() {
        val associations = readAssociations()
        _state.value = CompanionState(
            available = cdm != null,
            associations = associations,
        )
    }

    fun isAssociated(address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        return _state.value.isAssociated(address) ||
            readAssociations().any { it.address.equals(address, ignoreCase = true) }
    }

    /**
     * Starts observing every existing association (for example after a process/service start).
     * Called only while Auto-Connect is enabled so a disabled setting causes no wake-ups.
     */
    fun observeAllAssociations() {
        val manager = cdm ?: return
        val associations = readAssociations()
        _state.value = CompanionState(available = true, associations = associations)
        associations.forEach { association -> startObserving(manager, association.address) }
    }

    /** Re-reads associations and starts observing them (used after the consent activity returns). */
    fun refreshAndObserveAll() {
        refresh()
        observeAllAssociations()
    }

    fun stopObservingAll() {
        val manager = cdm ?: return
        val associations = readAssociations()
        _state.value = CompanionState(available = true, associations = associations)
        associations.forEach { association ->
            runCatching { manager.stopObservingDevicePresence(association.address) }
            synchronized(observedLock) {
                observedAddresses.remove(association.address.uppercase(Locale.ROOT))
            }
        }
        log.addOnce("cdm-stop-observe", "CDM", "Stopped observing bike presence (Auto-Connect off)")
    }

    fun observeDevicePresence(address: String): Boolean {
        val manager = cdm ?: return false
        val rawAddress = readAssociations()
            .firstOrNull { it.address.equals(address, ignoreCase = true) }
            ?.address
            ?: address
        return startObserving(manager, rawAddress)
    }

    private fun startObserving(manager: CompanionDeviceManager, address: String): Boolean {
        val display = address.uppercase(Locale.ROOT)
        synchronized(observedLock) {
            if (!observedAddresses.add(display)) return true
        }
        return runCatching {
            manager.startObservingDevicePresence(display)
            true
        }.onSuccess {
            log.addOnce(
                "cdm-observe-${display}",
                "CDM",
                "Observing bike presence for $display",
            )
        }.onFailure {
            synchronized(observedLock) { observedAddresses.remove(display) }
            log.add(
                "CDM",
                "Could not observe $display: ${it.javaClass.simpleName}: ${it.message}",
            )
        }.getOrDefault(false)
    }

    /**
     * Associates the bike via the system CompanionDeviceManager consent UI.
     *
     * [onIntentSender] is invoked on the main thread and MUST launch the provided sender from an
     * Activity using `startIntentSenderForResult` (for example through
     * `ActivityResultContracts.StartIntentSenderForResult`). The UI should call
     * [onAssociationResult] when that activity result returns.
     */
    fun associateBike(
        requestedAddress: String?,
        displayName: String? = "HONDA BTU",
        observeAfterAssociation: Boolean = true,
        onIntentSender: (IntentSender) -> Unit,
        onAssociated: (String) -> Unit = {},
    ): Boolean {
        val manager = cdm
        if (manager == null) {
            log.add("CDM", "CompanionDeviceManager unavailable; using BLE scan/connect fallback")
            return false
        }
        val request = try {
            buildAssociationRequest(requestedAddress, displayName)
        } catch (t: Throwable) {
            log.add("CDM", "Could not build association request: ${t.message}")
            return false
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                associateApi33(
                    manager = manager,
                    request = request,
                    observeAfterAssociation = observeAfterAssociation,
                    onIntentSender = onIntentSender,
                    onAssociated = onAssociated,
                )
            } else {
                associateLegacy(manager, request, onIntentSender)
            }
            log.add("CDM", "Association request started for ${requestedAddress ?: "HONDA BTU"}")
            true
        } catch (t: Throwable) {
            log.add("CDM", "Could not start association: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    /**
     * Called from the UI after the CompanionDeviceManager consent activity finishes.
     * On success the newly-created association is re-read and observed.
     */
    fun onAssociationResult(success: Boolean, observe: Boolean = true) {
        if (success) {
            log.add("CDM", "Association consent completed")
            if (observe) {
                refreshAndObserveAll()
            } else {
                refresh()
            }
        } else {
            log.add("CDM", "Association cancelled or failed")
            refresh()
        }
    }

    private fun buildAssociationRequest(
        requestedAddress: String?,
        displayName: String?,
    ): AssociationRequest {
        val filter = if (!requestedAddress.isNullOrBlank()) {
            BluetoothLeDeviceFilter.Builder()
                .setScanFilter(
                    ScanFilter.Builder()
                        .setDeviceAddress(requestedAddress.uppercase(Locale.ROOT))
                        .build(),
                )
                .build()
        } else {
            BluetoothLeDeviceFilter.Builder()
                .setNamePattern(Pattern.compile("HONDA BTU", Pattern.CASE_INSENSITIVE))
                .build()
        }
        val builder = AssociationRequest.Builder()
            .setSingleDevice(true)
            .addDeviceFilter(filter)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            builder.setDisplayName(displayName ?: "HONDA BTU")
        }
        return builder.build()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun associateApi33(
        manager: CompanionDeviceManager,
        request: AssociationRequest,
        observeAfterAssociation: Boolean,
        onIntentSender: (IntentSender) -> Unit,
        onAssociated: (String) -> Unit,
    ) {
        manager.associate(
            request,
            ContextCompat.getMainExecutor(appContext),
            object : CompanionDeviceManager.Callback() {
                override fun onAssociationPending(intentSender: IntentSender) {
                    log.add("CDM", "Association pending; waiting for user confirmation")
                    onIntentSender(intentSender)
                }

                override fun onAssociationCreated(association: android.companion.AssociationInfo) {
                    val address = association.deviceMacAddress?.toString()
                        ?.uppercase(Locale.ROOT)
                    if (address.isNullOrBlank()) {
                        log.add("CDM", "Association created without a device address")
                        refresh()
                        return
                    }
                    val label = association.displayName?.toString()
                        ?: "HONDA BTU"
                    log.add("CDM", "Associated $label ($address)")
                    if (observeAfterAssociation) startObserving(manager, address)
                    refresh()
                    onAssociated(address)
                }

                override fun onFailure(error: CharSequence?) {
                    log.add("CDM", "Association failed: ${error ?: "unknown error"}")
                    refresh()
                }
            },
        )
    }

    @Suppress("DEPRECATION")
    private fun associateLegacy(
        manager: CompanionDeviceManager,
        request: AssociationRequest,
        onIntentSender: (IntentSender) -> Unit,
    ) {
        manager.associate(
            request,
            object : CompanionDeviceManager.Callback() {
                override fun onDeviceFound(intentSender: IntentSender) {
                    log.add("CDM", "Association pending; waiting for user confirmation")
                    onIntentSender(intentSender)
                }

                override fun onFailure(error: CharSequence?) {
                    log.add("CDM", "Association failed: ${error ?: "unknown error"}")
                    refresh()
                }
            },
            Handler(Looper.getMainLooper()),
        )
    }

    @Suppress("DEPRECATION")
    fun forget(address: String?) {
        val manager = cdm ?: return
        val target = address?.takeIf { it.isNotBlank() } ?: return
        val rawAddress = readAssociations()
            .firstOrNull { it.address.equals(target, ignoreCase = true) }
            ?.address
            ?.uppercase(Locale.ROOT)
            ?: target.uppercase(Locale.ROOT)
        runCatching { manager.stopObservingDevicePresence(rawAddress) }
        synchronized(observedLock) {
            observedAddresses.remove(rawAddress.uppercase(Locale.ROOT))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val associationId = runCatching {
                manager.myAssociations
                    .firstOrNull { it.deviceMacAddress?.toString().equals(rawAddress, ignoreCase = true) }
                    ?.id
            }.getOrNull()
            if (associationId != null) {
                runCatching { manager.disassociate(associationId) }
                    .onFailure { log.add("CDM", "Could not remove association for $rawAddress: ${it.message}") }
            } else {
                runCatching { manager.disassociate(rawAddress) }
                    .onFailure { log.add("CDM", "Could not remove association for $rawAddress: ${it.message}") }
            }
        } else {
            runCatching { manager.disassociate(rawAddress) }
                .onFailure { log.add("CDM", "Could not remove association for $rawAddress: ${it.message}") }
        }
        refresh()
    }

    @Suppress("DEPRECATION")
    private fun readAssociations(): List<CompanionAssociation> {
        val manager = cdm ?: return emptyList()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                manager.myAssociations.mapNotNull { info ->
                    val address = info.deviceMacAddress?.toString()
                        ?.uppercase(Locale.ROOT)
                        ?: return@mapNotNull null
                    CompanionAssociation(
                        address = address,
                        displayName = info.displayName?.toString(),
                    )
                }
            }.getOrDefault(emptyList())
        } else {
            runCatching {
                manager.associations.map { address ->
                    CompanionAssociation(
                        address = address.uppercase(Locale.ROOT),
                        displayName = null,
                    )
                }
            }.getOrDefault(emptyList())
        }
    }
}
