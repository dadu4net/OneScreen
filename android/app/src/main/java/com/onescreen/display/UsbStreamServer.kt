package com.onescreen.display

import android.util.Log
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local TCP server that accepts USB-forwarded connections from the Windows/macOS host
 * via `adb forward tcp:<port> tcp:<port>`.
 */
class UsbStreamServer(
    private val port: Int,
    private val helloProvider: () -> Protocol.ClientHello,
    private val listener: Listener
) {
    interface Listener {
        fun onListening(port: Int)
        fun onConnected(config: Protocol.StreamConfig)
        fun onVideoFrame(data: ByteArray, length: Int, ptsUs: Long, flags: Int)
        fun onDisconnected(reason: String?)
        fun onError(message: String)
    }

    companion object {
        private const val TAG = "OneScreenServer"
        private const val READ_BUFFER_SIZE = 256 * 1024
        private const val MAX_INPUT_QUEUE = 128
    }

    private val running = AtomicBoolean(false)
    private var serverThread: Thread? = null
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var activeClient: Socket? = null

    private val inputQueue = LinkedBlockingQueue<Protocol.InputEvent>(MAX_INPUT_QUEUE)

    fun start() {
        if (!running.compareAndSet(false, true)) return
        serverThread = Thread({ acceptLoop() }, "OneScreen-TcpServer").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun sendInput(event: Protocol.InputEvent) {
        if (activeClient == null) return
        // Drop oldest mouse-move if queue is full so input never lags behind
        if (inputQueue.remainingCapacity() == 0) {
            inputQueue.poll()
        }
        inputQueue.offer(event)
    }

    fun disconnectClient() {
        try {
            activeClient?.close()
        } catch (_: Exception) {
        }
    }

    fun stop() {
        running.set(false)
        disconnectClient()
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverThread?.interrupt()
        serverThread = null
    }

    private fun acceptLoop() {
        try {
            val ss = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
            serverSocket = ss
            listener.onListening(port)
            Log.i(TAG, "Listening on TCP port $port for USB ADB tunnel")

            while (running.get()) {
                val client = try {
                    ss.accept()
                } catch (e: IOException) {
                    if (!running.get()) break
                    Log.w(TAG, "Accept error: ${e.message}")
                    continue
                }

                handleClient(client)
            }
        } catch (e: Exception) {
            if (running.get()) {
                Log.e(TAG, "Server error", e)
                listener.onError(e.message ?: "Unknown server error")
            }
        } finally {
            try {
                serverSocket?.close()
            } catch (_: Exception) {
            }
            serverSocket = null
        }
    }

    private fun handleClient(client: Socket) {
        activeClient = client
        inputQueue.clear()
        var writerThread: Thread? = null
        val clientAlive = AtomicBoolean(true)

        try {
            client.tcpNoDelay = true
            client.receiveBufferSize = 512 * 1024

            val input = DataInputStream(BufferedInputStream(client.getInputStream(), READ_BUFFER_SIZE))
            val output = DataOutputStream(client.getOutputStream())

            // 1. Send OnePlus 3T screen capabilities to host
            Protocol.writeClientHello(output, helloProvider())

            // 2. Receive host stream configuration
            val config = Protocol.readStreamConfig(input)
            Log.i(TAG, "Host connected: ${config.width}x${config.height} @ ${config.fps} FPS")
            listener.onConnected(config)

            // 3. Start async input writer thread (Android -> Host)
            writerThread = Thread({
                try {
                    while (clientAlive.get() && running.get()) {
                        val event = inputQueue.take()
                        output.write(Protocol.encodeInputEvent(event))
                        output.flush()
                    }
                } catch (_: InterruptedException) {
                } catch (e: IOException) {
                    Log.d(TAG, "Input writer closed: ${e.message}")
                }
            }, "OneScreen-InputWriter").apply { start() }

            // 4. Read framed video packets continuously (Host -> Android)
            var frameBuf = ByteArray(256 * 1024)
            while (running.get() && !client.isClosed) {
                val pktType = input.readByte()
                when (pktType) {
                    Protocol.PKT_VIDEO_FRAME -> {
                        val flags = input.readUnsignedByte()
                        val ptsUs = input.readLong()
                        val length = input.readInt()
                        if (length < 0 || length > Protocol.MAX_FRAME_SIZE) {
                            throw IOException("Invalid video frame size: $length")
                        }
                        if (length > frameBuf.size) {
                            frameBuf = ByteArray(length)
                        }
                        input.readFully(frameBuf, 0, length)
                        listener.onVideoFrame(frameBuf, length, ptsUs, flags)
                    }
                    Protocol.PKT_HEARTBEAT -> {
                        // Keep-alive packet, no payload
                    }
                    else -> {
                        throw IOException("Unknown packet type: $pktType")
                    }
                }
            }
        } catch (e: EOFException) {
            Log.i(TAG, "Host closed connection")
            listener.onDisconnected(null)
        } catch (e: Exception) {
            if (running.get()) {
                Log.w(TAG, "Connection ended: ${e.message}")
                listener.onDisconnected(e.message)
            }
        } finally {
            clientAlive.set(false)
            writerThread?.interrupt()
            try {
                client.close()
            } catch (_: Exception) {
            }
            activeClient = null
        }
    }
}
