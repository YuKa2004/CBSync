package com.cbsync.app.companion

import android.companion.CompanionDeviceService
import android.content.Intent
import androidx.core.content.ContextCompat
import com.cbsync.app.ble.DebugLog
import com.cbsync.app.service.RideService
import java.util.Locale

/**
 * System-bound CompanionDeviceService.
 *
 * Android starts/binds this service when an associated bike powers on and calls
 * [onDeviceAppeared]. We immediately ask [RideService] to start and connect; this works from the
 * background thanks to REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND.
 *
 * We intentionally override the String callback (API 31+). On API 33+, the default
 * CompanionDeviceService.onDeviceAppeared(AssociationInfo) implementation delegates to the
 * String overload for non-self-managed associations, which keeps Android 12/12L compatibility
 * without referencing the API-33-only AssociationInfo type in this class.
 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class BikePresenceService : CompanionDeviceService() {
    private val log: DebugLog get() = DebugLog.shared

    override fun onDeviceAppeared(address: String) {
        handleDeviceAppeared(address)
    }

    override fun onDeviceDisappeared(address: String) {
        log.add("CDM", "Bike disappeared from presence observation: ${address.uppercase(Locale.ROOT)}")
    }

    private fun handleDeviceAppeared(address: String) {
        val normalized = address.uppercase(Locale.ROOT)
        log.add("CDM", "Bike presence detected: $normalized; waking RideService")
        val intent = Intent(this, RideService::class.java).apply {
            action = RideService.ACTION_BIKE_APPEARED
            putExtra(RideService.EXTRA_DEVICE_ADDRESS, normalized)
        }
        runCatching {
            ContextCompat.startForegroundService(this, intent)
        }.onFailure {
            log.add("CDM", "Could not wake RideService: ${it.javaClass.simpleName}: ${it.message}")
        }
    }
}
