package com.onescreen.display

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.onescreen.display.databinding.ActivityMainBinding
import java.util.Locale

class MainActivity : AppCompatActivity(), SurfaceHolder.Callback, UsbStreamServer.Listener {

    companion object {
        private const val PREFS_NAME = "onescreen_prefs"
        private const val KEY_PORT = "usb_port"
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var videoDecoder: VideoDecoder
    private lateinit var touchHandler: TouchInputHandler
    private var streamServer: UsbStreamServer? = null

    private var surfaceReady = false
    private var pendingConfig: Protocol.StreamConfig? = null
    private var activeConfig: Protocol.StreamConfig? = null
    private var showStats = false
    private var isPortrait = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyImmersiveMode()

        videoDecoder = VideoDecoder { fps, bitrateMbps, w, h ->
            runOnUiThread {
                val stats = String.format(
                    Locale.US,
                    "%dx%d  •  %d FPS  •  %.1f Mbps",
                    w, h, fps, bitrateMbps
                )
                binding.statsText.text = stats
                binding.hudStatusText.text = stats
            }
        }

        touchHandler = TouchInputHandler(
            onInputEvent = { event -> streamServer?.sendInput(event) },
            onThreeFingerTap = { runOnUiThread { toggleHudMenu() } }
        )

        binding.videoSurface.holder.addCallback(this)
        binding.videoSurface.setOnTouchListener { view, motionEvent ->
            touchHandler.onTouch(motionEvent, view.width, view.height)
        }

        setupButtons()
        startServer()
    }

    private fun setupButtons() {
        binding.btnStandbySettings.setOnClickListener { showPortSettingsDialog() }
        binding.btnStandbyRotate.setOnClickListener { toggleOrientation() }

        binding.btnToggleTouch.setOnClickListener {
            touchHandler.enabled = !touchHandler.enabled
            binding.btnToggleTouch.setText(
                if (touchHandler.enabled) R.string.btn_touch_on else R.string.btn_touch_off
            )
        }

        binding.btnToggleStats.setOnClickListener {
            showStats = !showStats
            binding.statsText.visibility = if (showStats && activeConfig != null) View.VISIBLE else View.GONE
            binding.btnToggleStats.setText(
                if (showStats) R.string.btn_stats_on else R.string.btn_stats_off
            )
        }

        binding.btnHudRotate.setOnClickListener {
            toggleOrientation()
            binding.hudOverlay.visibility = View.GONE
        }

        binding.btnDisconnect.setOnClickListener {
            binding.hudOverlay.visibility = View.GONE
            streamServer?.disconnectClient()
        }

        binding.btnCloseHud.setOnClickListener {
            binding.hudOverlay.visibility = View.GONE
            applyImmersiveMode()
        }

        binding.hudOverlay.setOnClickListener {
            binding.hudOverlay.visibility = View.GONE
            applyImmersiveMode()
        }
    }

    private fun startServer() {
        streamServer?.stop()
        val port = getSavedPort()
        streamServer = UsbStreamServer(
            port = port,
            helloProvider = { buildClientHello() },
            listener = this
        ).also { it.start() }
    }

    private fun buildClientHello(): Protocol.ClientHello {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        @Suppress("DEPRECATION")
        val refreshRate = windowManager.defaultDisplay.refreshRate.toInt().coerceAtLeast(30)
        // Report landscape dimensions by default if currently in landscape, else current orientation
        return Protocol.ClientHello(
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
            refreshRate = refreshRate
        )
    }

    private fun getSavedPort(): Int {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_PORT, Protocol.DEFAULT_PORT)
    }

    private fun savePort(port: Int) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PORT, port)
            .apply()
    }

    private fun showPortSettingsDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(getSavedPort().toString())
            setPadding(48, 32, 48, 32)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_settings_title)
            .setMessage(R.string.label_port)
            .setView(input)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                val parsed = input.text.toString().toIntOrNull()
                if (parsed != null && parsed in 1024..65535) {
                    savePort(parsed)
                    startServer()
                }
                applyImmersiveMode()
            }
            .setNegativeButton(R.string.btn_cancel) { _, _ -> applyImmersiveMode() }
            .show()
    }

    private fun toggleOrientation() {
        isPortrait = !isPortrait
        requestedOrientation = if (isPortrait) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun toggleHudMenu() {
        binding.hudOverlay.visibility =
            if (binding.hudOverlay.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        if (binding.hudOverlay.visibility == View.GONE) {
            applyImmersiveMode()
        }
    }

    private fun updateSurfaceAspectRatio(videoWidth: Int, videoHeight: Int) {
        val containerW = binding.rootContainer.width
        val containerH = binding.rootContainer.height
        if (containerW <= 0 || containerH <= 0 || videoWidth <= 0 || videoHeight <= 0) return

        val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
        val screenAspect = containerW.toFloat() / containerH.toFloat()

        val targetW: Int
        val targetH: Int
        if (videoAspect > screenAspect) {
            targetW = containerW
            targetH = (containerW / videoAspect).toInt()
        } else {
            targetH = containerH
            targetW = (containerH * videoAspect).toInt()
        }

        val params = FrameLayout.LayoutParams(targetW, targetH, Gravity.CENTER)
        binding.videoSurface.layoutParams = params
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        val config = pendingConfig ?: activeConfig
        if (config != null) {
            videoDecoder.start(holder.surface, config.width, config.height)
            pendingConfig = null
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        // Surface resized; MediaCodec scales automatically to the Surface bounds
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        videoDecoder.stop()
    }

    // --- UsbStreamServer.Listener callbacks (called from background thread) ---

    override fun onListening(port: Int) {
        runOnUiThread {
            binding.statusText.text = getString(R.string.status_listening, port)
        }
    }

    override fun onConnected(config: Protocol.StreamConfig) {
        activeConfig = config
        runOnUiThread {
            binding.standbyOverlay.visibility = View.GONE
            binding.statsText.visibility = if (showStats) View.VISIBLE else View.GONE
            binding.hudStatusText.text = getString(
                R.string.status_connected, config.width, config.height, config.fps
            )
            updateSurfaceAspectRatio(config.width, config.height)

            if (surfaceReady) {
                videoDecoder.start(binding.videoSurface.holder.surface, config.width, config.height)
            } else {
                pendingConfig = config
            }
            applyImmersiveMode()
        }
    }

    override fun onVideoFrame(data: ByteArray, length: Int, ptsUs: Long, flags: Int) {
        videoDecoder.feedFrame(data, length, ptsUs, flags)
    }

    override fun onDisconnected(reason: String?) {
        activeConfig = null
        pendingConfig = null
        videoDecoder.stop()
        runOnUiThread {
            binding.hudOverlay.visibility = View.GONE
            binding.statsText.visibility = View.GONE
            binding.standbyOverlay.visibility = View.VISIBLE
            binding.statusText.text = getString(R.string.status_disconnected)
            applyImmersiveMode()
        }
    }

    override fun onError(message: String) {
        runOnUiThread {
            binding.standbyOverlay.visibility = View.VISIBLE
            binding.statusText.text = getString(R.string.status_error, message)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    private fun applyImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        streamServer?.stop()
        videoDecoder.stop()
    }
}
