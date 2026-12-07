package com.onescreen.display

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Hardware-accelerated H.264 decoder tuned for ultra-low latency on Snapdragon 821 (OnePlus 3T)
 * and modern Android devices. Renders decoded frames directly onto a SurfaceView Surface.
 */
class VideoDecoder(
    private val onStats: (fps: Int, bitrateMbps: Float, width: Int, height: Int) -> Unit
) {
    companion object {
        private const val TAG = "OneScreenDecoder"
        private const val MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val INPUT_TIMEOUT_US = 10_000L
        private const val OUTPUT_TIMEOUT_US = 10_000L
    }

    private val lock = Any()
    private var codec: MediaCodec? = null
    private var outputThread: Thread? = null
    private val running = AtomicBoolean(false)

    private var currentWidth = 0
    private var currentHeight = 0

    // Telemetry counters
    private val frameCount = AtomicInteger(0)
    private val byteCount = AtomicLong(0)
    private var lastStatsTimeMs = 0L

    fun start(surface: Surface, width: Int, height: Int) {
        synchronized(lock) {
            stopLocked()
            currentWidth = width
            currentHeight = height
            lastStatsTimeMs = System.currentTimeMillis()
            frameCount.set(0)
            byteCount.set(0)

            val format = MediaFormat.createVideoFormat(MIME_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, width * height)
                // Realtime priority for lowest latency on Qualcomm OMX.qcom.video.decoder.avc
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
            }

            val decoder = MediaCodec.createDecoderByType(MIME_AVC)
            decoder.configure(format, surface, null, 0)
            decoder.start()

            codec = decoder
            running.set(true)

            outputThread = Thread({ drainOutputLoop(decoder) }, "OneScreen-DecoderOut").apply {
                priority = Thread.MAX_PRIORITY
                start()
            }
            Log.i(TAG, "Started H.264 hardware decoder (${width}x${height})")
        }
    }

    fun feedFrame(data: ByteArray, length: Int, ptsUs: Long, flags: Int) {
        val decoder = synchronized(lock) { codec } ?: return
        if (!running.get()) return

        byteCount.addAndGet(length.toLong())

        var codecFlags = 0
        if ((flags and Protocol.FLAG_CODEC_CONFIG) != 0) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_CODEC_CONFIG
        }
        if ((flags and Protocol.FLAG_KEYFRAME) != 0) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }

        try {
            val inputIndex = decoder.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (inputIndex >= 0) {
                val inputBuffer = decoder.getInputBuffer(inputIndex) ?: return
                inputBuffer.clear()
                val copyLen = minOf(length, inputBuffer.remaining())
                inputBuffer.put(data, 0, copyLen)
                decoder.queueInputBuffer(inputIndex, 0, copyLen, ptsUs, codecFlags)
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Decoder input error (likely reconfiguring): ${e.message}")
        }
    }

    private fun drainOutputLoop(decoder: MediaCodec) {
        val bufferInfo = MediaCodec.BufferInfo()
        while (running.get()) {
            try {
                val outIndex = decoder.dequeueOutputBuffer(bufferInfo, OUTPUT_TIMEOUT_US)
                when {
                    outIndex >= 0 -> {
                        // Render immediately (do not wait for presentation timestamp) for minimum latency
                        decoder.releaseOutputBuffer(outIndex, true)
                        frameCount.incrementAndGet()
                        maybeEmitStats()
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = decoder.outputFormat
                        val w = fmt.getInteger(MediaFormat.KEY_WIDTH)
                        val h = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                        currentWidth = w
                        currentHeight = h
                        Log.i(TAG, "Decoder output format changed: ${w}x${h}")
                    }
                }
            } catch (e: IllegalStateException) {
                if (running.get()) {
                    Log.w(TAG, "Decoder output loop interrupted: ${e.message}")
                }
                break
            }
        }
    }

    private fun maybeEmitStats() {
        val now = System.currentTimeMillis()
        val elapsed = now - lastStatsTimeMs
        if (elapsed >= 1000L) {
            val frames = frameCount.getAndSet(0)
            val bytes = byteCount.getAndSet(0)
            lastStatsTimeMs = now
            val fps = ((frames * 1000L) / elapsed).toInt()
            val mbps = (bytes * 8f) / (elapsed * 1000f)
            onStats(fps, mbps, currentWidth, currentHeight)
        }
    }

    fun stop() {
        synchronized(lock) {
            stopLocked()
        }
    }

    private fun stopLocked() {
        running.set(false)
        val thread = outputThread
        outputThread = null
        val decoder = codec
        codec = null

        try {
            thread?.interrupt()
            thread?.join(300)
        } catch (_: InterruptedException) {
        }

        if (decoder != null) {
            try {
                decoder.stop()
            } catch (_: Exception) {
            }
            try {
                decoder.release()
            } catch (_: Exception) {
            }
            Log.i(TAG, "Stopped H.264 decoder")
        }
    }
}
