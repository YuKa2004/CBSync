package com.cbsync.app.ble

import java.util.UUID

/**
 * Stack A (PCX / CB350 H'ness indicator-cluster) UUIDs and frame encoding/decoding.
 * Firmware/DFU UUIDs and commands are deliberately not included.
 */
object FrameCodec {
    // Services
    val SERVICE_SECURITY: UUID = UUID.fromString("592c1017-9c7b-4a35-aba6-f268592fb8fc")
    val SERVICE_DATA_COMM: UUID = UUID.fromString("8536e103-6771-4d4b-9702-287cb5e1340f")
    val SERVICE_ASSIGNMENT: UUID = UUID.fromString("f0746e98-61d6-4570-be7e-7635c65c21cb")
    val SERVICE_VEHICLE_INFO: UUID = UUID.fromString("4d87b1ea-528b-4798-b002-e2e1442a2e86")

    val SCAN_SERVICE_UUIDS: List<UUID> = listOf(
        SERVICE_SECURITY,
        SERVICE_DATA_COMM,
        SERVICE_ASSIGNMENT,
        SERVICE_VEHICLE_INFO,
    )

    // Stack A characteristics
    val CHAR_SECURITY_CONTROL: UUID = UUID.fromString("4fa28b27-6938-48f8-980e-7c7c9acc6c1e")
    val CHAR_SECURITY_DATA_SOURCE: UUID = UUID.fromString("ebb3656f-03a5-44ce-a22c-70cfccf5e247")
    val CHAR_SECURITY_STATUS: UUID = UUID.fromString("a65b7152-589e-4933-a426-8f729bfad439")
    val CHAR_DATA_CONTROL: UUID = UUID.fromString("d2e23443-f1ad-4293-a70b-a9fd163f7b00")
    val CHAR_BUTTONS: UUID = UUID.fromString("6c060578-d1d9-460a-b86f-eb97f01b2227")
    val CHAR_DRIVING_INFO: UUID = UUID.fromString("bb1d5836-bf35-11ed-afa1-0242ac120002")
    val CHAR_ASSIGNMENT_CONTROL: UUID = UUID.fromString("4f5fbe6b-474b-4820-833f-95bfbf525d9f")

    // Vehicle Info characteristics (order per baseline table)
    val CHAR_VEHICLE_TYPE: UUID = UUID.fromString("5738696d-45b3-475f-81d8-cc685d56ec18")
    val CHAR_DISPLAY_CAPABILITY: UUID = UUID.fromString("0ad39e0b-b78d-4252-9917-1aa31a915da7")
    val CHAR_SWITCH_TYPE: UUID = UUID.fromString("ddd14e97-636d-4338-a798-94cf7ce13667")
    val CHAR_CATEGORY_ID: UUID = UUID.fromString("3f033888-0211-472e-9405-6525d4e4ddc7")
    val CHAR_SERIES_CODE: UUID = UUID.fromString("5074e0e8-006f-41ac-aa0f-de6e4649a830")
    val CHAR_DESTINATION_ID: UUID = UUID.fromString("55f7910b-8cda-458b-9b54-8a7da8cd79d4")

    // Standard GATT
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    val SERVICE_DEVICE_INFO: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
    val CHAR_DIS_MODEL_NUMBER: UUID = UUID.fromString("00002a24-0000-1000-8000-00805f9b34fb")
    val CHAR_DIS_SERIAL_NUMBER: UUID = UUID.fromString("00002a25-0000-1000-8000-00805f9b34fb")
    val CHAR_DIS_FIRMWARE_REVISION: UUID = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb")
    val CHAR_DIS_HARDWARE_REVISION: UUID = UUID.fromString("00002a27-0000-1000-8000-00805f9b34fb")
    val CHAR_DIS_SOFTWARE_REVISION: UUID = UUID.fromString("00002a28-0000-1000-8000-00805f9b34fb")
    val CHAR_DIS_MANUFACTURER_NAME: UUID = UUID.fromString("00002a29-0000-1000-8000-00805f9b34fb")
    val SERVICE_BATTERY: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    val CHAR_BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")

    enum class ClusterAlertKind(val label: String) {
        MESSAGE("message"),
        CALL("call"),
        MEDIA("media"),
        NAVIGATION("navigation"),
    }

    enum class ButtonCode(val raw: Int, val displayName: String) {
        PREVIOUS(0x01, "PREVIOUS"),
        NEXT(0x02, "NEXT"),
        BACK(0x03, "BACK"),
        SELECT(0x04, "SELECT"),
        VOLUME_UP(0x05, "VOLUME_UP"),
        VOLUME_DOWN(0x06, "VOLUME_DOWN"),
        VOLUME_MUTE(0x07, "VOLUME_MUTE"),
        MENU(0x08, "MENU"),
        MODE_SAB(0x09, "MODE_SAB"),
        MODE_HU(0x0A, "MODE_HU"),
        ;

        companion object {
            fun fromRaw(raw: Int): ButtonCode? = entries.firstOrNull { it.raw == raw }
        }
    }

    data class Receipt(
        val command: Int,
        val requestId: Int,
        val status: Int,
        val errorPosition: Int?,
    ) {
        fun describe(): String =
            "receipt cmd=0x${command.toString(16).padStart(2, '0')} requestId=$requestId " +
                "status=$status (${statusLabel(status)})" +
                (errorPosition?.let { " errorPos=$it" } ?: "")
    }

    data class AssignmentResult(
        val command: Int,
        val requestId: Int,
        val status: Int,
        val errorPosition: Int?,
    ) {
        fun describe(): String =
            "assignment result cmd=$command requestId=$requestId " +
                "status=$status (${statusLabel(status)})" +
                (errorPosition?.let { " errorPos=$it" } ?: "")
    }

    fun decodeButton(raw: Int): ButtonCode? = ButtonCode.fromRaw(raw)

    fun statusLabel(status: Int): String = when (status) {
        0 -> "generic error"
        1 -> "OK"
        11 -> "invalid command"
        12 -> "invalid parameters"
        13 -> "already registered / OK"
        else -> "unknown"
    }

    /** Data.ControlPoint receipt: [command, reqId lo, reqId hi, status, optional errorPos]. */
    fun parseReceipt(bytes: ByteArray): Receipt? {
        if (bytes.size < 3) return null
        if (bytes.size >= 4) {
            return Receipt(
                command = u8(bytes[0]),
                requestId = u8(bytes[1]) or (u8(bytes[2]) shl 8),
                status = u8(bytes[3]),
                errorPosition = if (bytes.size >= 5) u8(bytes[4]) else null,
            )
        }
        // Tolerate compact 3-byte receipts seen in some paths.
        return Receipt(
            command = u8(bytes[0]),
            requestId = u8(bytes[1]),
            status = u8(bytes[2]),
            errorPosition = null,
        )
    }

    /** Assignment.Control result: [command (1/2/3), reqId lo, reqId hi, status, optional errorPos]. */
    fun parseAssignmentResult(bytes: ByteArray): AssignmentResult? {
        if (bytes.size < 4) return null
        return AssignmentResult(
            command = u8(bytes[0]),
            requestId = u8(bytes[1]) or (u8(bytes[2]) shl 8),
            status = u8(bytes[3]),
            errorPosition = if (bytes.size >= 5) u8(bytes[4]) else null,
        )
    }

    // Assignment builders (Stack A)
    fun buildFunctionAssignment(requestId: Int, function: Int): ByteArray =
        byteArrayOf(
            0x01,
            (requestId and 0xFF).toByte(),
            ((requestId ushr 8) and 0xFF).toByte(),
            (function and 0xFF).toByte(),
            0x02,
        )

    fun buildVolumeAssignment(requestId: Int, volumeUp: Boolean): ByteArray {
        val function = if (volumeUp) 0x05 else 0x06
        val param = if (volumeUp) 0x80 else 0x81
        return byteArrayOf(
            0x01,
            (requestId and 0xFF).toByte(),
            ((requestId ushr 8) and 0xFF).toByte(),
            function.toByte(),
            0x01,
            0x07,
            param.toByte(),
            0x00,
        )
    }

    fun buildColorSlotAssignment(requestId: Int, slot: Int, r: Int, g: Int, b: Int): ByteArray =
        byteArrayOf(
            0x02,
            (requestId and 0xFF).toByte(),
            ((requestId ushr 8) and 0xFF).toByte(),
            (slot and 0xFF).toByte(),
            (r and 0xFF).toByte(),
            (g and 0xFF).toByte(),
            (b and 0xFF).toByte(),
        )

    fun buildEndAssignment(): ByteArray = byteArrayOf(0x03)

    /** Data.ControlPoint phone-screen request: 0A || requestId (little-endian). */
    fun buildPhoneModeRequest(requestId: Int): ByteArray = byteArrayOf(
        0x0A,
        (requestId and 0xFF).toByte(),
        ((requestId ushr 8) and 0xFF).toByte(),
    )

    fun hex(bytes: ByteArray): String = bytes.joinToString(" ") { "%02X".format(it) }

    fun hex(bytes: ByteArray, offset: Int, length: Int): String =
        hex(bytes.copyOfRange(offset, offset + length))

    private fun u8(b: Byte): Int = b.toInt() and 0xFF
}
