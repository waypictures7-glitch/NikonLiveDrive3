package com.nikonlive.drive

import com.nikonlive.drive.camera.NikonPtpProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NikonPtpProtocolTest {

    @Test
    fun buildCommandPacket_encodesLittleEndianCorrectly() {
        val pkt = NikonPtpProtocol.buildCommandPacket(
            NikonPtpProtocol.OC_OPEN_SESSION,
            0,
            1
        )
        assertEquals(16, pkt.size)
        val header = NikonPtpProtocol.parseHeader(pkt, pkt.size)
        assertNotNull(header)
        assertEquals(16L, header!!.containerLength)
        assertEquals(NikonPtpProtocol.TYPE_COMMAND, header.containerType)
        assertEquals(NikonPtpProtocol.OC_OPEN_SESSION, header.code)
        assertEquals(0, header.transactionId)
        assertEquals(1, NikonPtpProtocol.parseResponseParam0(pkt, pkt.size))
    }

    @Test
    fun parseNikonEvents_extractsObjectAddedAndSdramHandles() {
        // count=2, [0x4002, 0x29194001], [0xC101, 0x29194002]
        val bb = ByteBuffer.allocate(2 + 12).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(2)
        bb.putShort(NikonPtpProtocol.EC_OBJECT_ADDED.toShort())
        bb.putInt(0x29194001)
        bb.putShort(NikonPtpProtocol.EC_NIKON_OBJECT_ADDED_SDRAM.toShort())
        bb.putInt(0x29194002)

        val events = NikonPtpProtocol.parseNikonEvents(bb.array())
        assertEquals(2, events.size)
        assertEquals(NikonPtpProtocol.EC_OBJECT_ADDED, events[0].eventCode)
        assertEquals(0x29194001, events[0].param)
        assertEquals(NikonPtpProtocol.EC_NIKON_OBJECT_ADDED_SDRAM, events[1].eventCode)
        assertEquals(0x29194002, events[1].param)
    }

    @Test
    fun parseObjectInfo_readsFormatSizeAndUtf16Filename() {
        val name = "DSC_0142.JPG"
        val out = ByteArrayOutputStream()
        val fixed = ByteBuffer.allocate(52).order(ByteOrder.LITTLE_ENDIAN)
        fixed.putInt(0x00010001) // StorageID
        fixed.putShort(NikonPtpProtocol.FORMAT_EXIF_JPEG.toShort()) // offset 4
        fixed.putShort(0) // ProtectionStatus
        fixed.putInt(4_250_000) // ObjectCompressedSize at offset 8
        out.write(fixed.array())

        // PTP String at offset 52: numChars (including NUL) + UTF-16LE chars + NUL
        out.write(name.length + 1)
        for (c in name) {
            out.write(c.code and 0xFF)
            out.write((c.code ushr 8) and 0xFF)
        }
        out.write(0)
        out.write(0)

        val info = NikonPtpProtocol.parseObjectInfo(0x1234, out.toByteArray())
        assertNotNull(info)
        assertEquals(0x1234, info!!.handle)
        assertEquals(NikonPtpProtocol.FORMAT_EXIF_JPEG, info.format)
        assertEquals(4_250_000L, info.compressedSize)
        assertEquals("DSC_0142.JPG", info.filename)
        assertTrue(NikonPtpProtocol.isJpeg(info.format, info.filename))
        assertFalse(NikonPtpProtocol.isJpeg(NikonPtpProtocol.FORMAT_ASSOCIATION, "100NIKON"))
    }

    @Test
    fun parseUint32Array_readsHandlesCleanly() {
        val bb = ByteBuffer.allocate(4 + 12).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(3)
        bb.putInt(100)
        bb.putInt(101)
        bb.putInt(102)

        val arr = NikonPtpProtocol.parseUint32Array(bb.array())
        assertEquals(3, arr.size)
        assertEquals(100, arr[0])
        assertEquals(102, arr[2])
    }
}
