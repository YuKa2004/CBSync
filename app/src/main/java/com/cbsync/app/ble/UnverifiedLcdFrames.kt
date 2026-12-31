package com.cbsync.app.ble

/**
 * Isolated home for LCD-cluster display frames whose byte encoding is NOT yet verified against a
 * live CB350 H'ness capture.
 *
 * Keep [ENABLED] false until a btsnoop_hci.log capture confirms the real payload layout; while
 * disabled the builders return null and BleManager only logs the pending UI event.
 */
object UnverifiedLcdFrames {
    const val ENABLED = false

    /** Placeholder alert-icon frame. Do not treat these bytes as a real Honda protocol frame. */
    fun buildAlertIconFrame(kind: FrameCodec.ClusterAlertKind, active: Boolean): ByteArray? {
        if (!ENABLED) return null
        return byteArrayOf(
            0x10,
            kind.ordinal.toByte(),
            if (active) 0x01 else 0x00,
        )
    }

    /** Placeholder turn-by-turn frame. Do not treat these bytes as a real Honda protocol frame. */
    fun buildNavigationFrame(
        maneuver: String,
        distanceText: String?,
        roadName: String?,
    ): ByteArray? {
        if (!ENABLED) return null
        val instruction = listOfNotNull(
            maneuver.takeIf { it.isNotBlank() },
            distanceText?.takeIf { it.isNotBlank() },
            roadName?.takeIf { it.isNotBlank() },
        ).joinToString(" |").toByteArray(Charsets.UTF_8)
        return byteArrayOf(0x11) + instruction.take(40)
    }
}
