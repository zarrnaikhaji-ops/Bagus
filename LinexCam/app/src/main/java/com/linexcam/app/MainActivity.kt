package com.linexcam.app

import android.Manifest
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Build
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Range
import java.io.File
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.GestureDetector
import android.view.animation.DecelerateInterpolator
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.DynamicRange
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var captureButton: TextView
    private lateinit var statusText: TextView
    private lateinit var filterScroll: HorizontalScrollView
    private lateinit var videoControlRow: LinearLayout
    private lateinit var steadyToggle: TextView
    private lateinit var qualityToggle: TextView
    private lateinit var cameraExecutor: ExecutorService
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var pendingAudioVideoStart = false
    private var camera: Camera? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var isFrontCamera = false
    private var isSteadyEnabled = true
    private var stabilizationActive = false
    private var previewStabilizationActive = false
    private var flashSetting = ImageCapture.FLASH_MODE_OFF
    private var currentZoomAnimator: ValueAnimator? = null
    private var currentZoomRatio = 1f
    private var scaleGestureDetector: ScaleGestureDetector? = null
    private var gestureDetector: GestureDetector? = null
    private val zoomButtons = linkedMapOf<Float, TextView>()
    private val modeButtons = linkedMapOf<String, TextView>()
    private val filterButtons = linkedMapOf<String, TextView>()
    private var isVideoMode = false
    private var isLiveMode = false
    private var isCinematicMode = false
    private var videoPreset = "1080p 30"
    private var videoProcessing = false
    private var activeVideoCinematic = false
    private var activeVideoSteady = false
    private var activeVideoNativeEis = false

    private val sensorManager by lazy { getSystemService(SENSOR_SERVICE) as SensorManager }
    private val gyroSensor by lazy { sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) }
    private val gyroSamples = Collections.synchronizedList(mutableListOf<GyroSample>())
    private var gyroCaptureEnabled = false
    private var gyroRecordStartNs = 0L
    private var videoRecordStartNs = 0L
    private val gyroListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!gyroCaptureEnabled || event.sensor.type != Sensor.TYPE_GYROSCOPE) return
            if (gyroSamples.size < 180_000) {
                gyroSamples.add(GyroSample(event.timestamp, event.values[0], event.values[1], event.values[2]))
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    private var currentFilter = "iPhone"
    private var lastSavedUri: Uri? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var liveBufferRecording: Recording? = null
    private var liveBufferFile: File? = null
    private var liveBufferStartElapsedMs = 0L
    private var liveBufferReady = false
    private var liveCaptureInProgress = false
    private var liveCaptureShutterElapsedMs = 0L
    private var liveCaptureBaseName = ""
    private var liveCaptureFilter = "iPhone"
    private var liveStillFile: File? = null
    private var liveStillProcessed = false
    private var liveStillUri: Uri? = null
    private var liveVideoFinalized = false
    private var liveVideoFailed = false
    private var liveWarmupRunnable: Runnable? = null
    private var liveStopRunnable: Runnable? = null
    private var liveMaxDurationRunnable: Runnable? = null

    companion object {
        private const val REQUEST_PERMISSIONS = 41
        private const val REQUEST_AUDIO_PERMISSION = 42
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        enterImmersiveMode()
        buildInterface()
        if (hasPermissions()) startCamera() else {
            ActivityCompat.requestPermissions(
                this,
                requiredPermissions(),
                REQUEST_PERMISSIONS
            )
        }
    }

    private fun requiredPermissions(): Array<String> {
        val permissions = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) permissions.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        return permissions.toTypedArray()
    }

    private fun hasPermissions(): Boolean {
        return requiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun glass(color: Int = 0x55303848): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(26).toFloat()
            setStroke(dp(1), 0x55FFFFFF)
        }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun showSystemBarsTemporarily() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.show(WindowInsetsCompat.Type.systemBars())
        mainHandler.removeCallbacks(hideBarsRunnable)
        mainHandler.postDelayed(hideBarsRunnable, 2600L)
    }

    private val hideBarsRunnable = Runnable { hideSystemBars() }

    private fun label(text: String, size: Float = 14f): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

    private fun buildInterface() {
        zoomButtons.clear()
        modeButtons.clear()
        filterButtons.clear()

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))

        val topPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(12), dp(12))
            background = glass(0x6620242D)
        }
        val brandColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandTitle = label("LINEX CAM", 19f).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTypeface(null, android.graphics.Typeface.BOLD)
            letterSpacing = 0.04f
        }
        val brandSubtitle = label("CAMERA", 9f).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            alpha = 0.62f
            letterSpacing = 0.18f
        }
        brandColumn.addView(brandTitle)
        brandColumn.addView(brandSubtitle)
        topPanel.addView(brandColumn, LinearLayout.LayoutParams(0, -2, 1f))

        val settings = label("SETTINGS", 10f).apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = glass(0x66444C5B)
            setOnClickListener { showSettings() }
        }
        topPanel.addView(settings)
        val topParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            leftMargin = dp(14)
            rightMargin = dp(14)
            topMargin = dp(14)
        }
        root.addView(topPanel, topParams)

        statusText = label("CAMERA STARTING", 10f).apply {
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = glass(0x5520242D)
            alpha = 0.82f
        }
        val statusParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(94)
        }
        root.addView(statusText, statusParams)

        val zoomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = glass(0x44000000)
        }
        val presets = listOf(0.5f, 1f, 1.5f, 2f, 5f)
        presets.forEach { preset ->
            val text = when (preset) {
                0.5f -> "0.5x"
                1f -> "1x"
                else -> "${preset.toString().removeSuffix(".0")}x"
            }
            val button = label(text, 14f).apply {
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { animateZoomTo(preset) }
            }
            zoomButtons[preset] = button
            zoomRow.addView(button)
        }
        root.addView(zoomRow, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL).apply {
            topMargin = dp(104)
        })

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = glass(0xAA080A0F.toInt())
        }

        filterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(2), 0, dp(2), 0)
        }
        val filters = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        listOf("iPhone", "Natural", "Clear", "Cinematic", "Vintage", "Warm", "Cool", "Soft").forEach { filter ->
            val item = label(filter.uppercase(Locale.US), 9f).apply {
                setPadding(dp(12), dp(9), dp(12), dp(9))
                setOnClickListener {
                    currentFilter = filter
                    updateFilterSelection()
                    statusText.text = "LINEX TONE  •  ${filter.uppercase(Locale.US)}"
                }
            }
            filterButtons[filter] = item
            filters.addView(item, LinearLayout.LayoutParams(-2, -2).apply {
                rightMargin = dp(6)
            })
        }
        filterScroll.addView(filters)
        bottom.addView(filterScroll, LinearLayout.LayoutParams(-1, dp(38)))

        videoControlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(4), 0, dp(2))
        }
        steadyToggle = label("STEADY ON", 10f).apply {
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = glass(0x55303848)
            setOnClickListener { toggleSteadyFromCameraBar() }
        }
        qualityToggle = label(videoPreset.uppercase(Locale.US), 10f).apply {
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = glass(0x55303848)
            setOnClickListener { selectVideoPreset() }
        }
        videoControlRow.addView(steadyToggle, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        videoControlRow.addView(qualityToggle, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(6) })
        bottom.addView(videoControlRow, LinearLayout.LayoutParams(-1, -2))

        val shutterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, dp(12))
        }
        val gallery = label("▣", 22f).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x442A2A2A)
                setStroke(dp(1), 0x33FFFFFF)
            }
            setOnClickListener { openGallery() }
        }
        shutterRow.addView(gallery, LinearLayout.LayoutParams(dp(54), dp(54), 1f).apply { gravity = Gravity.CENTER })

        captureButton = label("", 24f).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFF8F8F8.toInt())
                setStroke(dp(7), 0xFF34363B.toInt())
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                when {
                    isVideoMode -> toggleRecording()
                    isLiveMode -> takeLivePhoto()
                    else -> takePhoto()
                }
            }
        }
        shutterRow.addView(captureButton, LinearLayout.LayoutParams(dp(82), dp(82), 1f).apply { gravity = Gravity.CENTER })

        val switchCamera = label("↻", 27f).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x442A2A2A)
                setStroke(dp(1), 0x33FFFFFF)
            }
            setOnClickListener { switchCamera() }
        }
        shutterRow.addView(switchCamera, LinearLayout.LayoutParams(dp(54), dp(54), 1f).apply { gravity = Gravity.CENTER })
        bottom.addView(shutterRow, LinearLayout.LayoutParams(-1, -2))

        val modeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = glass(0xFF17191E.toInt())
        }
        listOf("VIDEO", "PHOTO", "LIVE", "CINEMATIC").forEach { mode ->
            val visibleLabel = if (mode == "CINEMATIC") "CINEMA" else mode
            val button = label(visibleLabel, if (mode == "CINEMATIC") 9f else 10f).apply {
                setPadding(dp(8), dp(12), dp(8), dp(12))
                setOnClickListener { setCaptureMode(mode) }
            }
            modeButtons[mode] = button
            modeBar.addView(button, LinearLayout.LayoutParams(0, -2, 1f))
        }
        bottom.addView(modeBar, LinearLayout.LayoutParams(-1, -2))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            leftMargin = dp(12)
            rightMargin = dp(12)
            bottomMargin = dp(12)
        })

        // A narrow top-edge gesture reveals the system bars; they hide again after a short pause.
        val topGesture = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            var startY = 0f
            var revealed = false
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startY = event.rawY
                        revealed = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!revealed && event.rawY - startY > dp(28)) {
                            revealed = true
                            showSystemBarsTemporarily()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                    else -> true
                }
            }
        }
        root.addView(topGesture, FrameLayout.LayoutParams(-1, dp(20), Gravity.TOP))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            topParams.topMargin = dp(14) + cutout.top
            statusParams.topMargin = dp(94) + cutout.top
            (bottom.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                params.bottomMargin = dp(12) + cutout.bottom
                bottom.layoutParams = params
            }
            root.requestLayout()
            insets
        }

        scaleGestureDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val state = camera?.cameraInfo?.zoomState?.value ?: return false
                val ratio = (state.zoomRatio * detector.scaleFactor).coerceIn(state.minZoomRatio, state.maxZoomRatio)
                currentZoomRatio = ratio
                camera?.cameraControl?.setZoomRatio(ratio)
                updateZoomSelection(ratio)
                return true
            }
        })
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(event: MotionEvent): Boolean {
                focusAt(event.x, event.y)
                return true
            }
        })
        previewView.setOnTouchListener { _, event ->
            val scaled = scaleGestureDetector?.onTouchEvent(event) ?: false
            val tapped = gestureDetector?.onTouchEvent(event) ?: false
            scaled || tapped
        }

        setContentView(root)
        updateModeSelection()
        updateFilterSelection()
    }

    private fun updateFilterSelection() {
        filterButtons.forEach { (filter, view) ->
            val selected = filter == currentFilter
            view.setTextColor(if (selected) 0xFFE8D64A.toInt() else Color.WHITE)
            view.background = if (selected) glass(0x553F3A17) else null
            view.alpha = if (selected) 1f else 0.66f
        }
    }

    private fun updateModeSelection() {
        val selectedMode = when {
            isLiveMode -> "LIVE"
            isCinematicMode -> "CINEMATIC"
            isVideoMode -> "VIDEO"
            else -> "PHOTO"
        }
        modeButtons.forEach { (mode, view) ->
            val selected = mode == selectedMode
            view.setTextColor(if (selected) 0xFFE8D64A.toInt() else Color.WHITE)
            view.background = if (selected) glass(0xFF303138.toInt()) else null
            view.alpha = if (selected) 1f else 0.65f
        }
        filterScroll.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        videoControlRow.visibility = if (isVideoMode) View.VISIBLE else View.GONE
        updateVideoControlLabels()
    }

    private fun updateVideoControlLabels() {
        if (!::steadyToggle.isInitialized || !::qualityToggle.isInitialized) return
        steadyToggle.text = if (isSteadyEnabled) "STEADY ON" else "STEADY OFF"
        steadyToggle.setTextColor(if (isSteadyEnabled) 0xFFE8D64A.toInt() else Color.WHITE)
        qualityToggle.text = videoPreset.uppercase(Locale.US)
    }

    private fun toggleSteadyFromCameraBar() {
        if (recording != null || videoProcessing || liveBufferRecording != null || liveCaptureInProgress) {
            Toast.makeText(this, "Steady hanya bisa diubah saat kamera tidak merekam", Toast.LENGTH_SHORT).show()
            return
        }
        isSteadyEnabled = !isSteadyEnabled
        updateVideoControlLabels()
        if (cameraProvider != null) bindCameraUseCases()
        statusText.text = if (isSteadyEnabled) "LINEX STEADY  •  ON" else "LINEX STEADY  •  OFF"
    }

    private fun selectVideoPreset() {
        if (recording != null || videoProcessing || liveBufferRecording != null || liveCaptureInProgress) {
            Toast.makeText(this, "Hentikan rekaman/Live Photo sebelum mengubah kualitas", Toast.LENGTH_SHORT).show()
            return
        }
        val presets = arrayOf("Auto (highest supported)", "1080p 30", "1080p 60", "4K 30", "4K 60")
        val selected = when (videoPreset) {
            "AUTO" -> 0
            "1080p 30" -> 1
            "1080p 60" -> 2
            "4K 30" -> 3
            "4K 60" -> 4
            else -> 1
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Video resolution / FPS")
            .setSingleChoiceItems(presets, selected) { dialog, which ->
                videoPreset = when (which) {
                    0 -> "AUTO"
                    1 -> "1080p 30"
                    2 -> "1080p 60"
                    3 -> "4K 30"
                    else -> "4K 60"
                }
                updateVideoControlLabels()
                dialog.dismiss()
                if (cameraProvider != null) bindCameraUseCases()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun requestedVideoQuality(): Quality = when {
        videoPreset.startsWith("4K") -> Quality.UHD
        videoPreset == "AUTO" -> Quality.UHD
        else -> Quality.FHD
    }

    private fun requestedVideoFps(): Int = if (videoPreset.endsWith("60")) 60 else 30

    private fun qualityLabel(quality: Quality): String = when (quality) {
        Quality.UHD -> "4K"
        Quality.FHD -> "1080p"
        Quality.HD -> "720p"
        Quality.SD -> "SD"
        else -> "Video"
    }

    private fun updateZoomSelection(ratio: Float) {
        zoomButtons.forEach { (preset, view) ->
            val selected = kotlin.math.abs(ratio - preset) < 0.08f
            view.setTextColor(if (selected) 0xFFE8D64A.toInt() else Color.WHITE)
            view.alpha = if (view.isEnabled) if (selected) 1f else 0.70f else 0.30f
        }
    }

    private fun animateZoomTo(requestedRatio: Float) {
        val state = camera?.cameraInfo?.zoomState?.value ?: return
        val target = requestedRatio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        val start = state.zoomRatio
        currentZoomAnimator?.cancel()
        if (kotlin.math.abs(target - start) < 0.01f) return
        currentZoomAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = (260L + (kotlin.math.abs(target - start) * 65f).toLong()).coerceIn(260L, 520L)
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { animator ->
                val value = animator.animatedValue as Float
                currentZoomRatio = value
                camera?.cameraControl?.setZoomRatio(value)
                updateZoomSelection(value)
            }
            start()
        }
    }

    private fun updateZoomPresets(state: androidx.camera.core.ZoomState) {
        zoomButtons.forEach { (preset, view) ->
            view.isEnabled = preset >= state.minZoomRatio - 0.01f && preset <= state.maxZoomRatio + 0.01f
        }
        currentZoomRatio = state.zoomRatio
        updateZoomSelection(state.zoomRatio)
    }

    private fun focusAt(x: Float, y: Float) {
        val activeCamera = camera ?: return
        try {
            val point = previewView.meteringPointFactory.createPoint(x, y)
            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                .setAutoCancelDuration(3, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            activeCamera.cameraControl.startFocusAndMetering(action)
        } catch (_: Exception) { }
    }

    private fun setShutterRecordingState(recording: Boolean) {
        captureButton.text = if (recording) "■" else ""
        captureButton.setTextColor(if (recording) Color.WHITE else 0xFFF8F8F8.toInt())
        captureButton.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (recording) 0xFFE34242.toInt() else 0xFFF8F8F8.toInt())
            setStroke(dp(7), if (recording) 0xFF6B2020.toInt() else 0xFF34363B.toInt())
        }
    }

    private fun switchCamera() {
        val provider = cameraProvider ?: return
        if (liveCaptureInProgress || recording != null || videoProcessing || liveBufferRecording != null) {
            Toast.makeText(this, "Selesaikan rekaman atau Live Photo sebelum ganti kamera", Toast.LENGTH_SHORT).show()
            return
        }
        val nextSelector = if (isFrontCamera) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        try {
            if (!provider.hasCamera(nextSelector)) {
                Toast.makeText(this, "Camera depan/belakang tidak tersedia", Toast.LENGTH_SHORT).show()
                return
            }
            isFrontCamera = !isFrontCamera
            currentZoomAnimator?.cancel()
            bindCameraUseCases()
        } catch (_: Exception) {
            Toast.makeText(this, "Kamera ini tidak tersedia di perangkat", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setCaptureMode(mode: String) {
        val normalized = mode.uppercase(Locale.US)
        if (normalized !in listOf("PHOTO", "VIDEO", "LIVE", "CINEMATIC")) return
        if (recording != null || videoProcessing) {
            Toast.makeText(this, "Selesaikan video sebelum mengganti mode", Toast.LENGTH_SHORT).show()
            return
        }
        if (liveCaptureInProgress && normalized != "LIVE") {
            Toast.makeText(this, "Tunggu Live Photo selesai disimpan", Toast.LENGTH_SHORT).show()
            return
        }
        val wasLive = isLiveMode
        isLiveMode = normalized == "LIVE"
        isCinematicMode = normalized == "CINEMATIC"
        isVideoMode = normalized == "VIDEO" || normalized == "CINEMATIC"
        updateModeSelection()
        when {
            isLiveMode -> {
                statusText.text = "LINEX LIVE  •  STARTING"
                captureButton.isEnabled = false
                startLiveBuffer()
            }
            else -> {
                if (wasLive) {
                    val bufferWasRunning = liveBufferRecording != null
                    stopLiveBuffer()
                    captureButton.isEnabled = !bufferWasRunning
                } else {
                    captureButton.isEnabled = true
                }
                statusText.text = when {
                    isCinematicMode -> "LINEX CAM  •  CINEMATIC  •  STEADY ${if (isSteadyEnabled) "ON" else "OFF"}"
                    isVideoMode -> "LINEX CAM  •  VIDEO MODE"
                    else -> "LINEX CAM  •  PHOTO MODE"
                }
            }
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()
                val provider = cameraProvider ?: return@addListener
                if (!provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) && provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                    isFrontCamera = true
                }
                bindCameraUseCases()
            } catch (e: Exception) {
                statusText.text = "CAMERA ERROR"
                Toast.makeText(this, e.localizedMessage ?: "Camera unavailable", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        val selector = if (isFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (!provider.hasCamera(selector)) {
            statusText.text = "CAMERA NOT AVAILABLE"
            return
        }

        val cameraInfo = try { provider.getCameraInfo(selector) } catch (_: Exception) { null }
        val videoCapabilities = try { cameraInfo?.let { Recorder.getVideoCapabilities(it) } } catch (_: Exception) { null }
        val videoStabilizationSupported = try { videoCapabilities?.isStabilizationSupported == true } catch (_: Exception) { false }
        val previewStabilizationSupported = try {
            cameraInfo?.let { Preview.getPreviewCapabilities(it).isStabilizationSupported } == true
        } catch (_: Exception) { false }
        val enablePreviewEis = isSteadyEnabled && previewStabilizationSupported

        val previewBuilder = Preview.Builder()
        if (enablePreviewEis) {
            try { previewBuilder.setPreviewStabilizationEnabled(true) } catch (_: Exception) { }
        }
        val preview = previewBuilder.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build().also { it.flashMode = flashSetting }

        val supportedQualities = try {
            videoCapabilities?.getSupportedQualities(DynamicRange.SDR).orEmpty()
        } catch (_: Exception) { emptyList() }
        val desiredQuality = requestedVideoQuality()
        val qualityPreference = when (desiredQuality) {
            Quality.UHD -> listOf(Quality.UHD, Quality.FHD, Quality.HD, Quality.SD)
            Quality.FHD -> listOf(Quality.FHD, Quality.HD, Quality.SD)
            else -> listOf(Quality.HD, Quality.SD)
        }
        val availablePreference = qualityPreference.filter { supportedQualities.contains(it) }
        val effectiveQualityPreference = availablePreference.ifEmpty { supportedQualities }
        val selectedQuality = effectiveQualityPreference.firstOrNull() ?: Quality.HD
        var boundQuality = selectedQuality
        val actualQualityLabel = qualityLabel(selectedQuality)
        val qualitySelector = if (effectiveQualityPreference.isNotEmpty()) {
            QualitySelector.fromOrderedList(
                effectiveQualityPreference,
                FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
            )
        } else {
            QualitySelector.from(Quality.HD)
        }

        val supportedFpsRanges = try { cameraInfo?.getSupportedFrameRateRanges().orEmpty() } catch (_: Exception) { emptySet() }
        val requestedFps = requestedVideoFps()
        val effectiveFps = if (requestedFps == 60 && supportedFpsRanges.any { it.contains(60) }) 60 else 30
        var boundFps = effectiveFps
        val canRequestFps = supportedFpsRanges.any { it.contains(effectiveFps) }
        if (selectedQuality != desiredQuality || effectiveFps != requestedFps) {
            videoPreset = "$actualQualityLabel $effectiveFps"
            updateVideoControlLabels()
        }

        val recorder = Recorder.Builder()
            .setQualitySelector(qualitySelector)
            .build()
        val videoBuilder = VideoCapture.Builder(recorder)
        if (canRequestFps) {
            try { videoBuilder.setTargetFrameRate(Range(effectiveFps, effectiveFps)) } catch (_: Exception) { }
        }
        var videoEisRequested = false
        if (isSteadyEnabled && videoStabilizationSupported) {
            try {
                videoBuilder.setVideoStabilizationEnabled(true)
                videoEisRequested = true
            } catch (_: Exception) { }
        }
        var video = videoBuilder.build()

        try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, capture, video)
            // Native video EIS is dependable for up to 1080p30. Above that, keep the
            // gyro post-stabilizer available instead of claiming EIS is definitely active.
            stabilizationActive = isSteadyEnabled && videoEisRequested && selectedQuality != Quality.UHD && effectiveFps <= 30
            previewStabilizationActive = enablePreviewEis
        } catch (firstError: Exception) {
            // Retry with a conservative 1080p30/720p profile and without EIS.
            try {
                provider.unbindAll()
                val fallbackPreview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val fallbackQualities = listOf(Quality.FHD, Quality.HD, Quality.SD).filter { supportedQualities.contains(it) }
                    .ifEmpty { supportedQualities }
                val fallbackSelector = if (fallbackQualities.isNotEmpty()) {
                    QualitySelector.fromOrderedList(
                        fallbackQualities,
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                    )
                } else QualitySelector.from(Quality.HD)
                val fallbackRecorder = Recorder.Builder().setQualitySelector(fallbackSelector).build()
                val fallbackBuilder = VideoCapture.Builder(fallbackRecorder)
                if (supportedFpsRanges.any { it.contains(30) }) {
                    try { fallbackBuilder.setTargetFrameRate(Range(30, 30)) } catch (_: Exception) { }
                }
                video = fallbackBuilder.build()
                camera = provider.bindToLifecycle(this, selector, fallbackPreview, capture, video)
                boundQuality = fallbackQualities.firstOrNull() ?: Quality.HD
                boundFps = 30
                stabilizationActive = false
                previewStabilizationActive = false
                videoPreset = "${qualityLabel(boundQuality)} 30"
                updateVideoControlLabels()
                Toast.makeText(this, "Kamera memakai profil kualitas/FPS fallback yang kompatibel", Toast.LENGTH_LONG).show()
            } catch (fallbackError: Exception) {
                statusText.text = "CAMERA ERROR"
                Toast.makeText(this, fallbackError.localizedMessage ?: firstError.localizedMessage ?: "Camera unavailable", Toast.LENGTH_LONG).show()
                return
            }
        }

        imageCapture = capture
        videoCapture = video
        camera?.cameraInfo?.zoomState?.observe(this) { state ->
            updateZoomPresets(state)
        }
        statusText.text = when {
            isCinematicMode -> "CINEMATIC  •  ${qualityLabel(boundQuality)}  •  ${boundFps} FPS"
            !isSteadyEnabled -> "LINEX CAM  •  STEADY OFF  •  ${qualityLabel(boundQuality)} ${boundFps} FPS"
            previewStabilizationActive && stabilizationActive -> "LINEX STEADY  •  PREVIEW + VIDEO EIS"
            stabilizationActive -> "LINEX STEADY  •  VIDEO EIS ACTIVE"
            else -> "LINEX STEADY  •  GYRO POST PROCESS  •  ${qualityLabel(boundQuality)} ${boundFps} FPS"
        }
        if (isLiveMode) startLiveBuffer()
    }

    private fun isVideoStabilizationAvailable(): Boolean {
        val info = camera?.cameraInfo ?: return false
        return try {
            Recorder.getVideoCapabilities(info).isStabilizationSupported
        } catch (_: Exception) {
            false
        }
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val name = "LINEX_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())}.jpg"
        val tempFile = File(cacheDir, "${nameWithoutExtension(name)}_processing.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(tempFile).build()
        capture.takePicture(options, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    val filter = currentFilter
                    cameraExecutor.execute {
                        val uri = LivePhotoProcessor.toneAndSavePhoto(
                            this@MainActivity, tempFile, name, filter, "LinexCam"
                        )
                        tempFile.delete()
                        runOnUiThread {
                            if (uri != null) {
                                lastSavedUri = uri
                                statusText.text = "PHOTO SAVED  •  ${filter.uppercase(Locale.US)}"
                                Toast.makeText(this@MainActivity, "Photo saved to Pictures/LinexCam", Toast.LENGTH_SHORT).show()
                            } else {
                                statusText.text = "PHOTO PROCESSING FAILED"
                                Toast.makeText(this@MainActivity, "Foto gagal diproses atau disimpan", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                override fun onError(exception: ImageCaptureException) {
                    tempFile.delete()
                    Toast.makeText(this@MainActivity, exception.message ?: "Capture failed", Toast.LENGTH_LONG).show()
                }
            })
    }

    private fun nameWithoutExtension(name: String): String = name.substringBeforeLast('.', name)

    private fun startLiveBuffer() {
        if (!isLiveMode || liveBufferRecording != null || liveCaptureInProgress) return
        val video = videoCapture ?: run {
            statusText.text = "LINEX LIVE  •  CAMERA NOT READY"
            return
        }
        val file = File(cacheDir, "linex_live_buffer_${System.currentTimeMillis()}.mp4")
        liveBufferFile = file
        liveBufferReady = false
        liveBufferStartElapsedMs = 0L
        try {
            val output = FileOutputOptions.Builder(file).build()
            var pending = video.output.prepareRecording(this, output)
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                pending = pending.withAudioEnabled()
            }
            liveBufferRecording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    if (liveBufferFile != file) return@start
                    liveBufferStartElapsedMs = SystemClock.elapsedRealtime()
                    statusText.text = "LINEX LIVE  •  BUFFERING"
                    captureButton.isEnabled = false
                    liveWarmupRunnable?.let(mainHandler::removeCallbacks)
                    val readyTask = Runnable {
                        if (isLiveMode && liveBufferFile == file && liveBufferRecording != null && !liveCaptureInProgress) {
                            liveBufferReady = true
                            captureButton.isEnabled = true
                            statusText.text = "LINEX LIVE  •  READY"
                        }
                    }
                    liveWarmupRunnable = readyTask
                    mainHandler.postDelayed(readyTask, 1700L)
                    liveMaxDurationRunnable?.let(mainHandler::removeCallbacks)
                    val rotateTask = Runnable {
                        if (isLiveMode && liveBufferFile == file && !liveCaptureInProgress) {
                            liveBufferReady = false
                            captureButton.isEnabled = false
                            statusText.text = "LINEX LIVE  •  REFRESHING BUFFER"
                            liveBufferRecording?.stop()
                        }
                    }
                    liveMaxDurationRunnable = rotateTask
                    mainHandler.postDelayed(rotateTask, 12_000L)
                }
                is VideoRecordEvent.Finalize -> {
                    liveMaxDurationRunnable?.let(mainHandler::removeCallbacks)
                    liveMaxDurationRunnable = null
                    if (liveBufferFile == file) liveBufferRecording = null
                    if (liveCaptureInProgress && liveBufferFile == file) {
                        liveVideoFinalized = true
                        liveVideoFailed = event.hasError()
                        maybeFinishLivePhoto()
                    } else {
                        file.delete()
                        if (liveBufferFile == file) liveBufferFile = null
                        if (event.hasError()) {
                            statusText.text = "LINEX LIVE  •  BUFFER ERROR"
                            captureButton.isEnabled = true
                        } else if (isLiveMode) {
                            mainHandler.postDelayed({ startLiveBuffer() }, 350L)
                        } else {
                            captureButton.isEnabled = true
                        }
                    }
                }
            }
            }
        } catch (e: Exception) {
            liveBufferRecording = null
            liveBufferFile = null
            file.delete()
            captureButton.isEnabled = true
            statusText.text = "LINEX LIVE  •  UNAVAILABLE"
            Toast.makeText(this, e.localizedMessage ?: "Live buffer could not start", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopLiveBuffer() {
        liveBufferReady = false
        liveWarmupRunnable?.let(mainHandler::removeCallbacks)
        liveWarmupRunnable = null
        if (!liveCaptureInProgress) {
            val active = liveBufferRecording
            if (active != null) {
                captureButton.isEnabled = false
                active.stop()
            } else {
                captureButton.isEnabled = true
            }
        }
    }

    private fun takeLivePhoto() {
        if (liveCaptureInProgress) return
        if (!liveBufferReady || liveBufferRecording == null || liveBufferStartElapsedMs == 0L) {
            statusText.text = "LINEX LIVE  •  BUFFERING"
            return
        }
        val capture = imageCapture ?: return
        if (liveBufferFile == null) return
        liveCaptureInProgress = true
        liveBufferReady = false
        captureButton.isEnabled = false
        liveCaptureShutterElapsedMs = (SystemClock.elapsedRealtime() - liveBufferStartElapsedMs).coerceAtLeast(0L)
        liveCaptureBaseName = "LINEX_LIVE_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())}"
        liveCaptureFilter = currentFilter
        liveStillFile = File(cacheDir, "${liveCaptureBaseName}.jpg")
        liveStillProcessed = false
        liveStillUri = null
        liveVideoFinalized = false
        liveVideoFailed = false

        val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
        if (hasFlash) {
            capture.setFlashMode(ImageCapture.FLASH_MODE_ON)
        } else {
            pulseLiveFlash()
        }
        val stillOptions = ImageCapture.OutputFileOptions.Builder(liveStillFile!!).build()
        capture.takePicture(stillOptions, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    capture.setFlashMode(flashSetting)
                    val still = liveStillFile
                    if (still == null || !still.exists()) {
                        liveStillProcessed = true
                        maybeFinishLivePhoto()
                        return
                    }
                    cameraExecutor.execute {
                        val uri = LivePhotoProcessor.toneAndSavePhoto(
                            this@MainActivity, still, "${liveCaptureBaseName}.jpg", liveCaptureFilter
                        )
                        runOnUiThread {
                            liveStillUri = uri
                            liveStillProcessed = true
                            maybeFinishLivePhoto()
                        }
                    }
                }
                override fun onError(exception: ImageCaptureException) {
                    capture.setFlashMode(flashSetting)
                    liveStillProcessed = true
                    liveStillUri = null
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, exception.message ?: "Live photo capture failed", Toast.LENGTH_LONG).show()
                        maybeFinishLivePhoto()
                    }
                }
            })

        liveStopRunnable?.let(mainHandler::removeCallbacks)
        mainHandler.postDelayed({ pulseLiveFlash() }, 1350L)
        val stopTask = Runnable {
            liveBufferRecording?.stop()
        }
        liveStopRunnable = stopTask
        mainHandler.postDelayed(stopTask, 1600L)
        statusText.text = "LINEX LIVE  •  CAPTURING"
    }

    private fun pulseLiveFlash() {
        val activeCamera = camera ?: return
        if (!activeCamera.cameraInfo.hasFlashUnit()) {
            statusText.text = "LINEX BLINK  •  FLASH NOT AVAILABLE"
            return
        }
        activeCamera.cameraControl.enableTorch(true)
        mainHandler.postDelayed({ camera?.cameraControl?.enableTorch(false) }, 220L)
    }

    private fun maybeFinishLivePhoto() {
        if (!liveCaptureInProgress || !liveStillProcessed || !liveVideoFinalized) return
        val bufferFile = liveBufferFile
        val stillUri = liveStillUri
        val baseName = liveCaptureBaseName
        val shutterMs = liveCaptureShutterElapsedMs
        val videoFailed = liveVideoFailed
        cameraExecutor.execute {
            var motionUri: Uri? = null
            val trimmed = File(cacheDir, "${baseName}_trimmed.mp4")
            if (!videoFailed && bufferFile != null && bufferFile.exists()) {
                val startMs = (shutterMs - 1500L).coerceAtLeast(0L)
                val endMs = shutterMs + 1500L
                if (LivePhotoProcessor.trimVideo(bufferFile, startMs, endMs, trimmed)) {
                    motionUri = LivePhotoProcessor.copyVideoToGallery(
                        this@MainActivity, trimmed, "${baseName}_MOTION.mp4", "LinexCam/Live"
                    )
                }
            }
            trimmed.delete()
            runOnUiThread {
                liveCaptureInProgress = false
                liveStopRunnable?.let(mainHandler::removeCallbacks)
                liveStopRunnable = null
                liveMaxDurationRunnable?.let(mainHandler::removeCallbacks)
                liveMaxDurationRunnable = null
                captureButton.isEnabled = true
                liveStillFile?.delete()
                liveStillFile = null
                bufferFile?.delete()
                liveBufferFile = null
                liveBufferRecording = null
                liveBufferReady = false
                if (stillUri != null && motionUri != null) {
                    statusText.text = "LINEX LIVE  •  SAVED TO GALLERY"
                    Toast.makeText(this, "Live Photo saved to Gallery", Toast.LENGTH_LONG).show()
                } else if (stillUri != null) {
                    statusText.text = "LINEX LIVE  •  PHOTO SAVED"
                    Toast.makeText(this, "Photo saved. Motion clip could not be created on this device.", Toast.LENGTH_LONG).show()
                } else {
                    statusText.text = "LINEX LIVE  •  CAPTURE FAILED"
                    Toast.makeText(this, "Live Photo could not be saved.", Toast.LENGTH_LONG).show()
                }
                if (isLiveMode) startLiveBuffer()
            }
        }
    }

    private fun toggleRecording() {
        if (videoProcessing) {
            Toast.makeText(this, "Video sedang diproses, tunggu sebentar", Toast.LENGTH_SHORT).show()
            return
        }
        val active = recording
        if (active != null) {
            active.stop()
            setShutterRecordingState(false)
            statusText.text = "FINALIZING VIDEO"
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingAudioVideoStart = true
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_AUDIO_PERMISSION
            )
            return
        }
        startVideoRecording(withAudio = true)
    }

    private fun startVideoRecording(withAudio: Boolean) {
        val video = videoCapture ?: return
        val name = "LINEX_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())}.mp4"
        val sourceFile = File(cacheDir, "record_${System.currentTimeMillis()}.mp4")
        val processedFile = File(cacheDir, "processed_${System.currentTimeMillis()}.mp4")
        sourceFile.delete()
        processedFile.delete()
        activeVideoCinematic = isCinematicMode
        activeVideoSteady = isSteadyEnabled
        activeVideoNativeEis = stabilizationActive
        startGyroCapture()

        try {
            val output = FileOutputOptions.Builder(sourceFile).build()
            var pending = video.output.prepareRecording(this, output)
            if (withAudio && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                pending = pending.withAudioEnabled()
            }
            recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
                        videoRecordStartNs = SystemClock.elapsedRealtimeNanos()
                        setShutterRecordingState(true)
                        statusText.text = if (activeVideoCinematic) "CINEMATIC  •  RECORDING" else "LINEX CAM  •  RECORDING"
                    }
                    is VideoRecordEvent.Finalize -> {
                        recording = null
                        setShutterRecordingState(false)
                        val trace = finishGyroCapture()
                        if (event.hasError() || !sourceFile.exists() || sourceFile.length() <= 0L) {
                            sourceFile.delete()
                            processedFile.delete()
                            videoProcessing = false
                            captureButton.isEnabled = true
                            statusText.text = "VIDEO ERROR"
                            Toast.makeText(this, "Video gagal disimpan (${event.error})", Toast.LENGTH_LONG).show()
                            return@start
                        }

                        videoProcessing = true
                        captureButton.isEnabled = false
                        val softwareSteady = activeVideoSteady && !activeVideoNativeEis
                        val cinematicGrade = activeVideoCinematic
                        val traceAvailable = trace?.hasUsableData == true
                        val needsExport = cinematicGrade || (softwareSteady && traceAvailable)
                        if (needsExport) {
                            statusText.text = if (cinematicGrade) "CINEMATIC  •  APPLYING GRADE" else "LINEX STEADY  •  STABILIZING"
                            VideoPostProcessor.process(
                                this,
                                sourceFile,
                                processedFile,
                                trace,
                                applySteady = softwareSteady,
                                applyCinematicGrade = cinematicGrade
                            ) { processedSuccessfully ->
                                val finalFile = if (processedSuccessfully) processedFile else sourceFile
                                saveRecordedVideo(
                                    name,
                                    sourceFile,
                                    processedFile,
                                    finalFile,
                                    processedSuccessfully,
                                    softwareSteady && traceAvailable,
                                    cinematicGrade
                                )
                            }
                        } else {
                            saveRecordedVideo(name, sourceFile, processedFile, sourceFile, false, false, false)
                        }
                    }
                }
            }
        } catch (exception: Exception) {
            finishGyroCapture()
            sourceFile.delete()
            processedFile.delete()
            recording = null
            videoProcessing = false
            captureButton.isEnabled = true
            setShutterRecordingState(false)
            statusText.text = "VIDEO START FAILED"
            Toast.makeText(this, exception.localizedMessage ?: "Video recording could not start", Toast.LENGTH_LONG).show()
        }
    }

    private fun startGyroCapture() {
        gyroSamples.clear()
        gyroRecordStartNs = SystemClock.elapsedRealtimeNanos()
        videoRecordStartNs = 0L
        gyroCaptureEnabled = isSteadyEnabled && !stabilizationActive && gyroSensor != null
        if (gyroCaptureEnabled) {
            try {
                sensorManager.registerListener(gyroListener, gyroSensor, SensorManager.SENSOR_DELAY_GAME)
            } catch (_: Exception) {
                gyroCaptureEnabled = false
            }
        }
    }

    private fun finishGyroCapture(): GyroMotionTrace? {
        gyroCaptureEnabled = false
        try { sensorManager.unregisterListener(gyroListener) } catch (_: Exception) { }
        val startNs = if (videoRecordStartNs > 0L) videoRecordStartNs else gyroRecordStartNs
        val sampleCopy = synchronized(gyroSamples) { gyroSamples.toList() }
        gyroSamples.clear()
        videoRecordStartNs = 0L
        gyroRecordStartNs = 0L
        return if (sampleCopy.size >= 8) GyroMotionTrace(sampleCopy, startNs) else null
    }

    private fun saveRecordedVideo(
        displayName: String,
        sourceFile: File,
        processedFile: File,
        selectedFile: File,
        processingSucceeded: Boolean,
        steadyApplied: Boolean,
        cinematicApplied: Boolean
    ) {
        cameraExecutor.execute {
            var exportApplied = processingSucceeded
            var uri = LivePhotoProcessor.copyVideoToGallery(
                this,
                selectedFile,
                displayName,
                "LinexCam"
            )
            if (uri == null && selectedFile != sourceFile && sourceFile.exists()) {
                // Preserve the capture even if the processed export cannot be published.
                uri = LivePhotoProcessor.copyVideoToGallery(
                    this,
                    sourceFile,
                    displayName,
                    "LinexCam"
                )
                exportApplied = false
            }
            if (uri != null) {
                sourceFile.delete()
                processedFile.delete()
            }
            runOnUiThread {
                videoProcessing = false
                captureButton.isEnabled = true
                if (uri != null) {
                    lastSavedUri = uri
                    val gradeApplied = cinematicApplied && exportApplied
                    val steadyOutputApplied = steadyApplied && exportApplied
                    val nativeSteadyApplied = activeVideoSteady && activeVideoNativeEis
                    statusText.text = when {
                        gradeApplied && (steadyOutputApplied || nativeSteadyApplied) -> "CINEMATIC  •  STEADY + GRADE SAVED"
                        gradeApplied -> "CINEMATIC  •  GRADE SAVED"
                        steadyOutputApplied -> "LINEX STEADY  •  SOFTWARE SAVED"
                        nativeSteadyApplied -> "LINEX STEADY  •  NATIVE EIS SAVED"
                        activeVideoSteady && !activeVideoNativeEis && !steadyApplied -> "VIDEO SAVED  •  GYRO DATA UNAVAILABLE"
                        else -> "VIDEO SAVED TO GALLERY"
                    }
                    val message = when {
                        !exportApplied && (cinematicApplied || steadyApplied) -> "Video tersimpan original; efek post-process gagal atau fallback digunakan."
                        gradeApplied && steadyOutputApplied -> "Cinematic video saved with software Steady and color grade."
                        gradeApplied && nativeSteadyApplied -> "Cinematic video saved with native stabilization and color grade."
                        gradeApplied -> "Cinematic video saved with color grade."
                        steadyOutputApplied -> "Video saved with software Steady."
                        nativeSteadyApplied -> "Video saved with native EIS."
                        else -> "Video saved to Movies/LinexCam"
                    }
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                } else {
                    statusText.text = "VIDEO SAVE FAILED"
                    Toast.makeText(this@MainActivity, "Gallery gagal menyimpan video. File sementara masih ada di cache aplikasi.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun openGallery() {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            type = "image/*"
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try { startActivity(intent) } catch (_: Exception) {
            Toast.makeText(this, "No gallery app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSettings() {
        val flashLabel = when (flashSetting) {
            ImageCapture.FLASH_MODE_AUTO -> "AUTO"
            ImageCapture.FLASH_MODE_ON -> "ON"
            else -> "OFF"
        }
        val options = arrayOf(
            "Linex Steady: ${if (isSteadyEnabled) "ON" else "OFF"}",
            "Flash: $flashLabel",
            "Video quality / FPS: ${videoPreset.uppercase(Locale.US)}",
            "Reset zoom to 1x",
            "Device capabilities"
        )
        android.app.AlertDialog.Builder(this)
            .setTitle("Linex Cam Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> toggleSteadyFromCameraBar()
                    1 -> {
                        if (camera?.cameraInfo?.hasFlashUnit() != true) {
                            Toast.makeText(this, "Flash tidak tersedia di kamera ini", Toast.LENGTH_SHORT).show()
                        } else {
                            flashSetting = when (flashSetting) {
                                ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                                else -> ImageCapture.FLASH_MODE_OFF
                            }
                            imageCapture?.flashMode = flashSetting
                            Toast.makeText(this, "Flash: ${when (flashSetting) { ImageCapture.FLASH_MODE_AUTO -> "AUTO"; ImageCapture.FLASH_MODE_ON -> "ON"; else -> "OFF" }}", Toast.LENGTH_SHORT).show()
                        }
                    }
                    2 -> selectVideoPreset()
                    3 -> animateZoomTo(1f)
                    4 -> {
                        val state = camera?.cameraInfo?.zoomState?.value
                        val zoomRange = if (state != null) "${"%.1f".format(Locale.US, state.minZoomRatio)}x - ${"%.1f".format(Locale.US, state.maxZoomRatio)}x" else "Unavailable"
                        val fps = requestedVideoFps()
                        val steady = when {
                            previewStabilizationActive && stabilizationActive -> "Preview and video EIS requested"
                            stabilizationActive -> "Native video EIS active at current profile"
                            isSteadyEnabled && gyroSensor != null -> "Gyro software post-stabilization enabled"
                            isSteadyEnabled -> "Gyroscope unavailable; video will be saved without software correction"
                            else -> "Steady disabled"
                        }
                        val supported = try {
                            val info = camera?.cameraInfo
                            info?.let { Recorder.getVideoCapabilities(it).getSupportedQualities(DynamicRange.SDR) }
                                ?.joinToString { qualityLabel(it) } ?: "Unavailable"
                        } catch (_: Exception) { "Unavailable" }
                        android.app.AlertDialog.Builder(this)
                            .setTitle("Device capabilities")
                            .setMessage("Zoom range: $zoomRange\nVideo preset: ${videoPreset.uppercase(Locale.US)}\nRequested FPS: $fps\nSupported qualities: $supported\n$steady\nCamera: ${if (isFrontCamera) "Front" else "Back"}\nPhoto tone: software color processing")
                            .setPositiveButton("Close", null)
                            .show()
                    }
                }
            }
            .setPositiveButton("Close", null)
            .show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQUEST_PERMISSIONS -> {
                if (hasPermissions()) startCamera()
                else Toast.makeText(this, "Izin kamera diperlukan untuk membuka Linex Cam.", Toast.LENGTH_LONG).show()
            }
            REQUEST_AUDIO_PERMISSION -> {
                val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
                if (pendingAudioVideoStart) {
                    pendingAudioVideoStart = false
                    if (isVideoMode) {
                        startVideoRecording(withAudio = granted)
                        if (!granted) Toast.makeText(this, "Video direkam tanpa audio karena izin mikrofon ditolak.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onDestroy() {
        currentZoomAnimator?.cancel()
        mainHandler.removeCallbacks(hideBarsRunnable)
        recording?.stop()
        liveBufferRecording?.stop()
        gyroCaptureEnabled = false
        try { sensorManager.unregisterListener(gyroListener) } catch (_: Exception) { }
        liveWarmupRunnable?.let(mainHandler::removeCallbacks)
        liveStopRunnable?.let(mainHandler::removeCallbacks)
        liveMaxDurationRunnable?.let(mainHandler::removeCallbacks)
        cameraExecutor.shutdown()
        super.onDestroy()
    }
}
