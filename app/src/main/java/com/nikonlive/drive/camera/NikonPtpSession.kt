package com.nikonlive.drive.camera

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Direct Android USB Host PTP Session for Nikon DSLR & Z-Series cameras.
 *
 * Bypasses android.mtp.MtpDevice completely so we can speak Nikon's native
 * PTP_OC_NIKON_GetEvent (0x90C7) over Bulk endpoints:
 *  - Keeps the physical Nikon shutter button 100% unlocked & instant.
 *  - Receives ObjectAdded (0x4002) & ObjectAddedInSDRAM (0xC101) immediately after capture.
 *  - Streams large JPEGs directly to disk via GetObject (0x1009) or GetPartialObject (0x101B).
 */
class NikonPtpSession private constructor(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val epOut: UsbEndpoint,
    private val epIn: UsbEndpoint,
    private val epIntr: UsbEndpoint?,
    val deviceInfo: NikonPtpProtocol.PtpDeviceInfo
) {
    private var nextTransactionId = 1
    private val ioBuffer = ByteArray(16384)
    private val intrBuffer = ByteArray(64)
    @Volatile
    private var closed = false

    private data class CommandResult(
        val responseCode: Int,
        val responseParam0: Int?,
        val data: ByteArray?
    )

    @Synchronized
    fun pollEvents(): List<NikonPtpProtocol.PtpEventItem> {
        if (closed) return emptyList()
        val events = ArrayList<NikonPtpProtocol.PtpEventItem>()

        // 1. Official Nikon Vendor GetEvent (0x90C7) — zero shutter lock!
        if (deviceInfo.supportsNikonGetEvent) {
            val res = executeCommand(NikonPtpProtocol.OC_NIKON_GET_EVENT, timeoutMs = 1500)
            if (res.responseCode == NikonPtpProtocol.RC_OK && res.data != null && res.data.isNotEmpty()) {
                events.addAll(NikonPtpProtocol.parseNikonEvents(res.data))
            }
        }

        // 2. Non-blocking short read on USB Interrupt IN for standard PTP Event packets
        val intr = epIntr
        if (intr != null) {
            val n = connection.bulkTransfer(intr, intrBuffer, intrBuffer.size, 25)
            if (n >= 12) {
                NikonPtpProtocol.parseInterruptEventPacket(intrBuffer, n)?.let { ev ->
                    if (events.none { it.eventCode == ev.eventCode && it.param == ev.param }) {
                        events.add(ev)
                    }
                }
            }
        }
        return events
    }

    @Synchronized
    fun getStorageIds(): IntArray {
        if (closed) return IntArray(0)
        val res = executeCommand(NikonPtpProtocol.OC_GET_STORAGE_IDS, timeoutMs = 2500)
        if (res.responseCode != NikonPtpProtocol.RC_OK || res.data == null) return IntArray(0)
        return NikonPtpProtocol.parseUint32Array(res.data)
    }

    @Synchronized
    fun getNumObjects(storageId: Int): Int? {
        if (closed) return null
        val res = executeCommand(
            NikonPtpProtocol.OC_GET_NUM_OBJECTS,
            storageId,
            0,
            0,
            timeoutMs = 2000
        )
        return if (res.responseCode == NikonPtpProtocol.RC_OK) res.responseParam0 else null
    }

    @Synchronized
    fun getObjectHandles(storageId: Int): IntArray {
        if (closed) return IntArray(0)
        val res = executeCommand(
            NikonPtpProtocol.OC_GET_OBJECT_HANDLES,
            storageId,
            0,
            0,
            timeoutMs = 6000
        )
        if (res.responseCode == NikonPtpProtocol.RC_OK && res.data != null) {
            val arr = NikonPtpProtocol.parseUint32Array(res.data)
            if (arr.isNotEmpty()) return arr
        }
        // Fallback: root association 0xFFFFFFFF
        val rootRes = executeCommand(
            NikonPtpProtocol.OC_GET_OBJECT_HANDLES,
            storageId,
            0,
            -1,
            timeoutMs = 5000
        )
        if (rootRes.responseCode != NikonPtpProtocol.RC_OK || rootRes.data == null) return IntArray(0)
        return NikonPtpProtocol.parseUint32Array(rootRes.data)
    }

    @Synchronized
    fun getObjectInfo(handle: Int): NikonPtpProtocol.PtpObjectInfo? {
        if (closed) return null
        val res = executeCommand(NikonPtpProtocol.OC_GET_OBJECT_INFO, handle, timeoutMs = 2500)
        if (res.responseCode != NikonPtpProtocol.RC_OK || res.data == null) return null
        return NikonPtpProtocol.parseObjectInfo(handle, res.data)
    }

    @Synchronized
    fun downloadObjectToFile(handle: Int, expectedSize: Long, destFile: File): Boolean {
        if (closed) return false
        if (streamGetObject(handle, destFile)) {
            return true
        }
        destFile.delete()
        if (deviceInfo.supportsGetPartialObject && expectedSize in 1025L..(50L * 1024L * 1024L)) {
            if (downloadViaPartialObject(handle, expectedSize.toInt(), destFile)) {
                return true
            }
            destFile.delete()
        }
        return false
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        try {
            executeCommand(NikonPtpProtocol.OC_CLOSE_SESSION, timeoutMs = 800)
        } catch (_: Exception) {
        }
        try {
            connection.releaseInterface(usbInterface)
        } catch (_: Exception) {
        }
        try {
            connection.close()
        } catch (_: Exception) {
        }
    }

    private fun streamGetObject(handle: Int, destFile: File): Boolean {
        val txId = nextTransactionId++
        val cmd = NikonPtpProtocol.buildCommandPacket(NikonPtpProtocol.OC_GET_OBJECT, txId, handle)
        val sent = connection.bulkTransfer(epOut, cmd, cmd.size, 3000)
        if (sent != cmd.size) return false

        val firstRead = readBulkSkippingZlp(5000)
        if (firstRead < 12) return false
        val header = NikonPtpProtocol.parseHeader(ioBuffer, firstRead) ?: return false

        if (header.containerType == NikonPtpProtocol.TYPE_RESPONSE) {
            return false
        }
        if (header.containerType != NikonPtpProtocol.TYPE_DATA) {
            return false
        }

        val totalContainerLen = header.containerLength
        val indeterminate = (totalContainerLen == 0xFFFFFFFFL)
        val maxPacket = epIn.maxPacketSize.coerceAtLeast(64)
        var totalRead = firstRead.toLong()
        var writtenBytes = 0L

        FileOutputStream(destFile).use { fos ->
            if (firstRead > 12) {
                fos.write(ioBuffer, 12, firstRead - 12)
                writtenBytes += (firstRead - 12)
            }

            if (indeterminate) {
                var lastChunk = firstRead
                while (lastChunk > 0 && lastChunk % maxPacket == 0) {
                    val n = connection.bulkTransfer(epIn, ioBuffer, ioBuffer.size, 8000)
                    if (n <= 0) break
                    fos.write(ioBuffer, 0, n)
                    writtenBytes += n
                    lastChunk = n
                }
            } else {
                while (totalRead < totalContainerLen) {
                    val n = connection.bulkTransfer(epIn, ioBuffer, ioBuffer.size, 8000)
                    if (n <= 0) return false
                    val toWrite = (totalContainerLen - totalRead).coerceAtMost(n.toLong()).toInt()
                    if (toWrite > 0) {
                        fos.write(ioBuffer, 0, toWrite)
                        writtenBytes += toWrite
                    }
                    totalRead += n
                }
            }
            fos.flush()
        }

        // Read trailing Response Block (skipping optional ZLP if exact multiple of maxPacketSize)
        val respRead = readBulkSkippingZlp(4000)
        if (respRead < 12) return false
        val respHeader = NikonPtpProtocol.parseHeader(ioBuffer, respRead) ?: return false
        return respHeader.containerType == NikonPtpProtocol.TYPE_RESPONSE &&
            respHeader.code == NikonPtpProtocol.RC_OK &&
            writtenBytes > 1024L
    }

    private fun downloadViaPartialObject(handle: Int, totalSize: Int, destFile: File): Boolean {
        val chunkSize = 256 * 1024
        var offset = 0
        FileOutputStream(destFile).use { fos ->
            while (offset < totalSize) {
                val reqLen = (totalSize - offset).coerceAtMost(chunkSize)
                val res = executeCommand(
                    NikonPtpProtocol.OC_GET_PARTIAL_OBJECT,
                    handle,
                    offset,
                    reqLen,
                    timeoutMs = 8000
                )
                if (res.responseCode != NikonPtpProtocol.RC_OK || res.data == null || res.data.isEmpty()) {
                    return false
                }
                fos.write(res.data)
                offset += res.data.size
            }
            fos.flush()
        }
        return destFile.exists() && destFile.length() > 1024L
    }

    private fun executeCommand(
        opCode: Int,
        vararg params: Int,
        timeoutMs: Int = 3000,
        txIdOverride: Int? = null
    ): CommandResult {
        val txId = txIdOverride ?: nextTransactionId++
        val cmd = NikonPtpProtocol.buildCommandPacket(opCode, txId, *params)
        val sent = connection.bulkTransfer(epOut, cmd, cmd.size, timeoutMs)
        if (sent != cmd.size) {
            return CommandResult(0, null, null)
        }

        val firstRead = readBulkSkippingZlp(timeoutMs)
        if (firstRead < 12) return CommandResult(0, null, null)
        val header = NikonPtpProtocol.parseHeader(ioBuffer, firstRead) ?: return CommandResult(0, null, null)

        if (header.containerType == NikonPtpProtocol.TYPE_RESPONSE) {
            return CommandResult(
                responseCode = header.code,
                responseParam0 = NikonPtpProtocol.parseResponseParam0(ioBuffer, firstRead),
                data = null
            )
        }

        if (header.containerType != NikonPtpProtocol.TYPE_DATA) {
            return CommandResult(0, null, null)
        }

        val totalContainerLen = header.containerLength
        val indeterminate = (totalContainerLen == 0xFFFFFFFFL)
        val maxPacket = epIn.maxPacketSize.coerceAtLeast(64)
        val baos = ByteArrayOutputStream(
            if (!indeterminate && totalContainerLen in 12L..1048576L) (totalContainerLen - 12).toInt() else 4096
        )
        if (firstRead > 12) {
            baos.write(ioBuffer, 12, firstRead - 12)
        }

        var totalRead = firstRead.toLong()
        if (indeterminate) {
            var lastChunk = firstRead
            while (lastChunk > 0 && lastChunk % maxPacket == 0) {
                val n = connection.bulkTransfer(epIn, ioBuffer, ioBuffer.size, timeoutMs)
                if (n <= 0) break
                baos.write(ioBuffer, 0, n)
                lastChunk = n
            }
        } else {
            while (totalRead < totalContainerLen) {
                val n = connection.bulkTransfer(epIn, ioBuffer, ioBuffer.size, timeoutMs)
                if (n <= 0) return CommandResult(0, null, null)
                val toWrite = (totalContainerLen - totalRead).coerceAtMost(n.toLong()).toInt()
                if (toWrite > 0) {
                    baos.write(ioBuffer, 0, toWrite)
                }
                totalRead += n
            }
        }

        // Read trailing Response Block
        val respRead = readBulkSkippingZlp(timeoutMs)
        if (respRead < 12) return CommandResult(0, null, null)
        val respHeader = NikonPtpProtocol.parseHeader(ioBuffer, respRead) ?: return CommandResult(0, null, null)
        return CommandResult(
            responseCode = respHeader.code,
            responseParam0 = NikonPtpProtocol.parseResponseParam0(ioBuffer, respRead),
            data = baos.toByteArray()
        )
    }

    private fun readBulkSkippingZlp(timeoutMs: Int): Int {
        var n = connection.bulkTransfer(epIn, ioBuffer, ioBuffer.size, timeoutMs)
        if (n == 0) {
            n = connection.bulkTransfer(epIn, ioBuffer, ioBuffer.size, timeoutMs)
        }
        return n
    }

    companion object {
        fun open(device: UsbDevice, connection: UsbDeviceConnection): NikonPtpSession? {
            var chosenInterface: UsbInterface? = null
            var epOut: UsbEndpoint? = null
            var epIn: UsbEndpoint? = null
            var epIntr: UsbEndpoint? = null

            // Prefer USB_CLASS_STILL_IMAGE (6), fallback to any interface with Bulk IN + Bulk OUT
            val candidates = (0 until device.interfaceCount).map { device.getInterface(it) }
                .sortedByDescending { it.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }

            for (intf in candidates) {
                var outCandidate: UsbEndpoint? = null
                var inCandidate: UsbEndpoint? = null
                var intrCandidate: UsbEndpoint? = null
                for (i in 0 until intf.endpointCount) {
                    val ep = intf.getEndpoint(i)
                    when {
                        ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT ->
                            outCandidate = ep
                        ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_IN ->
                            inCandidate = ep
                        ep.type == UsbConstants.USB_ENDPOINT_XFER_INT && ep.direction == UsbConstants.USB_DIR_IN ->
                            intrCandidate = ep
                    }
                }
                if (outCandidate != null && inCandidate != null) {
                    chosenInterface = intf
                    epOut = outCandidate
                    epIn = inCandidate
                    epIntr = intrCandidate
                    break
                }
            }

            if (chosenInterface == null || epOut == null || epIn == null) {
                return null
            }

            if (!connection.claimInterface(chosenInterface, true)) {
                return null
            }

            val temp = NikonPtpSession(
                connection = connection,
                usbInterface = chosenInterface,
                epOut = epOut,
                epIn = epIn,
                epIntr = epIntr,
                deviceInfo = NikonPtpProtocol.PtpDeviceInfo("", "", "", emptySet())
            )

            // Open PTP Session (handle SessionAlreadyOpen cleanly)
            var openRes = temp.executeCommand(NikonPtpProtocol.OC_OPEN_SESSION, 1, timeoutMs = 2500, txIdOverride = 0)
            if (openRes.responseCode == NikonPtpProtocol.RC_SESSION_ALREADY_OPEN) {
                temp.executeCommand(NikonPtpProtocol.OC_CLOSE_SESSION, timeoutMs = 1500)
                openRes = temp.executeCommand(NikonPtpProtocol.OC_OPEN_SESSION, 1, timeoutMs = 2500, txIdOverride = 0)
            }
            if (openRes.responseCode != NikonPtpProtocol.RC_OK &&
                openRes.responseCode != NikonPtpProtocol.RC_SESSION_ALREADY_OPEN
            ) {
                temp.close()
                return null
            }

            // Read DeviceInfo (model, serial, supported opcodes including 0x90C7)
            val infoRes = temp.executeCommand(NikonPtpProtocol.OC_GET_DEVICE_INFO, timeoutMs = 2500)
            val devInfo = if (infoRes.responseCode == NikonPtpProtocol.RC_OK && infoRes.data != null) {
                NikonPtpProtocol.parseDeviceInfo(infoRes.data)
            } else {
                NikonPtpProtocol.PtpDeviceInfo("", "", "", setOf(NikonPtpProtocol.OC_NIKON_GET_EVENT))
            }

            return NikonPtpSession(
                connection = connection,
                usbInterface = chosenInterface,
                epOut = epOut,
                epIn = epIn,
                epIntr = epIntr,
                deviceInfo = devInfo
            ).also {
                it.nextTransactionId = temp.nextTransactionId
            }
        }
    }
}
