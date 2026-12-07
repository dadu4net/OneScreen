package com.onescreen.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ProtocolTest {

    @Test
    fun clientHelloSerializationMatchesSpec() {
        val baos = ByteArrayOutputStream()
        Protocol.writeClientHello(
            DataOutputStream(baos),
            Protocol.ClientHello(screenWidth = 1920, screenHeight = 1080, refreshRate = 60)
        )
        val bytes = baos.toByteArray()
        assertEquals(11, bytes.size)

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        assertEquals('O'.code.toByte(), buf.get())
        assertEquals('S'.code.toByte(), buf.get())
        assertEquals('C'.code.toByte(), buf.get())
        assertEquals('R'.code.toByte(), buf.get())
        assertEquals(Protocol.VERSION, buf.get())
        assertEquals(1920, buf.short.toInt() and 0xFFFF)
        assertEquals(1080, buf.short.toInt() and 0xFFFF)
        assertEquals(60, buf.short.toInt() and 0xFFFF)
    }

    @Test
    fun readStreamConfigParsesValidPacket() {
        val payload = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
            .put(Protocol.MAGIC)
            .put(Protocol.VERSION)
            .put(Protocol.CODEC_H264)
            .putShort(1920)
            .putShort(1080)
            .putShort(60)
            .array()

        val config = Protocol.readStreamConfig(DataInputStream(ByteArrayInputStream(payload)))
        assertEquals(Protocol.CODEC_H264, config.codec)
        assertEquals(1920, config.width)
        assertEquals(1080, config.height)
        assertEquals(60, config.fps)
    }

    @Test
    fun readStreamConfigRejectsInvalidMagic() {
        val bad = byteArrayOf(0, 0, 0, 0, 1, 1, 7, -128, 4, 56, 0, 60)
        assertThrows(IOException::class.java) {
            Protocol.readStreamConfig(DataInputStream(ByteArrayInputStream(bad)))
        }
    }

    @Test
    fun encodeInputEventPacksNineBigEndianBytes() {
        val bytes = Protocol.encodeInputEvent(
            Protocol.InputEvent(Protocol.INPUT_MOUSE_MOVE, 0.5f, 0.25f)
        )
        assertEquals(9, bytes.size)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        assertEquals(Protocol.INPUT_MOUSE_MOVE, buf.get())
        assertEquals(0.5f, buf.float, 0.0001f)
        assertEquals(0.25f, buf.float, 0.0001f)
    }

    @Test
    fun normalizeClampsTouchCoordinates() {
        val (nx1, ny1) = TouchInputHandler.normalize(960f, 540f, 1920, 1080)
        assertEquals(0.5f, nx1, 0.0001f)
        assertEquals(0.5f, ny1, 0.0001f)

        val (nx2, ny2) = TouchInputHandler.normalize(-50f, 2000f, 1920, 1080)
        assertEquals(0f, nx2, 0.0001f)
        assertEquals(1f, ny2, 0.0001f)
    }
}
