package com.nikonlive.drive.camera

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure PIMA 15740 (PTP) + Nikon Vendor Extensions binary protocol codec.
 * 100% Android-independent so every packet builder & parser can be unit-tested in JUnit 4.
 */
object NikonPtpProtocol {

    // PTP USB Container Types
    const val TYPE_COMMAND = 1
    const val TYPE_DATA = 2
    const val TYPE_RESPONSE = 3
    const val TYPE_EVENT = 4

    // Standard PTP Operation Codes
    const val OC_GET_DEVICE_INFO = 0x1001
    const val OC_OPEN_SESSION = 0x1002
    const val OC_CLOSE_SESSION = 0x1003
    const val OC_GET_STORAGE_IDS = 0x1004
    const val OC_GET_NUM_OBJECTS = 0x1006
    const val OC_GET_OBJECT_HANDLES = 0x1007
    const val OC_GET_OBJECT_INFO = 0x1008
    const val OC_GET_OBJECT = 0x1009
    const val OC_GET_PARTIAL_OBJECT = 0x101B

    // Nikon Vendor PTP Operation Codes (official Nikon tethering heartbeat)
    const val OC_NIKON_GET_EVENT = 0x90C7
    const val OC_NIKON_DEVICE_READY = 0x90C8

    // PTP Response Codes
    const val RC_OK = 0x2001
    const val RC_SESSION_NOT_OPEN = 0x2003
    const val RC_DEVICE_BUSY = 0x2019
    const val RC_SESSION_ALREADY_OPEN = 0x201E

    // PTP Event Codes
    const val EC_OBJECT_ADDED = 0x4002
    const val EC_STORE_ADDED = 0x4004
    const val EC_STORAGE_INFO_CHANGED = 0x400C
    const val EC_NIKON_OBJECT_ADDED_SDRAM = 0xC101

    // PTP Object Formats
    const val FORMAT_ASSOCIATION = 0x3001
    const val FORMAT_EXIF_JPEG = 0x3801

    data class PtpHeader(
        val containerLength: Long,
        val containerType: Int,
        val code: Int,
        val transactionId: Int
    )

    data class PtpDeviceInfo(
        val manufacturer: String,
        val model: String,
        val serialNumber: String,
        val operationsSupported: Set<Int>
    ) {
        val supportsNikonGetEvent: Boolean
            get() = OC_NIKON_GET_EVENT in operationsSupported

        val supportsGetPartialObject: Boolean
            get() = OC_GET_PARTIAL_OBJECT in operationsSupported
    }

    data class PtpEventItem(
        val eventCode: Int,
        val param: Int
    )

    data class PtpObjectInfo(
        val handle: Int,
        val format: Int,
        val compressedSize: Long,
        val filename: String
    )

    fun buildCommandPacket(opCode: Int, transactionId: Int, vararg params: Int): ByteArray {
        val totalLen = 12 + (params.size * 4)
        val bb = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(totalLen)
        bb.putShort(TYPE_COMMAND.toShort())
        bb.putShort(opCode.toShort())
        bb.putInt(transactionId)
        for (p in params) {
            bb.putInt(p)
        }
        return bb.array()
    }

    fun parseHeader(buf: ByteArray, length: Int): PtpHeader? {
        if (length < 12 || buf.size < 12) return null
        val bb = ByteBuffer.wrap(buf, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
        val containerLen = bb.int.toLong() and 0xFFFFFFFFL
        val type = bb.short.toInt() and 0xFFFF
        val code = bb.short.toInt() and 0xFFFF
        val txId = bb.int
        return PtpHeader(containerLen, type, code, txId)
    }

    fun parseResponseParam0(buf: ByteArray, length: Int): Int? {
        if (length < 16 || buf.size < 16) return null
        return ByteBuffer.wrap(buf, 12, 4).order(ByteOrder.LITTLE_ENDIAN).int
    }

    fun parseInterruptEventPacket(buf: ByteArray, length: Int): PtpEventItem? {
        val header = parseHeader(buf, length) ?: return null
        if (header.containerType != TYPE_EVENT) return null
        val param = if (length >= 16) {
            ByteBuffer.wrap(buf, 12, 4).order(ByteOrder.LITTLE_ENDIAN).int
        } else {
            0
        }
        return PtpEventItem(header.code, param)
    }

    fun parseUint32Array(payload: ByteArray): IntArray {
        if (payload.size < 4) return IntArray(0)
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.int
        if (count <= 0) return IntArray(0)
        val maxPossible = (payload.size - 4) / 4
        val safeCount = count.coerceAtMost(maxPossible)
        val out = IntArray(safeCount)
        for (i in 0 until safeCount) {
            out[i] = bb.int
        }
        return out
    }

    /**
     * Parses payload returned by Nikon vendor opcode 0x90C7 (PTP_OC_NIKON_GetEvent):
     * uint16 count + count * (uint16 eventCode, uint32 param)
     */
    fun parseNikonEvents(payload: ByteArray): List<PtpEventItem> {
        if (payload.size < 2) return emptyList()
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.short.toInt() and 0xFFFF
        if (count == 0) return emptyList()
        val maxPossible = (payload.size - 2) / 6
        val safeCount = count.coerceAtMost(maxPossible)
        val result = ArrayList<PtpEventItem>(safeCount)
        for (i in 0 until safeCount) {
            val code = bb.short.toInt() and 0xFFFF
            val param = bb.int
            result.add(PtpEventItem(code, param))
        }
        return result
    }

    /**
     * Parses PIMA 15740 ObjectInfo dataset (opcode 0x1008):
     * - offset 4..5: ObjectFormat (uint16)
     * - offset 8..11: ObjectCompressedSize (uint32)
     * - offset 52..: Filename (PTP string: 1-byte char count + UTF-16LE chars)
     */
    fun parseObjectInfo(handle: Int, payload: ByteArray): PtpObjectInfo? {
        if (payload.size < 53) return null
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val format = bb.getShort(4).toInt() and 0xFFFF
        val compressedSize = bb.getInt(8).toLong() and 0xFFFFFFFFL
        val (filename, _) = readPtpString(payload, 52)
        return PtpObjectInfo(
            handle = handle,
            format = format,
            compressedSize = compressedSize,
            filename = filename
        )
    }

    /**
     * Parses PIMA 15740 DeviceInfo dataset (opcode 0x1001).
     */
    fun parseDeviceInfo(payload: ByteArray): PtpDeviceInfo {
        if (payload.size < 16) {
            return PtpDeviceInfo("", "", "", emptySet())
        }
        try {
            var pos = 8 // StandardVersion(2) + VendorExtID(4) + VendorExtVer(2)
            val (_, nextAfterDesc) = readPtpString(payload, pos)
            pos = nextAfterDesc + 2 // + FunctionalMode(2)

            val (ops, afterOps) = readUint16Array(payload, pos)
            pos = afterOps
            val (_, afterEvents) = readUint16Array(payload, pos)
            pos = afterEvents
            val (_, afterProps) = readUint16Array(payload, pos)
            pos = afterProps
            val (_, afterCapture) = readUint16Array(payload, pos)
            pos = afterCapture
            val (_, afterImage) = readUint16Array(payload, pos)
            pos = afterImage

            val (manufacturer, afterMfg) = readPtpString(payload, pos)
            pos = afterMfg
            val (model, afterModel) = readPtpString(payload, pos)
            pos = afterModel
            val (_, afterVer) = readPtpString(payload, pos)
            pos = afterVer
            val (serial, _) = readPtpString(payload, pos)

            return PtpDeviceInfo(
                manufacturer = manufacturer,
                model = model,
                serialNumber = serial,
                operationsSupported = ops.toSet()
            )
        } catch (_: Exception) {
            return PtpDeviceInfo("", "", "", emptySet())
        }
    }

    fun isJpeg(format: Int, filename: String): Boolean {
        if (format == FORMAT_ASSOCIATION) return false
        if (format == FORMAT_EXIF_JPEG) return true
        return filename.endsWith(".jpg", ignoreCase = true) ||
            filename.endsWith(".jpeg", ignoreCase = true)
    }

    private fun readUint16Array(buf: ByteArray, offset: Int): Pair<IntArray, Int> {
        if (offset + 4 > buf.size) return IntArray(0) to buf.size
        val bb = ByteBuffer.wrap(buf, offset, 4).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.int
        if (count <= 0) return IntArray(0) to (offset + 4)
        val maxPossible = (buf.size - offset - 4) / 2
        val safeCount = count.coerceAtMost(maxPossible)
        val out = IntArray(safeCount)
        val dataBb = ByteBuffer.wrap(buf, offset + 4, safeCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until safeCount) {
            out[i] = dataBb.short.toInt() and 0xFFFF
        }
        return out to (offset + 4 + safeCount * 2)
    }

    private fun readPtpString(buf: ByteArray, offset: Int): Pair<String, Int> {
        if (offset >= buf.size) return "" to buf.size
        val numChars = buf[offset].toInt() and 0xFF
        val byteLen = numChars * 2
        val end = (offset + 1 + byteLen).coerceAtMost(buf.size)
        if (numChars == 0) return "" to (offset + 1)
        val actualChars = (end - (offset + 1)) / 2
        val sb = StringBuilder(actualChars)
        var p = offset + 1
        for (i in 0 until actualChars) {
            val ch = ((buf[p].toInt() and 0xFF) or ((buf[p + 1].toInt() and 0xFF) shl 8)).toChar()
            if (ch != '\u0000') sb.append(ch)
            p += 2
        }
        return sb.toString().trim() to end
    }
}
