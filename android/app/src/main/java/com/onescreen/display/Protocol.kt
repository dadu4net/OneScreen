package com.onescreen.display

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Binary wire protocol shared between OneScreen Android and the Windows/macOS host.
 * All multi-byte integers and floats are big-endian (network byte order).
 */
object Protocol {
    const val DEFAULT_PORT = 27183
    val MAGIC = byteArrayOf('O'.code.toByte(), 'S'.code.toByte(), 'C'.code.toByte(), 'R'.code.toByte())
    const val VERSION: Byte = 1
    const val CODEC_H264: Byte = 1

    // Host -> Android packet types
    const val PKT_VIDEO_FRAME: Byte = 0x01
    const val PKT_HEARTBEAT: Byte = 0x02

    // Video frame flags
    const val FLAG_CODEC_CONFIG: Int = 0x01
    const val FLAG_KEYFRAME: Int = 0x02

    // Android -> Host input packet types
    const val INPUT_MOUSE_MOVE: Byte = 0x10
    const val INPUT_LEFT_DOWN: Byte = 0x11
    const val INPUT_LEFT_UP: Byte = 0x12
    const val INPUT_RIGHT_CLICK: Byte = 0x13
    const val INPUT_SCROLL: Byte = 0x14

    // Maximum sanity limit for a single H.264 access unit (8 MB)
    const val MAX_FRAME_SIZE = 8 * 1024 * 1024

    data class ClientHello(
        val screenWidth: Int,
        val screenHeight: Int,
        val refreshRate: Int
    )

    data class StreamConfig(
        val codec: Byte,
        val width: Int,
        val height: Int,
        val fps: Int
    )

    data class InputEvent(
        val type: Byte,
        val x: Float,
        val y: Float
    )

    @Throws(IOException::class)
    fun writeClientHello(out: DataOutputStream, hello: ClientHello) {
        out.write(MAGIC)
        out.writeByte(VERSION.toInt())
        out.writeShort(hello.screenWidth)
        out.writeShort(hello.screenHeight)
        out.writeShort(hello.refreshRate)
        out.flush()
    }

    @Throws(IOException::class)
    fun readStreamConfig(input: DataInputStream): StreamConfig {
        val magic = ByteArray(4)
        input.readFully(magic)
        if (!magic.contentEquals(MAGIC)) {
            throw IOException("Invalid stream magic header")
        }
        val version = input.readByte()
        if (version != VERSION) {
            throw IOException("Unsupported protocol version: $version")
        }
        val codec = input.readByte()
        val width = input.readUnsignedShort()
        val height = input.readUnsignedShort()
        val fps = input.readUnsignedShort()
        if (width <= 0 || height <= 0 || width > 7680 || height > 4320) {
            throw IOException("Invalid stream resolution: ${width}x${height}")
        }
        return StreamConfig(codec, width, height, fps)
    }

    fun encodeInputEvent(event: InputEvent): ByteArray {
        return ByteBuffer.allocate(9)
            .order(ByteOrder.BIG_ENDIAN)
            .put(event.type)
            .putFloat(event.x)
            .putFloat(event.y)
            .array()
    }
}
