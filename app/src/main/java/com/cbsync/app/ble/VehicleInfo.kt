package com.cbsync.app.ble

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class VehicleInfo(
    val vehicleType: String? = null,
    val displayCapability: String? = null,
    val switchType: String? = null,
    val categoryId: String? = null,
    val seriesCode: String? = null,
    val destinationId: String? = null,
    val modelNumber: String? = null,
    val serialNumber: String? = null,
    val firmwareRevision: String? = null,
    val hardwareRevision: String? = null,
    val softwareRevision: String? = null,
    val manufacturer: String? = null,
)

class VehicleInfoRepository(private val log: DebugLog) {
    private val _info = MutableStateFlow(VehicleInfo())
    val info: StateFlow<VehicleInfo> = _info.asStateFlow()

    fun update(transform: (VehicleInfo) -> VehicleInfo) {
        _info.update(transform)
    }

    fun reset() {
        _info.value = VehicleInfo()
    }
}
