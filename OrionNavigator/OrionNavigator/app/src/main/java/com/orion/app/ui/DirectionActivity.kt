package com.orion.app.ui

import com.orion.app.ui.motion.FluidMotion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageProxy
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButton
import com.orion.app.data.LocationDetailRepository
import com.google.android.material.card.MaterialCardView
import android.widget.ImageButton as AndroidImageButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.switchmaterial.SwitchMaterial
import com.orion.app.R
import com.orion.app.ble.BeaconSource
import com.orion.app.ble.BleScanner
import com.orion.app.ble.DistanceCalculator
import com.orion.app.camera.CameraManager
import com.orion.app.gemini.GeminiHelper
import com.orion.app.ml.YoloDetectorHelper
import com.orion.app.navigation.BeaconRoomMapper
import com.orion.app.navigation.GraphData
import com.orion.app.navigation.IndoorNavigationManager
import com.orion.app.navigation.MapDataLoader
import com.orion.app.sensor.CompassManager
import com.orion.app.tts.TTSManager
import com.orion.app.tts.TtsSettingsDialog
import com.orion.app.voice.GeminiCommandProcessor
import com.orion.app.voice.ListeningDialogHelper
import com.orion.app.voice.VoiceCommandManager
import com.orion.app.voice.VoiceIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * DirectionActivity - Compass-based indoor navigation with step-by-step guidance.
 * Uses ViewPager2 with 2 swipeable pages:
 *   Page 0: Full navigation UI (compass, beacons, step controls)
 *   Page 1: Camera AI + minimal navigation overlay
 * 
 * TTS navigation guidance works identically on both pages.
 * Camera AI detection is only active when page 1 is visible.
 */
@ExperimentalGetImage
class DirectionActivity : AppCompatActivity(), 
    CompassManager.Callback,
    IndoorNavigationManager.Callback,
    BeaconSource.OnBeaconDetectedListener {

    companion object {
        private const val TAG = "DirectionActivity"
        private const val PERMISSION_REQUEST_CODE = 1001
        private const val CAMERA_PERMISSION_REQUEST_CODE = 1002
        private const val FEEDBACK_COOLDOWN_MS = 300L
        private const val VIBRATE_INTERVAL_MS = 1000L
        private const val EXACT_TOLERANCE = 3.0f
        private const val NEUTRAL_TOLERANCE = 10f
        
        private const val STATE_NONE = -1
        private const val STATE_EXACT = 0
        private const val STATE_NEUTRAL = 1
        private const val STATE_OFF = 2
        
        private const val PAGE_NAVIGATION = 0
        private const val PAGE_CAMERA = 1
        
        /**
         * Threshold RSSI (~ -73 dBm) untuk membatasi deteksi maksimal sekitar 5 meter dari beacon.
         */
        const val CLOSE_BEACON_RSSI_THRESHOLD = DistanceCalculator.MAX_DETECTION_RSSI_THRESHOLD
    }

    // ===== Core Managers =====
    private lateinit var compassManager: CompassManager
    private lateinit var ttsManager: TTSManager
    private lateinit var navigationManager: IndoorNavigationManager
    private lateinit var bleScanner: BleScanner
    
    // ===== Camera AI =====
    private var cameraManager: CameraManager? = null
    private var objectDetectorHelper: YoloDetectorHelper? = null
    private var cameraTtsManager: TTSManager? = null  // Separate TTS for object detection
    private var isCameraActive = false
    private var frameSkipCounter = 0
    private val frameSkipInterval = 5
    private var analysisImageWidth = 1
    private var analysisImageHeight = 1

    // ===== Gemini Describe =====
    private var geminiHelper: GeminiHelper? = null
    private var lastBitmap: Bitmap? = null
    private var isProcessingDescription = false
    // ToneGenerator untuk loading sound saat Jelaskan (harus di-release di onDestroy)
    private var descLoadingToneGenerator: ToneGenerator? = null
    private var descLoadingSoundJob: Job? = null

    // ===== State =====
    private var isNavigating = false
    private var useStepCounting = false
    private var currentPage = PAGE_NAVIGATION
    
    // ===== Direction Feedback =====
    private var vibrator: Vibrator? = null
    private var toneGenerator: ToneGenerator? = null
    private var lastFeedbackTime = 0L
    private var lastFeedbackState = STATE_NONE
    private var isWrongDirectionVibrating = false
    
    // ===== Beacon Tracking =====
    private data class BeaconSignal(val name: String, val rssi: Int, val major: Int, val minor: Int)
    private val detectedBeacons = mutableMapOf<String, BeaconSignal>()

    // ===== ViewPager & View References =====
    private lateinit var viewPager: ViewPager2
    private var dotNav: View? = null
    private var dotCamera: View? = null
    
    // Page 0 (Navigation) views
    private var navSpinnerFloor: android.widget.Spinner? = null
    private var navCurrentRoom: TextView? = null
    private var navSpinnerStartLocation: android.widget.Spinner? = null
    private var navSpinnerDestination: android.widget.Spinner? = null
    private var navStepCountingToggle: LinearLayout? = null
    private var navSwitchStepCounting: SwitchMaterial? = null
    private var navTtsSpeedSetting: LinearLayout? = null
    private var navTvTtsSpeedBadge: TextView? = null
    private var navCardRouteConfig: View? = null
    private var navCardBeaconSignal: View? = null
    private var navBtnStartNavigation: MaterialButton? = null
    private var navCardStep: View? = null
    private var navTvStepProgress: TextView? = null
    private var navTvStatus: TextView? = null
    private var navTvInstruction: TextView? = null
    private var navTvCurrentHeading: TextView? = null
    private var navTvTargetHeading: TextView? = null
    private var navIvCompassArrow: ImageView? = null
    private var navProgressAlignment: ProgressBar? = null
    private var navTvStepCounter: TextView? = null
    private var navBtnConfirmStep: MaterialButton? = null
    private var navBtnCountStep: MaterialButton? = null
    private var navBtnStop: MaterialButton? = null
    // Beacon views
    private var navLlBeacon1: LinearLayout? = null
    private var navLlBeacon2: LinearLayout? = null
    private var navLlBeacon3: LinearLayout? = null
    private var navTvBeacon1Name: TextView? = null
    private var navTvBeacon1Rssi: TextView? = null
    private var navViewBeacon1Indicator: View? = null
    private var navTvBeacon2Name: TextView? = null
    private var navTvBeacon2Rssi: TextView? = null
    private var navViewBeacon2Indicator: View? = null
    private var navTvBeacon3Name: TextView? = null
    private var navTvBeacon3Rssi: TextView? = null
    private var navViewBeacon3Indicator: View? = null
    private var navTvNoBeacons: TextView? = null
    
    // Page 1 (Camera) views
    private var camNavOverlay: View? = null
    private var camPreviewView: PreviewView? = null
    private var camDetectionOverlay: ImageView? = null
    private var camSpinnerFloor: android.widget.Spinner? = null
    private var camTvCurrentRoom: TextView? = null
    private var camSpinnerStartLocation: android.widget.Spinner? = null
    private var camSpinnerDestination: android.widget.Spinner? = null
    private var camLlStepCountingToggle: LinearLayout? = null
    private var camSwitchStepCounting: SwitchMaterial? = null
    private var camBtnStartNavigation: MaterialButton? = null
    private var camNavInfoPanel: LinearLayout? = null
    private var camTvStepProgress: TextView? = null
    private var camTvHeading: TextView? = null
    private var camTvTargetHeading: TextView? = null
    private var camTvStatus: TextView? = null
    private var camProgressAlignment: ProgressBar? = null
    private var camTvStepCounter: TextView? = null
    private var camTvObjectName: TextView? = null
    private var camBtnAction: MaterialButton? = null
    private var camBtnStop: MaterialButton? = null
    private var camBtnDescribe: MaterialButton? = null
    private var camBtnSwitchCamera: AndroidImageButton? = null
    private var camProgressDescribe: ProgressBar? = null
    private var useFrontCamera = false
    private var isSyncingFloorSpinner = false  // prevent infinite sync loops
    private var isSyncingSpinner = false       // prevent infinite sync loops
    private var isSyncingStartSpinner = false  // prevent infinite sync loops
    private var isSyncingToggle = false        // prevent infinite sync loops

    private val layerListener = object : MapDataLoader.OnLayerChangedListener {
        override fun onLayerChanged(activeLayer: MapDataLoader.MapLayer) {
            runOnUiThread {
                setupFloorSpinner()
                setupCamFloorSpinner()
                refreshRoomSpinners()
            }
        }
    }

    // Bounding box paints (for camera page)
    private val boxPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f
        isAntiAlias = true
    }
    private val labelBgPaint = Paint().apply {
        style = Paint.Style.FILL
        isAntiAlias = true
    }
    private val textPaint = Paint().apply {
        color = Color.WHITE
        textSize = 40f
        isAntiAlias = true
        isFakeBoldText = true
        setShadowLayer(2f, 1f, 1f, Color.BLACK)
    }
    private val boxColors = listOf(
        Color.parseColor("#FF4CAF50"),
        Color.parseColor("#FF2196F3"),
        Color.parseColor("#FFFF9800"),
        Color.parseColor("#FFE91E63"),
        Color.parseColor("#FF9C27B0"),
        Color.parseColor("#FF00BCD4"),
    )

    // ===== Voice Command =====
    private var voiceCommandManager: VoiceCommandManager? = null
    private var geminiCommandProcessor: GeminiCommandProcessor? = null
    private var fabMic: View? = null
    private var btnWakeWord: AndroidImageButton? = null
    private var isWakeWordEnabled = false
    private var pulseAnimation: Animation? = null

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voiceCommandManager?.startWakeWordMode()
        } else {
            ttsManager.speak("Izin mikrofon diperlukan untuk perintah suara")
        }
    }

    private val jsonPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: android.net.Uri? ->
        if (uri != null) {
            importJsonMap(uri)
        } else {
            setupFloorSpinner()
            setupCamFloorSpinner()
        }
    }

    private fun importJsonMap(uri: android.net.Uri) {
        try {
            var fileName: String? = null
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    fileName = cursor.getString(nameIndex)
                }
            }
            contentResolver.openInputStream(uri)?.use { stream ->
                val result = MapDataLoader.importMapFromStream(this, stream, fileName)
                result.onSuccess { message ->
                    ttsManager.speak(message)
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    setupFloorSpinner()
                    setupCamFloorSpinner()
                    refreshRoomSpinners()
                }.onFailure { error ->
                    val errorMsg = "Gagal memuat file denah: ${error.message}"
                    ttsManager.speak(errorMsg)
                    Toast.makeText(this, errorMsg, Toast.LENGTH_LONG).show()
                    setupFloorSpinner()
                    setupCamFloorSpinner()
                }
            } ?: run {
                val errorMsg = "Tidak dapat membuka file yang dipilih"
                ttsManager.speak(errorMsg)
                Toast.makeText(this, errorMsg, Toast.LENGTH_SHORT).show()
                setupFloorSpinner()
                setupCamFloorSpinner()
            }
        } catch (e: Exception) {
            val errorMsg = "Terjadi kesalahan membaca file: ${e.message}"
            ttsManager.speak(errorMsg)
            Toast.makeText(this, errorMsg, Toast.LENGTH_LONG).show()
            setupFloorSpinner()
            setupCamFloorSpinner()
        }
    }

    // =========================================================================
    // Lifecycle
    // =========================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_direction)
        
        // Ensure map data is loaded from custom storage or assets
        MapDataLoader.loadMap(this)

        // Initialize managers
        ttsManager = TTSManager(this)
        compassManager = CompassManager(this, this)
        navigationManager = IndoorNavigationManager(this, compassManager, ttsManager)
        navigationManager.setCallback(this)
        
        // Initialize BLE scanner
        bleScanner = BleScanner(this)
        // Register known beacon UUID agar hanya beacon terdaftar yang terdeteksi
        bleScanner.addRegisteredUuid(BeaconRoomMapper.beaconUuid.lowercase())
        bleScanner.setOnBeaconDetectedListener(this)
        
        // Initialize Gemini Helper
        geminiHelper = GeminiHelper()
        
        // Direction feedback
        // Direction feedback — gunakan VibratorManager di Android 12+ untuk kompatibilitas lebih baik
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        toneGenerator = try { ToneGenerator(AudioManager.STREAM_MUSIC, 100) } catch (e: Exception) {
            Log.e(TAG, "Failed to create ToneGenerator", e)
            null
        }
        
        setupViewPager()
        initVoiceCommand()
        MapDataLoader.addOnLayerChangedListener(layerListener)
        checkPermissions()
    }

    override fun onResume() {
        super.onResume()
        ttsManager.refreshSpeechRate()
        cameraTtsManager?.refreshSpeechRate()
        updateTtsSpeedBadge()
        compassManager.start()
        bleScanner.startScan()
        if (isCameraActive && currentPage == PAGE_CAMERA) {
            cameraTtsManager?.resetLastSpoken()
        }
        // Start wake word mode if mic permission is granted and wakeword was enabled
        if (isWakeWordEnabled && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED) {
            voiceCommandManager?.startWakeWordMode()
        }
    }

    override fun onPause() {
        super.onPause()
        stopWrongDirectionVibration()
        compassManager.stop()
        bleScanner.stopScan()
        stopCamera()
        voiceCommandManager?.stopWakeWordMode()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopWrongDirectionVibration()
        // 1. Stop tung loop dulu agar Handler tidak callback setelah destroy
        stopTungLoop()
        // 2. Cancel coroutine describe loading
        descLoadingSoundJob?.cancel()
        descLoadingSoundJob = null
        isProcessingDescription = false
        // 3. Release tone generators
        toneGenerator?.release()
        toneGenerator = null
        descLoadingToneGenerator?.release()
        descLoadingToneGenerator = null
        // 4. Stop & destroy managers
        MapDataLoader.removeOnLayerChangedListener(layerListener)
        navigationManager.stop()
        bleScanner.stopScan()
        ttsManager.shutdown()
        cameraTtsManager?.shutdown()
        cameraManager?.shutdown()
        objectDetectorHelper?.close()
        voiceCommandManager?.destroy()
        Log.d(TAG, "DirectionActivity destroyed, all resources cleaned up")
    }

    // =========================================================================
    // ViewPager2 Setup
    // =========================================================================
    
    private fun setupViewPager() {
        viewPager = findViewById(R.id.viewPager)
        dotNav = findViewById(R.id.dotNav)
        dotCamera = findViewById(R.id.dotCamera)
        fabMic = findViewById(R.id.fabMic)
        btnWakeWord = findViewById(R.id.btnWakeWord)

        // Setup pulse animation for mic button
        pulseAnimation = AlphaAnimation(1f, 0.4f).apply {
            duration = 600
            repeatCount = Animation.INFINITE
            repeatMode = Animation.REVERSE
        }

        // Mic button → direct listen (bypass wake word)
        fabMic?.setOnClickListener {
            provideHapticFeedback()
            directListen()
        }

        // Wake Word toggle button
        btnWakeWord?.setOnClickListener {
            provideHapticFeedback()
            toggleWakeWord()
        }
        
        viewPager.adapter = NavigationPagerAdapter()
        viewPager.offscreenPageLimit = 1  // Keep both pages in memory
        
        updateDotIndicator(0)
        
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                currentPage = position
                updateDotIndicator(position)
                
                when (position) {
                    PAGE_NAVIGATION -> {
                        Log.d(TAG, "Switched to Navigation page")
                        btnWakeWord?.visibility = View.GONE
                        stopCamera()
                    }
                    PAGE_CAMERA -> {
                        Log.d(TAG, "Switched to Camera page")
                        btnWakeWord?.visibility = View.VISIBLE
                        checkCameraPermissionAndStart()
                        // Sync camera page UI with current navigation state
                        syncCameraPageState()
                    }
                }
            }
        })
    }
    
    private fun updateDotIndicator(position: Int) {
        val activeColor = ContextCompat.getColor(this, R.color.primary)
        val inactiveColor = Color.parseColor("#55FFFFFF")
        
        if (position == PAGE_NAVIGATION) {
            dotNav?.setBackgroundColor(activeColor)
            dotCamera?.setBackgroundColor(inactiveColor)
        } else {
            dotNav?.setBackgroundColor(inactiveColor)
            dotCamera?.setBackgroundColor(activeColor)
        }
    }

    // =========================================================================
    // ViewPager2 Adapter (2 pages: navigation & camera)
    // =========================================================================

    private inner class NavigationPagerAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        
        override fun getItemCount(): Int = 2
        
        override fun getItemViewType(position: Int): Int = position
        
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                PAGE_NAVIGATION -> {
                    val view = inflater.inflate(R.layout.page_navigation, parent, false)
                    FluidMotion.attachInteractiveSpringsIn(view)
                    NavPageViewHolder(view)
                }
                else -> {
                    val view = inflater.inflate(R.layout.page_nav_camera, parent, false)
                    FluidMotion.attachInteractiveSpringsIn(view)
                    CamPageViewHolder(view)
                }
            }
        }
        
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (holder) {
                is NavPageViewHolder -> bindNavPage(holder)
                is CamPageViewHolder -> bindCamPage(holder)
            }
        }
    }
    
    private inner class NavPageViewHolder(view: View) : RecyclerView.ViewHolder(view)
    private inner class CamPageViewHolder(view: View) : RecyclerView.ViewHolder(view)

    private fun bindNavPage(holder: NavPageViewHolder) {
        val v = holder.itemView
        
        // Bind all navigation page views
        navCardRouteConfig = v.findViewById(R.id.cardRouteConfig)
        navCardBeaconSignal = v.findViewById(R.id.cardBeaconSignal)
        navSpinnerFloor = v.findViewById(R.id.spinnerFloor)
        navCurrentRoom = v.findViewById(R.id.tvCurrentRoom)
        navSpinnerStartLocation = v.findViewById(R.id.spinnerStartLocation)
        navSpinnerDestination = v.findViewById(R.id.spinnerDestination)
        navStepCountingToggle = v.findViewById(R.id.llStepCountingToggle)
        navSwitchStepCounting = v.findViewById(R.id.switchStepCounting)
        navTtsSpeedSetting = v.findViewById(R.id.llTtsSpeedSetting)
        navTvTtsSpeedBadge = v.findViewById(R.id.tvTtsSpeedBadge)
        navBtnStartNavigation = v.findViewById(R.id.btnStartNavigation)
        navCardStep = v.findViewById(R.id.cardStep)
        navTvStepProgress = v.findViewById(R.id.tvStepProgress)
        navTvStatus = v.findViewById(R.id.tvStatus)
        navTvInstruction = v.findViewById(R.id.tvInstruction)
        navTvCurrentHeading = v.findViewById(R.id.tvCurrentHeading)
        navTvTargetHeading = v.findViewById(R.id.tvTargetHeading)
        navIvCompassArrow = v.findViewById(R.id.ivCompassArrow)
        navProgressAlignment = v.findViewById(R.id.progressAlignment)
        navTvStepCounter = v.findViewById(R.id.tvStepCounter)
        navBtnConfirmStep = v.findViewById(R.id.btnConfirmStep)
        navBtnCountStep = v.findViewById(R.id.btnCountStep)
        navBtnStop = v.findViewById(R.id.btnStop)
        
        // Beacon views
        navLlBeacon1 = v.findViewById(R.id.llBeacon1)
        navLlBeacon2 = v.findViewById(R.id.llBeacon2)
        navLlBeacon3 = v.findViewById(R.id.llBeacon3)
        navTvBeacon1Name = v.findViewById(R.id.tvBeacon1Name)
        navTvBeacon1Rssi = v.findViewById(R.id.tvBeacon1Rssi)
        navViewBeacon1Indicator = v.findViewById(R.id.viewBeacon1Indicator)
        navTvBeacon2Name = v.findViewById(R.id.tvBeacon2Name)
        navTvBeacon2Rssi = v.findViewById(R.id.tvBeacon2Rssi)
        navViewBeacon2Indicator = v.findViewById(R.id.viewBeacon2Indicator)
        navTvBeacon3Name = v.findViewById(R.id.tvBeacon3Name)
        navTvBeacon3Rssi = v.findViewById(R.id.tvBeacon3Rssi)
        navViewBeacon3Indicator = v.findViewById(R.id.viewBeacon3Indicator)
        navTvNoBeacons = v.findViewById(R.id.tvNoBeacons)
        
        // Tap beacon card or current room to check location
        v.findViewById<View>(R.id.cardBeaconSignal)?.apply {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                provideHapticFeedback()
                handleCheckLocation()
            }
        }
        v.findViewById<View>(R.id.btnNavLocationDetail)?.apply {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                provideHapticFeedback()
                handleShowLocationDetail()
            }
        }
        navCurrentRoom?.apply {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                provideHapticFeedback()
                handleCheckLocation()
            }
        }

        // Setup UI for navigation page
        setupNavPageUI()
        applyNavigatingTalkBackMode(isNavigating)
    }
    
    private fun bindCamPage(holder: CamPageViewHolder) {
        val v = holder.itemView
        
        // Bind camera page views — navigation controls
        camNavOverlay = v.findViewById(R.id.camNavOverlay)
        camPreviewView = v.findViewById(R.id.camPreviewView)
        camDetectionOverlay = v.findViewById(R.id.camDetectionOverlay)
        camSpinnerFloor = v.findViewById(R.id.camSpinnerFloor)
        camTvCurrentRoom = v.findViewById(R.id.camTvCurrentRoom)
        camSpinnerStartLocation = v.findViewById(R.id.camSpinnerStartLocation)
        camSpinnerDestination = v.findViewById(R.id.camSpinnerDestination)
        camLlStepCountingToggle = v.findViewById(R.id.camLlStepCountingToggle)
        camSwitchStepCounting = v.findViewById(R.id.camSwitchStepCounting)
        camBtnStartNavigation = v.findViewById(R.id.camBtnStartNavigation)
        camNavInfoPanel = v.findViewById(R.id.camNavInfoPanel)
        camTvStepProgress = v.findViewById(R.id.camTvStepProgress)
        camTvHeading = v.findViewById(R.id.camTvHeading)
        camTvTargetHeading = v.findViewById(R.id.camTvTargetHeading)
        camTvStatus = v.findViewById(R.id.camTvStatus)
        camProgressAlignment = v.findViewById(R.id.camProgressAlignment)
        camTvStepCounter = v.findViewById(R.id.camTvStepCounter)
        camTvObjectName = v.findViewById(R.id.camTvObjectName)
        camBtnAction = v.findViewById(R.id.camBtnAction)
        camBtnStop = v.findViewById(R.id.camBtnStop)
        camBtnDescribe = v.findViewById(R.id.camBtnDescribe)
        camBtnSwitchCamera = v.findViewById(R.id.camBtnSwitchCamera)
        camProgressDescribe = v.findViewById(R.id.camProgressDescribe)
        updateCamSwitchButtonAccessibility(useFrontCamera)
        
        // Tap current room header in camera mode to check location
        camTvCurrentRoom?.apply {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                provideHapticFeedback()
                handleCheckLocation()
            }
        }

        // Setup camera page UI (spinner, toggle, buttons)
        setupCamPageUI()
        applyNavigatingTalkBackMode(isNavigating)
    }

    // =========================================================================
    // Navigation Page UI Setup (same logic as before)
    // =========================================================================
    
    private fun setupNavPageUI() {
        setupFloorSpinner()
        setupStartLocationSpinner()
        setupDestinationSpinner()
        
        navBtnStartNavigation?.setOnClickListener {
            provideHapticFeedback()
            startNavigation()
        }
        
        navBtnConfirmStep?.setOnClickListener {
            provideHapticFeedback()
            navigationManager.confirmStepCompleted()
        }
        
        navBtnCountStep?.setOnClickListener {
            provideHapticFeedback()
            navigationManager.onUserStep()
        }
        
        navSwitchStepCounting?.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingToggle) return@setOnCheckedChangeListener
            useStepCounting = isChecked
            navigationManager.useStepCounting = isChecked
            // Sync camera page toggle
            isSyncingToggle = true
            camSwitchStepCounting?.isChecked = isChecked
            isSyncingToggle = false
            if (isChecked) {
                ttsManager.speakUiAnnouncement("Mode hitung langkah diaktifkan. Tekan tombol setiap melangkah.")
            } else {
                ttsManager.speakUiAnnouncement("Mode hitung langkah dinonaktifkan.")
            }
        }
        
        navBtnStop?.setOnClickListener {
            provideHapticFeedback()
            stopNavigation()
        }

        navTtsSpeedSetting?.setOnClickListener {
            provideHapticFeedback()
            showTtsSpeedDialog()
        }
        updateTtsSpeedBadge()
        
        updateUIState(false)
    }

    private fun updateTtsSpeedBadge() {
        val rate = TTSManager.getSavedSpeechRate(this)
        val label = TTSManager.getSpeechRateLabel(rate)
        navTvTtsSpeedBadge?.text = "$label • Atur"
        navTtsSpeedSetting?.contentDescription =
            "Kecepatan suara panduan navigasi, saat ini $label. Ketuk untuk mengatur."
    }

    private fun showTtsSpeedDialog() {
        TtsSettingsDialog.show(
            context = this,
            onPreviewSpeak = { text, rate ->
                ttsManager.setSpeechRate(rate, persist = false)
                ttsManager.speakInterrupt(text)
            },
            onRestoreRate = { originalRate ->
                ttsManager.setSpeechRate(originalRate, persist = false)
            },
            onSaved = { newRate ->
                ttsManager.setSpeechRate(newRate, persist = true)
                cameraTtsManager?.setSpeechRate(newRate, persist = true)
                updateTtsSpeedBadge()
            }
        )
    }
    
    private fun setupCamPageUI() {
        // --- Floor, Start Location & Destination Spinners ---
        setupCamFloorSpinner()
        setupCamStartLocationSpinner()
        setupCamDestinationSpinner()
        
        // --- Step Counting Toggle (bidirectional sync) ---
        camSwitchStepCounting?.isChecked = useStepCounting
        camSwitchStepCounting?.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingToggle) return@setOnCheckedChangeListener
            useStepCounting = isChecked
            navigationManager.useStepCounting = isChecked
            // Sync nav page toggle
            isSyncingToggle = true
            navSwitchStepCounting?.isChecked = isChecked
            isSyncingToggle = false
            if (isChecked) {
                ttsManager.speakUiAnnouncement("Mode hitung langkah diaktifkan. Tekan tombol setiap melangkah.")
            } else {
                ttsManager.speakUiAnnouncement("Mode hitung langkah dinonaktifkan.")
            }
        }
        
        // --- Start Navigation Button ---
        camBtnStartNavigation?.setOnClickListener {
            provideHapticFeedback()
            startNavigation()
        }
        
        // --- Action Button (confirm step / count step) ---
        camBtnAction?.setOnClickListener {
            provideHapticFeedback()
            if (useStepCounting) {
                navigationManager.onUserStep()
            } else {
                navigationManager.confirmStepCompleted()
            }
        }
        
        // --- Stop Navigation Button ---
        camBtnStop?.setOnClickListener {
            provideHapticFeedback()
            stopNavigation()
        }
        
        // --- Describe Scene Button ---
        camBtnDescribe?.setOnClickListener {
            provideHapticFeedback()
            describeCurrentScene()
        }

        // --- Switch Camera Button ---
        camBtnSwitchCamera?.setOnClickListener {
            provideHapticFeedback()
            switchNavCameraLens()
        }
        
        // Set initial state
        syncCameraPageState()
    }

    private fun setupFloorSpinner() {
        val layers = MapDataLoader.getAvailableLayers(this)
        val floorDisplayNames = layers.map { it.displayName }.toMutableList()
        floorDisplayNames.add("➕ Impor Denah JSON Baru...")

        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, floorDisplayNames) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                view.contentDescription = getItem(position)
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent)
                val itemName = getItem(position) ?: ""
                view.contentDescription = itemName
                return view
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        navSpinnerFloor?.adapter = adapter

        val activeLayer = MapDataLoader.getActiveLayer(this)
        val activeIdx = layers.indexOfFirst { it.id == activeLayer.id }.coerceAtLeast(0)
        navSpinnerFloor?.setSelection(activeIdx)
        navSpinnerFloor?.contentDescription = "Lantai denah: ${layers[activeIdx].displayName}"

        navSpinnerFloor?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isSyncingFloorSpinner) return

                if (position >= layers.size) {
                    // "➕ Impor Denah JSON Baru..." dipilih
                    val curIdx = layers.indexOfFirst { it.id == MapDataLoader.getActiveLayerId(this@DirectionActivity) }.coerceAtLeast(0)
                    isSyncingFloorSpinner = true
                    navSpinnerFloor?.setSelection(curIdx)
                    isSyncingFloorSpinner = false
                    jsonPickerLauncher.launch("*/*")
                    return
                }

                val targetLayer = layers.getOrNull(position) ?: return
                if (targetLayer.id == MapDataLoader.getActiveLayerId(this@DirectionActivity)) return

                if (isNavigating) {
                    ttsManager.speak("Hentikan navigasi terlebih dahulu untuk berpindah lantai")
                    val curIdx = layers.indexOfFirst { it.id == MapDataLoader.getActiveLayerId(this@DirectionActivity) }.coerceAtLeast(0)
                    isSyncingFloorSpinner = true
                    navSpinnerFloor?.setSelection(curIdx)
                    isSyncingFloorSpinner = false
                    return
                }

                isSyncingFloorSpinner = true
                camSpinnerFloor?.setSelection(position)
                isSyncingFloorSpinner = false

                MapDataLoader.setActiveLayer(this@DirectionActivity, targetLayer.id)
                ttsManager.speakUiAnnouncement("Beralih ke ${targetLayer.floorName}")
                navSpinnerFloor?.contentDescription = "Lantai denah: ${targetLayer.displayName}"
                refreshRoomSpinners()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupCamFloorSpinner() {
        val layers = MapDataLoader.getAvailableLayers(this)
        val floorDisplayNames = layers.map { it.displayName }.toMutableList()
        floorDisplayNames.add("➕ Impor Denah JSON Baru...")

        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, floorDisplayNames) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                view.contentDescription = getItem(position)
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent)
                val itemName = getItem(position) ?: ""
                view.contentDescription = itemName
                return view
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        camSpinnerFloor?.adapter = adapter

        val activeLayer = MapDataLoader.getActiveLayer(this)
        val activeIdx = layers.indexOfFirst { it.id == activeLayer.id }.coerceAtLeast(0)
        camSpinnerFloor?.setSelection(activeIdx)
        camSpinnerFloor?.contentDescription = "Lantai denah: ${layers[activeIdx].displayName}"

        camSpinnerFloor?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isSyncingFloorSpinner) return

                if (position >= layers.size) {
                    // "➕ Impor Denah JSON Baru..." dipilih
                    val curIdx = layers.indexOfFirst { it.id == MapDataLoader.getActiveLayerId(this@DirectionActivity) }.coerceAtLeast(0)
                    isSyncingFloorSpinner = true
                    camSpinnerFloor?.setSelection(curIdx)
                    isSyncingFloorSpinner = false
                    jsonPickerLauncher.launch("*/*")
                    return
                }

                val targetLayer = layers.getOrNull(position) ?: return
                if (targetLayer.id == MapDataLoader.getActiveLayerId(this@DirectionActivity)) return

                if (isNavigating) {
                    ttsManager.speak("Hentikan navigasi terlebih dahulu untuk berpindah lantai")
                    val curIdx = layers.indexOfFirst { it.id == MapDataLoader.getActiveLayerId(this@DirectionActivity) }.coerceAtLeast(0)
                    isSyncingFloorSpinner = true
                    camSpinnerFloor?.setSelection(curIdx)
                    isSyncingFloorSpinner = false
                    return
                }

                isSyncingFloorSpinner = true
                navSpinnerFloor?.setSelection(position)
                isSyncingFloorSpinner = false

                MapDataLoader.setActiveLayer(this@DirectionActivity, targetLayer.id)
                ttsManager.speakUiAnnouncement("Beralih ke ${targetLayer.floorName}")
                camSpinnerFloor?.contentDescription = "Lantai denah: ${targetLayer.displayName}"
                refreshRoomSpinners()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun refreshRoomSpinners() {
        setupStartLocationSpinner()
        setupDestinationSpinner()
        setupCamStartLocationSpinner()
        setupCamDestinationSpinner()
    }
    
    private fun setupCamStartLocationSpinner() {
        val rooms = navigationManager.getAllRooms()
        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, rooms) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                view.contentDescription = getItem(position)
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent)
                val itemName = getItem(position) ?: ""
                view.contentDescription = itemName
                ViewCompat.setAccessibilityDelegate(view, object : AccessibilityDelegateCompat() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfoCompat
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = "android.widget.TextView"
                        info.roleDescription = ""
                        info.isCheckable = false
                        info.isChecked = false
                        info.contentDescription = itemName
                    }
                })
                return view
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        camSpinnerStartLocation?.adapter = adapter

        camSpinnerStartLocation?.let { spinner ->
            ViewCompat.setAccessibilityDelegate(spinner, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.roleDescription = ""
                }
            })
        }

        val navSelection = navSpinnerStartLocation?.selectedItemPosition ?: 0
        if (navSelection >= 0 && navSelection < rooms.size) {
            camSpinnerStartLocation?.setSelection(navSelection)
        }

        camSpinnerStartLocation?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isSyncingStartSpinner) return
                isSyncingStartSpinner = true
                navSpinnerStartLocation?.setSelection(position)
                isSyncingStartSpinner = false

                val selectedRoom = rooms[position]
                camSpinnerStartLocation?.contentDescription = "Titik awal: $selectedRoom"
                navCurrentRoom?.text = "Lokasi Awal: $selectedRoom"
                camTvCurrentRoom?.text = "Lokasi Awal: $selectedRoom"

                navigationManager.setStartingRoom(selectedRoom)

                if (!isNavigating) {
                    ttsManager.speakUiAnnouncement("Titik awal dipilih: $selectedRoom.")
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        if (rooms.isNotEmpty()) {
            val initIdx = navSpinnerStartLocation?.selectedItemPosition ?: 0
            camSpinnerStartLocation?.contentDescription = "Titik awal: ${rooms.getOrElse(initIdx) { rooms[0] }}"
        }
    }

    private fun setupStartLocationSpinner() {
        val rooms = navigationManager.getAllRooms()
        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, rooms) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                view.contentDescription = getItem(position)
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent)
                val itemName = getItem(position) ?: ""
                view.contentDescription = itemName
                ViewCompat.setAccessibilityDelegate(view, object : AccessibilityDelegateCompat() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfoCompat
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = "android.widget.TextView"
                        info.roleDescription = ""
                        info.isCheckable = false
                        info.isChecked = false
                        info.contentDescription = itemName
                    }
                })
                return view
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        navSpinnerStartLocation?.adapter = adapter

        navSpinnerStartLocation?.let { spinner ->
            ViewCompat.setAccessibilityDelegate(spinner, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.roleDescription = ""
                }
            })
        }

        navSpinnerStartLocation?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isSyncingStartSpinner) return
                isSyncingStartSpinner = true
                camSpinnerStartLocation?.setSelection(position)
                isSyncingStartSpinner = false

                val selectedRoom = rooms[position]
                navSpinnerStartLocation?.contentDescription = "Titik awal: $selectedRoom"
                navCurrentRoom?.text = "Lokasi Awal: $selectedRoom"
                camTvCurrentRoom?.text = "Lokasi Awal: $selectedRoom"

                navigationManager.setStartingRoom(selectedRoom)

                if (!isNavigating) {
                    ttsManager.speakUiAnnouncement("Titik awal dipilih: $selectedRoom.")
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        if (rooms.isNotEmpty()) {
            navSpinnerStartLocation?.contentDescription = "Titik awal: ${rooms[0]}"
            navCurrentRoom?.text = "Lokasi Awal: ${rooms[0]}"
            navigationManager.setStartingRoom(rooms[0])
        }
    }

    private fun setupCamDestinationSpinner() {
        val rooms = navigationManager.getAllRooms()
        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, rooms) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                // TalkBack: set contentDescription hanya nama item
                view.contentDescription = getItem(position)
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent)
                val itemName = getItem(position) ?: ""
                view.contentDescription = itemName
                // Fix TalkBack: hapus role "radio button" dan status checked dari CheckedTextView
                ViewCompat.setAccessibilityDelegate(view, object : AccessibilityDelegateCompat() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfoCompat
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = "android.widget.TextView"  // ubah dari CheckedTextView → hapus "radio button"
                        info.roleDescription = ""        // hapus role tambahan
                        info.isCheckable = false         // hapus "checked/non check"
                        info.isChecked = false
                        info.contentDescription = itemName  // hanya nama ruangan
                    }
                })
                return view
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        camSpinnerDestination?.adapter = adapter

        // TalkBack fix: hilangkan "Dropdown" / "Tombol dropdown" dari output suara
        camSpinnerDestination?.let { spinner ->
            ViewCompat.setAccessibilityDelegate(spinner, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    // Kosongkan roleDescription agar TalkBack tidak sebut "Dropdown"
                    info.roleDescription = ""
                }
            })
        }

        // Sync initial selection dengan nav page (default to index 1 if rooms > 1)
        val defaultIdx = if (rooms.size > 1) 1 else 0
        val navSelection = navSpinnerDestination?.selectedItemPosition ?: defaultIdx
        if (navSelection >= 0 && navSelection < rooms.size) {
            camSpinnerDestination?.setSelection(navSelection)
        }

        camSpinnerDestination?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isSyncingSpinner) return
                // Sync selection ke nav page spinner
                isSyncingSpinner = true
                navSpinnerDestination?.setSelection(position)
                isSyncingSpinner = false

                val selectedRoom = rooms[position]
                // Update contentDescription Spinner agar TalkBack hanya baca nama lokasi
                camSpinnerDestination?.contentDescription = selectedRoom

                if (!isNavigating) {
                    ttsManager.speakUiAnnouncement("Tujuan dipilih: $selectedRoom. Tekan tombol Mulai Navigasi untuk memulai.")
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Set initial contentDescription
        if (rooms.isNotEmpty()) {
            val initIdx = navSpinnerDestination?.selectedItemPosition ?: defaultIdx
            camSpinnerDestination?.contentDescription = rooms.getOrElse(initIdx) { rooms[0] }
        }
    }

    private fun setupDestinationSpinner() {
        val rooms = navigationManager.getAllRooms()
        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, rooms) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                // TalkBack: set contentDescription hanya nama item, bukan label tambahan
                view.contentDescription = getItem(position)
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent)
                val itemName = getItem(position) ?: ""
                view.contentDescription = itemName
                // Fix TalkBack: hapus role "radio button" dan status checked dari CheckedTextView
                ViewCompat.setAccessibilityDelegate(view, object : AccessibilityDelegateCompat() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfoCompat
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = "android.widget.TextView"  // ubah dari CheckedTextView → hapus "radio button"
                        info.roleDescription = ""        // hapus role tambahan
                        info.isCheckable = false         // hapus "checked/non check"
                        info.isChecked = false
                        info.contentDescription = itemName  // hanya nama ruangan
                    }
                })
                return view
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        navSpinnerDestination?.adapter = adapter

        // TalkBack fix: hilangkan "Dropdown" / "Tombol dropdown" dari output suara
        // Gunakan ViewCompat roleDescription kosong agar TalkBack hanya baca contentDescription
        navSpinnerDestination?.let { spinner ->
            ViewCompat.setAccessibilityDelegate(spinner, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    // Kosongkan roleDescription agar TalkBack tidak sebut "Dropdown"
                    info.roleDescription = ""
                    // contentDescription sudah berisi nama lokasi terpilih
                }
            })
        }

        // Set default selection to index 1 so start and destination differ initially
        if (rooms.size > 1) {
            navSpinnerDestination?.setSelection(1)
        }

        navSpinnerDestination?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isSyncingSpinner) return
                // Sync selection ke camera page spinner
                isSyncingSpinner = true
                camSpinnerDestination?.setSelection(position)
                isSyncingSpinner = false

                val selectedRoom = rooms[position]
                // Update contentDescription Spinner agar TalkBack hanya baca tujuan + nama lokasi
                navSpinnerDestination?.contentDescription = "Tujuan, $selectedRoom"

                if (!isNavigating) {
                    ttsManager.speakUiAnnouncement("Tujuan dipilih: $selectedRoom. Tekan tombol Mulai Navigasi untuk memulai.")
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Set initial contentDescription
        if (rooms.size > 1) {
            navSpinnerDestination?.contentDescription = "Tujuan, ${rooms[1]}"
        } else if (rooms.isNotEmpty()) {
            navSpinnerDestination?.contentDescription = "Tujuan, ${rooms[0]}"
        }
    }

    // =========================================================================
    // Camera AI Logic
    // =========================================================================
    
    private fun checkCameraPermissionAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) 
            == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST_CODE
            )
        }
    }
    
    private fun startCamera() {
        if (isCameraActive) return
        val preview = camPreviewView ?: return
        
        Log.d(TAG, "Starting camera for nav+camera page")
        
        // Initialize separate TTS for object detection (won't interrupt navigation TTS)
        if (cameraTtsManager == null) {
            cameraTtsManager = TTSManager(this)
        }
        
        // Initialize YOLO detector
        if (objectDetectorHelper == null) {
            objectDetectorHelper = YoloDetectorHelper(
                context = this,
                onDetectionResult = { detectionResults ->
                    runOnUiThread {
                        handleDetectionResult(detectionResults)
                    }
                },
                onError = { e ->
                    Log.e(TAG, "Detection error", e)
                    runOnUiThread {
                        camTvObjectName?.visibility = View.GONE
                    }
                }
            )
        }
        
        // Initialize Camera Manager
        cameraManager = CameraManager(
            context = this,
            lifecycleOwner = this,
            previewView = preview,
            initialLensFacing = if (useFrontCamera) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
        )
        updateCamSwitchButtonAccessibility(useFrontCamera)
        
        cameraManager?.startCamera(
            onAnalyze = { imageProxy -> processImageProxy(imageProxy) },
            onStarted = { isFront ->
                useFrontCamera = isFront
                updateCamSwitchButtonAccessibility(isFront)
            },
            onError = { e ->
                Log.e(TAG, "Camera error", e)
                runOnUiThread {
                    ttsManager.speak("Gagal memulai kamera")
                }
            }
        )
        
        isCameraActive = true
        ttsManager.speakUiAnnouncement("Kamera AI aktif. Geser kanan untuk kembali ke navigasi.")
    }
    
    private fun stopCamera() {
        if (!isCameraActive) return
        Log.d(TAG, "Stopping camera")
        cameraManager?.shutdown()
        cameraManager = null
        isCameraActive = false
        camDetectionOverlay?.setImageBitmap(null)
        camTvObjectName?.visibility = View.GONE
    }
    
    private fun describeCurrentScene() {
        if (isProcessingDescription) return

        val helper = geminiHelper ?: return
        if (!helper.isConfigured()) {
            Toast.makeText(this, "API Key belum dikonfigurasi", Toast.LENGTH_LONG).show()
            ttsManager.speak("API Key belum dikonfigurasi")
            return
        }

        val bitmap = lastBitmap
        if (bitmap == null) {
            Toast.makeText(this, "Kamera belum siap", Toast.LENGTH_SHORT).show()
            return
        }

        isProcessingDescription = true
        camBtnDescribe?.isEnabled = false
        camBtnDescribe?.text = ""
        camProgressDescribe?.visibility = View.VISIBLE

        ttsManager.speak("Sedang memproses, mohon tunggu")

        // Inisialisasi ToneGenerator di class field — akan di-release di onDestroy
        if (descLoadingToneGenerator == null) {
            descLoadingToneGenerator = try {
                ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create describe ToneGenerator", e)
                null
            }
        }

        descLoadingSoundJob = lifecycleScope.launch(Dispatchers.IO) {
            delay(2000)
            while (isProcessingDescription) {
                descLoadingToneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                delay(300)
                descLoadingToneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                delay(300)
                descLoadingToneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                delay(2000)
            }
        }

        lifecycleScope.launch(Dispatchers.Main) {
            val description = helper.describeImage(bitmap)

            descLoadingSoundJob?.cancel()
            descLoadingSoundJob = null
            isProcessingDescription = false

            camProgressDescribe?.visibility = View.GONE
            camBtnDescribe?.isEnabled = true
            camBtnDescribe?.text = "Jelaskan"

            ttsManager.speak(description)

            camTvObjectName?.text = description
            camTvObjectName?.visibility = View.VISIBLE
        }
    }
    
    private fun processImageProxy(imageProxy: ImageProxy) {
        frameSkipCounter++
        if (frameSkipCounter < frameSkipInterval) {
            imageProxy.close()
            return
        }
        frameSkipCounter = 0
        
        val bitmap = CameraManager.imageProxyToBitmap(imageProxy)
        imageProxy.close()
        
        if (bitmap != null) {
            // Cache for Gemini description
            lastBitmap = bitmap

            analysisImageWidth = bitmap.width
            analysisImageHeight = bitmap.height
            objectDetectorHelper?.detectObjects(bitmap)
        }
    }
    
    private fun handleDetectionResult(detectionResults: List<YoloDetectorHelper.DetectionResult>) {
        if (detectionResults.isEmpty()) {
            camTvObjectName?.visibility = View.GONE
            camDetectionOverlay?.setImageBitmap(null)
            return
        }

        // Translate labels
        val translatedResults = detectionResults.map { det ->
            val indonesianLabel = objectDetectorHelper?.translateLabel(det.label) ?: det.label
            YoloDetectorHelper.DetectionResult(
                label = indonesianLabel,
                confidence = det.confidence,
                boundingBox = det.boundingBox
            )
        }

        drawBoundingBoxes(translatedResults)

        // Don't speak interruptions if we are describing the scene
        if (isProcessingDescription) return

        val bestLabelPair = objectDetectorHelper?.getBestLabel(detectionResults)
        
        if (bestLabelPair != null) {
            val (englishLabel, confidence) = bestLabelPair
            val indonesianLabel = objectDetectorHelper?.translateLabel(englishLabel) ?: englishLabel
            val confidencePercent = (confidence * 100).toInt()

            camTvObjectName?.text = "$indonesianLabel ($confidencePercent%)"
            camTvObjectName?.visibility = View.VISIBLE

            // Use speakDetection: won't interrupt if nav TTS or previous detection is speaking
            if (confidence >= 0.50f) {
                cameraTtsManager?.speakDetection(indonesianLabel)
            }
        } else {
            camTvObjectName?.visibility = View.GONE
        }
    }
    
    private fun switchNavCameraLens(targetFront: Boolean? = null, fromVoiceCommand: Boolean = false) {
        val manager = cameraManager
        if (manager == null) {
            Toast.makeText(this, "Kamera belum siap", Toast.LENGTH_SHORT).show()
            return
        }

        val notifyUser: (String) -> Unit = { message ->
            if (fromVoiceCommand) ttsManager.speak(message) else ttsManager.speakUiAnnouncement(message)
        }

        manager.requestSwitch(
            targetFront = targetFront,
            onAlreadyActive = { currentFront ->
                notifyUser(getString(if (currentFront) R.string.front_camera_active else R.string.back_camera_active))
            },
            onSwitched = { isFront ->
                useFrontCamera = isFront
                lastBitmap = null
                frameSkipCounter = frameSkipInterval
                camDetectionOverlay?.setImageBitmap(null)
                camTvObjectName?.visibility = View.GONE
                updateCamSwitchButtonAccessibility(isFront)

                camBtnSwitchCamera?.let { btn ->
                    FluidMotion.springProperty(
                        btn,
                        DynamicAnimation.ROTATION,
                        btn.rotation + 180f,
                        FluidMotion.DAMPING_MOMENTUM,
                        FluidMotion.STIFFNESS_DEFAULT
                    )
                }

                val statusText = getString(if (isFront) R.string.front_camera_active else R.string.back_camera_active)
                Toast.makeText(this, statusText, Toast.LENGTH_SHORT).show()
                notifyUser(statusText)
            },
            onError = {
                val unavailableText = getString(R.string.switch_camera_unavailable)
                Toast.makeText(this, unavailableText, Toast.LENGTH_SHORT).show()
                notifyUser(unavailableText)
            }
        )
    }

    private fun updateCamSwitchButtonAccessibility(isFront: Boolean) {
        camBtnSwitchCamera?.contentDescription = getString(
            if (isFront) R.string.switch_to_back_camera else R.string.switch_to_front_camera
        )
    }

    private fun drawBoundingBoxes(detections: List<YoloDetectorHelper.DetectionResult>) {
        val overlay = camDetectionOverlay ?: return
        CameraManager.drawDetectionOverlay(
            overlay = overlay,
            detections = detections,
            imageWidth = analysisImageWidth,
            imageHeight = analysisImageHeight,
            mirrorHorizontally = cameraManager?.isFrontCamera() == true,
            boxPaint = boxPaint,
            labelBgPaint = labelBgPaint,
            textPaint = textPaint,
            boxColors = boxColors
        )
    }

    // =========================================================================
    // Permissions
    // =========================================================================

    private fun checkPermissions() {
        val permissions = mutableListOf<String>()
        
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN)
            != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        
        if (permissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, permissions.toTypedArray(), PERMISSION_REQUEST_CODE)
        } else {
            startPassiveDetection()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            PERMISSION_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                    startPassiveDetection()
                    ttsManager.speakUiAnnouncement("Izin diberikan. Mendeteksi lokasi. Silakan pilih tujuan dan tekan Mulai Navigasi.")
                } else {
                    ttsManager.speak("Izin diperlukan untuk navigasi")
                }
            }
            CAMERA_PERMISSION_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    startCamera()
                } else {
                    ttsManager.speak("Izin kamera diperlukan untuk fitur Kamera AI")
                }
            }
        }
    }

    // =========================================================================
    // Navigation Control
    // =========================================================================

    private fun startPassiveDetection() {
        bleScanner.startScan()
        compassManager.start()
        navigationManager.startPassiveDetection()
        Log.d(TAG, "Passive BLE detection + compass started")
    }

    private fun startNavigation() {
        if (!compassManager.isCompassAvailable()) {
            ttsManager.speak("Kompas tidak tersedia di perangkat ini")
            navTvStatus?.text = "Kompas tidak tersedia"
            return
        }

        // Read start location and destination from whichever page is currently active
        val selectedStart = if (currentPage == PAGE_CAMERA) {
            camSpinnerStartLocation?.selectedItem as? String
        } else {
            navSpinnerStartLocation?.selectedItem as? String
        }
        val selectedRoom = if (currentPage == PAGE_CAMERA) {
            camSpinnerDestination?.selectedItem as? String
        } else {
            navSpinnerDestination?.selectedItem as? String
        }

        if (selectedStart.isNullOrBlank()) {
            ttsManager.speak("Pilih titik awal terlebih dahulu")
            return
        }

        if (selectedRoom.isNullOrBlank()) {
            ttsManager.speak("Pilih tujuan terlebih dahulu")
            return
        }

        if (selectedStart == selectedRoom) {
            ttsManager.speak("Titik awal dan tujuan tidak boleh sama. Silakan pilih tujuan berbeda.")
            return
        }
        
        compassManager.resetGyroZero()
        isNavigating = true
        navigationManager.start()
        updateUIState(true)
        syncCameraPageState()
        
        navigationManager.setStartingRoom(selectedStart)
        navigationManager.setDestination(selectedRoom)
    }

    private fun stopNavigation() {
        isNavigating = false
        compassManager.unlockGyroTracking()
        navigationManager.stopNavigation()
        stopTungLoop()
        stopWrongDirectionVibration()
        vibrator?.cancel()
        lastFeedbackState = STATE_NONE
        updateUIState(false)
        syncCameraPageState()
        ttsManager.speakUiAnnouncement("Navigasi dihentikan. Deteksi lokasi tetap aktif.")
    }

    private fun updateUIState(navigating: Boolean) {
        // Navigation page UI
        navBtnStartNavigation?.visibility = if (navigating) View.GONE else View.VISIBLE
        navSpinnerFloor?.isEnabled = !navigating
        navSpinnerStartLocation?.isEnabled = !navigating
        navSpinnerDestination?.isEnabled = !navigating
        navStepCountingToggle?.visibility = if (navigating) View.GONE else View.VISIBLE
        navCardStep?.visibility = if (navigating) View.VISIBLE else View.GONE
        
        if (navigating) {
            if (useStepCounting) {
                navBtnCountStep?.visibility = View.VISIBLE
                navBtnConfirmStep?.visibility = View.GONE
                navTvStepCounter?.visibility = View.VISIBLE
                navTvStepCounter?.text = "Langkah: 0 / 0"
            } else {
                navBtnConfirmStep?.visibility = View.VISIBLE
                navBtnConfirmStep?.text = "Lanjut\nLangkah Berikutnya"
                navBtnConfirmStep?.isEnabled = true
                navBtnCountStep?.visibility = View.GONE
                navTvStepCounter?.visibility = View.GONE
            }
            applyNavigatingTalkBackMode(true)
            val focusTarget = if (useStepCounting) navBtnCountStep else navBtnConfirmStep
            focusTarget?.post {
                focusTarget.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
            }
        } else {
            navBtnConfirmStep?.visibility = View.GONE
            navBtnCountStep?.visibility = View.GONE
            navTvStepCounter?.visibility = View.GONE
            applyNavigatingTalkBackMode(false)
        }
    }

    /**
     * During active navigating mode, limit TalkBack focus strictly to the two
     * primary navigation control buttons ("Lanjut Langkah" and "Hentikan Navigasi").
     * Outside navigating mode, restore normal TalkBack accessibility.
     */
    private fun applyNavigatingTalkBackMode(navigating: Boolean) {
        val nonActionMode = if (navigating) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        val singleControlMode = if (navigating) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }

        // Page 0 (Navigation)
        navCardRouteConfig?.importantForAccessibility = nonActionMode
        navCardStep?.importantForAccessibility = nonActionMode
        navCardBeaconSignal?.importantForAccessibility = nonActionMode
        navBtnConfirmStep?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        navBtnCountStep?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        navBtnStop?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES

        // Page 1 (Camera)
        camNavOverlay?.importantForAccessibility = nonActionMode
        camBtnDescribe?.importantForAccessibility = singleControlMode
        camBtnSwitchCamera?.importantForAccessibility = singleControlMode
        btnWakeWord?.importantForAccessibility = if (navigating) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        camBtnAction?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        camBtnStop?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    
    /** Sync the camera page buttons/text with current navigation state */
    private fun syncCameraPageState() {
        if (isNavigating) {
            // Hide pre-navigation controls
            camSpinnerFloor?.isEnabled = false
            camSpinnerStartLocation?.isEnabled = false
            camSpinnerDestination?.isEnabled = false
            camLlStepCountingToggle?.visibility = View.GONE
            camBtnStartNavigation?.visibility = View.GONE
            
            // Show navigation info & action buttons
            camNavInfoPanel?.visibility = View.VISIBLE
            camBtnAction?.visibility = View.VISIBLE
            camBtnAction?.isEnabled = true
            camBtnStop?.visibility = View.VISIBLE
            
            if (useStepCounting) {
                camBtnAction?.text = "Langkah\nKetuk setiap melangkah"
                camTvStepCounter?.visibility = View.VISIBLE
            } else {
                camBtnAction?.text = "Lanjut\nLangkah Berikutnya"
                camTvStepCounter?.visibility = View.GONE
            }
            
            camTvStepProgress?.text = navTvStepProgress?.text ?: "Navigasi aktif"
            applyNavigatingTalkBackMode(true)
        } else {
            // Show pre-navigation controls
            camSpinnerFloor?.isEnabled = true
            camSpinnerStartLocation?.isEnabled = true
            camSpinnerDestination?.isEnabled = true
            camLlStepCountingToggle?.visibility = View.VISIBLE
            camBtnStartNavigation?.visibility = View.VISIBLE
            
            // Hide navigation info & action buttons
            camNavInfoPanel?.visibility = View.GONE
            camBtnAction?.visibility = View.GONE
            camBtnStop?.visibility = View.GONE
            camTvStepProgress?.text = "Navigasi belum dimulai"
            camTvStepCounter?.visibility = View.GONE
            applyNavigatingTalkBackMode(false)
        }
    }

    // =========================================================================
    // CompassManager.Callback
    // =========================================================================
    
    override fun onHeadingChanged(heading: Float) {
        runOnUiThread {
            val directionName = compassManager.getDirectionName(heading)
            val gyroTag = if (compassManager.isGyroLocked()) " 🎮" else ""
            val headingText = "${heading.roundToInt()}° ($directionName$gyroTag)"
            
            // Update both pages
            navTvCurrentHeading?.text = headingText
            navIvCompassArrow?.let { FluidMotion.springRotationShortestPath(it, -heading) }
            camTvHeading?.text = headingText
        }
        
        navigationManager.onHeadingChanged(heading)
    }

    // =========================================================================
    // IndoorNavigationManager.Callback
    // =========================================================================
    
    override fun onRoomChanged(roomName: String) {
        runOnUiThread {
            navCurrentRoom?.text = "Lokasi Awal: $roomName"
            navCurrentRoom?.contentDescription = "Lokasi awal: $roomName"
            camTvCurrentRoom?.text = "Lokasi Awal: $roomName"

            if (!isNavigating) {
                val rooms = navigationManager.getAllRooms()
                val idx = rooms.indexOf(roomName)
                if (idx >= 0) {
                    if (navSpinnerStartLocation?.selectedItemPosition != idx) {
                        isSyncingStartSpinner = true
                        navSpinnerStartLocation?.setSelection(idx)
                        navSpinnerStartLocation?.contentDescription = "Titik awal: $roomName"
                        isSyncingStartSpinner = false
                    }
                    if (camSpinnerStartLocation?.selectedItemPosition != idx) {
                        isSyncingStartSpinner = true
                        camSpinnerStartLocation?.setSelection(idx)
                        camSpinnerStartLocation?.contentDescription = "Titik awal: $roomName"
                        isSyncingStartSpinner = false
                    }
                }
            }
        }
    }

    override fun onDestinationReached(roomName: String) {
        compassManager.unlockGyroTracking()
        stopWrongDirectionVibration()
        runOnUiThread {
            navTvStatus?.text = "✓ Sampai di $roomName!"
            navTvStatus?.setTextColor(0xFF81C784.toInt())  // hijau terang di atas glass gelap
            navBtnConfirmStep?.text = "SAMPAI!\n$roomName"
            navBtnConfirmStep?.isEnabled = false
            
            // Camera page
            camTvStatus?.text = "✓ Sampai di $roomName!"
        }
    }

    override fun onHeadingUpdated(currentHeading: Float, targetHeading: Float) {
        runOnUiThread {
            if (targetHeading >= 0) {
                val targetDir = compassManager.getDirectionName(targetHeading)
                val targetText = "Target: ${targetHeading.roundToInt()}° ($targetDir)"
                
                navTvTargetHeading?.text = targetText
                navTvTargetHeading?.visibility = View.VISIBLE
                
                camTvTargetHeading?.text = "→ ${targetHeading.roundToInt()}° ($targetDir)"
                camTvTargetHeading?.visibility = View.VISIBLE
                
                val diff = compassManager.calculateHeadingDiff(currentHeading, targetHeading)
                updateAlignmentIndicator(diff)
                provideDirectionFeedback(diff)

                // Jika arah melenceng keluar dari batas toleransi (> 15°), langsung perbarui status teks menjadi arah belokan
                val absDiff = abs(diff)
                if (absDiff > CompassManager.HEADING_TOLERANCE) {
                    if (navTvStatus?.text?.startsWith("✓") == true) {
                        val turnGuidance = if (diff > 0) "Putar ke kanan ${diff.roundToInt()}°" else "Putar ke kiri ${absDiff.roundToInt()}°"
                        navTvStatus?.text = turnGuidance
                        navTvStatus?.setTextColor(0xFFFFCC80.toInt())
                        camTvStatus?.text = turnGuidance
                    }
                }
            } else {
                stopWrongDirectionVibration()
                navTvTargetHeading?.visibility = View.GONE
                camTvTargetHeading?.visibility = View.GONE
                lastFeedbackState = STATE_NONE
            }
        }
    }

    override fun onStepChanged(stepNum: Int, totalSteps: Int, targetHeading: Float, instruction: String) {
        runOnUiThread {
            val stepText = "Langkah $stepNum dari $totalSteps"
            val targetDir = compassManager.getDirectionName(targetHeading)
            val instrText = "$instruction\nTarget: ${targetHeading.roundToInt()}° ($targetDir)"
            val targetText = "→ ${targetHeading.roundToInt()}° ($targetDir)"
            
            // Navigation page
            navTvStepProgress?.text = stepText
            navTvInstruction?.text = instrText
            navTvTargetHeading?.text = targetText
            navTvTargetHeading?.visibility = View.VISIBLE
            
            // Camera page
            camTvStepProgress?.text = stepText
            camTvTargetHeading?.text = targetText
            camTvTargetHeading?.visibility = View.VISIBLE
            
            val isLastStep = stepNum == totalSteps
            if (useStepCounting) {
                navBtnCountStep?.isEnabled = true
                navBtnCountStep?.text = "LANGKAH\nTekan setiap melangkah"
                navTvStepCounter?.visibility = View.VISIBLE
                
                camBtnAction?.isEnabled = true
                camBtnAction?.text = "LANGKAH\nTekan setiap melangkah"
                camTvStepCounter?.visibility = View.VISIBLE
            } else {
                if (isLastStep) {
                    navBtnConfirmStep?.text = "SAMPAI DI TUJUAN\nTekan setelah tiba"
                    camBtnAction?.text = "SAMPAI DI TUJUAN\nTekan setelah tiba"
                } else {
                    navBtnConfirmStep?.text = "LANJUT\nLangkah ${stepNum + 1}"
                    camBtnAction?.text = "LANJUT\nLangkah ${stepNum + 1}"
                }
            }
            
            navBtnConfirmStep?.isEnabled = true
            camBtnAction?.isEnabled = true
        }
    }

    override fun onAlignmentGuidance(guidance: String, degreesRemaining: Float) {
        runOnUiThread {
            navTvStatus?.text = guidance
            navTvStatus?.setTextColor(0xFFFFCC80.toInt())  // oranye terang di atas glass gelap
            
            camTvStatus?.text = guidance
        }
    }

    override fun onAlignmentComplete(instruction: String) {
        compassManager.lockGyroTracking()
        val isLocked = compassManager.isGyroLocked()
        val statusMsg = if (isLocked) "✓ Arah sudah benar (Gyro Terkunci)" else "✓ Arah sudah benar"
        runOnUiThread {
            navTvStatus?.text = statusMsg
            navTvStatus?.setTextColor(0xFF81C784.toInt())  // hijau terang di atas glass gelap
            navBtnConfirmStep?.isEnabled = true
            camTvStatus?.text = statusMsg

            // Set callback untuk mulai tung SETELAH TTS selesai
            // Callback berjalan di background thread, jadi harus runOnUiThread + cek state
            if (!isTungLoopActive) {
                ttsManager.setOneShotOnDone {
                    runOnUiThread {
                        // Hanya start tung jika arah MASIH benar saat TTS selesai
                        if (lastFeedbackState == STATE_EXACT) {
                            startTungLoop()
                        }
                    }
                }
            }
        }
    }

    override fun onNavigationComplete() {
        compassManager.unlockGyroTracking()
        stopWrongDirectionVibration()
        runOnUiThread {
            navTvStatus?.text = "✓ Navigasi selesai!"
            navTvStatus?.setTextColor(0xFF81C784.toInt())  // hijau terang di atas glass gelap
            navBtnConfirmStep?.isEnabled = false
            navBtnConfirmStep?.text = "SELESAI"
            navBtnCountStep?.isEnabled = false
            navBtnCountStep?.text = "SELESAI"
            
            camTvStatus?.text = "✓ Navigasi selesai!"
            camBtnAction?.isEnabled = false
            camBtnAction?.text = "SELESAI"
            
            provideHapticFeedback()
            provideHapticFeedback()
            
            // Auto stop navigation after 3 seconds to let TTS finish
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (!isFinishing && !isDestroyed) {
                    stopNavigation()
                }
            }, 3000L)
        }
    }

    override fun onStepCountUpdated(currentStep: Int, targetStep: Int) {
        runOnUiThread {
            val remaining = (targetStep - currentStep).coerceAtLeast(0)
            val counterText = "Langkah: $currentStep / $targetStep (sisa $remaining)"
            
            // Navigation page
            navTvStepCounter?.text = counterText
            if (remaining > 0) {
                navBtnCountStep?.text = "LANGKAH\n$currentStep / $targetStep"
            } else {
                navBtnCountStep?.text = "SELESAI!\nLanjut otomatis..."
                navBtnCountStep?.isEnabled = false
            }
            
            // Camera page
            camTvStepCounter?.text = counterText
            if (remaining > 0) {
                camBtnAction?.text = "LANGKAH\n$currentStep / $targetStep"
            } else {
                camBtnAction?.text = "SELESAI!\nLanjut otomatis..."
                camBtnAction?.isEnabled = false
            }
            
            val progressPercent = if (targetStep > 0) currentStep * 100 / targetStep else 0
            val color = when {
                progressPercent >= 100 -> R.color.status_success
                progressPercent >= 75 -> R.color.status_warning
                else -> R.color.primary
            }
            val colorValue = ContextCompat.getColor(this, color)
            navTvStepCounter?.setTextColor(colorValue)
            camTvStepCounter?.setTextColor(colorValue)
        }
    }

    // =========================================================================
    // Alignment & Feedback
    // =========================================================================

    private fun updateAlignmentIndicator(diff: Float) {
        val absDiff = abs(diff)
        val progress = ((180 - absDiff) / 180 * 100).toInt().coerceIn(0, 100)
        
        navProgressAlignment?.progress = progress
        camProgressAlignment?.progress = progress
        
        val color = when {
            absDiff <= CompassManager.HEADING_TOLERANCE -> R.color.status_success
            absDiff <= 45 -> R.color.status_warning
            else -> R.color.status_error
        }
        val tintList = ContextCompat.getColorStateList(this, color)
        navProgressAlignment?.progressTintList = tintList
        camProgressAlignment?.progressTintList = tintList
    }
    
    // Handler-based loop "tung tung tung" — reliable di main thread untuk ToneGenerator
    private val tungHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var isTungLoopActive = false
    private var tungBeat = 0

    private fun startWrongDirectionVibration() {
        if (isWrongDirectionVibrating) return
        isWrongDirectionVibrating = true
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // Waveform berulang tanpa henti (repeat = 0): Getar 250ms, jeda mikro 70ms
                val timings = longArrayOf(0, 250, 70)
                val amplitudes = intArrayOf(0, VibrationEffect.DEFAULT_AMPLITUDE, 0)
                vibrator?.vibrate(VibrationEffect.createWaveform(timings, amplitudes, 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(longArrayOf(0, 250, 70), 0)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start continuous wrong-direction vibration", e)
        }
    }

    private fun stopWrongDirectionVibration() {
        if (!isWrongDirectionVibrating && lastFeedbackState != STATE_OFF) {
            vibrator?.cancel()
            return
        }
        isWrongDirectionVibrating = false
        try {
            vibrator?.cancel()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to cancel vibration", e)
        }
    }

    private fun provideDirectionFeedback(diff: Float) {
        if (!isNavigating) {
            stopWrongDirectionVibration()
            return
        }

        val absDiff = abs(diff)

        if (absDiff <= CompassManager.HEADING_TOLERANCE) {
            // ✅ Arah SUDAH BENAR (<= 15°): Hentikan getaran seketika!
            if (isWrongDirectionVibrating || lastFeedbackState != STATE_EXACT) {
                stopWrongDirectionVibration()
                lastFeedbackState = STATE_EXACT
            }
        } else {
            // ❌ Arah SALAH (> 15°): Hentikan nada tung dan bergetar terus-menerus tanpa berhenti
            if (isTungLoopActive) stopTungLoop()
            if (!isWrongDirectionVibrating || lastFeedbackState != STATE_OFF) {
                startWrongDirectionVibration()
                lastFeedbackState = STATE_OFF
            }
        }
    }

    /** Loop "tung tung tung" menggunakan single self-referencing Runnable — paling reliable */
    private val tungRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!isTungLoopActive) return
            toneGenerator?.startTone(ToneGenerator.TONE_DTMF_0, 160)
            tungBeat = (tungBeat + 1) % 3
            val nextDelay = if (tungBeat == 0) 1000L else 420L
            tungHandler.postDelayed(this, nextDelay)  // 'this' = Runnable ini sendiri
        }
    }

    /** Mulai loop "tung" — dipanggil setelah TTS "Arah Sudah Benar" selesai */
    private fun startTungLoop() {
        if (isTungLoopActive) return
        isTungLoopActive = true
        tungBeat = 0
        // Pause mic voice command agar tidak mengganggu suara tung
        voiceCommandManager?.pauseForTTS()
        tungHandler.post(tungRunnable)
    }

    /** Hentikan loop "tung" */
    private fun stopTungLoop() {
        isTungLoopActive = false
        tungHandler.removeCallbacks(tungRunnable)
        toneGenerator?.stopTone()
        // Resume mic voice command setelah tung berhenti
        voiceCommandManager?.resumeAfterTTS()
    }


    
    private fun provideHapticFeedback() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(100)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Haptic feedback failed", e)
        }
    }

    // =========================================================================
    // Beacon Detection
    // =========================================================================

    override fun onBeaconDetected(beaconId: String, uuid: String, major: Int, minor: Int, rssi: Int, txPower: Int) {
        if (!BeaconRoomMapper.isBeaconRegistered(major, minor)) return
        val alreadyDetected = detectedBeacons.containsKey(beaconId)
        val limitMeters = if (alreadyDetected) 6.0 else DistanceCalculator.MAX_DETECTION_DISTANCE_METERS
        if (!DistanceCalculator.isWithinDetectionRange(rssi, txPower, limitMeters)) {
            if (alreadyDetected && detectedBeacons.remove(beaconId) != null) {
                runOnUiThread { updateBeaconSignalUI() }
            }
            return
        }
        
        val actualRoomName = getRoomNameForBeacon(major, minor)
        detectedBeacons[beaconId] = BeaconSignal(actualRoomName, rssi, major, minor)
        navigationManager.onBeaconDetected(major, minor, rssi)
        
        runOnUiThread {
            updateBeaconSignalUI()
        }
    }
    
    private fun getRoomNameForBeacon(major: Int, minor: Int): String {
        return BeaconRoomMapper.getDisplayNameForBeacon(major, minor)
    }

    override fun onBeaconLost(beaconId: String) {
        detectedBeacons.remove(beaconId)
        runOnUiThread {
            updateBeaconSignalUI()
        }
    }

    override fun onScanError(error: String) {
        runOnUiThread {
            navTvNoBeacons?.text = "Error: $error"
            navTvNoBeacons?.visibility = View.VISIBLE
        }
    }
    
    private fun updateBeaconSignalUI() {
        val sortedBeacons = detectedBeacons.values.sortedByDescending { it.rssi }.take(3)
        
        navLlBeacon1?.visibility = View.GONE
        navLlBeacon2?.visibility = View.GONE
        navLlBeacon3?.visibility = View.GONE
        
        if (sortedBeacons.isEmpty()) {
            navTvNoBeacons?.visibility = View.VISIBLE
            navTvNoBeacons?.text = "Mencari beacon..."
        } else {
            navTvNoBeacons?.visibility = View.GONE
            
            sortedBeacons.forEachIndexed { index, beacon ->
                when (index) {
                    0 -> {
                        navLlBeacon1?.visibility = View.VISIBLE
                        navTvBeacon1Name?.text = beacon.name
                        navTvBeacon1Rssi?.text = "${beacon.rssi} dBm"
                        navViewBeacon1Indicator?.let { updateIndicatorColor(it, beacon.rssi) }
                    }
                    1 -> {
                        navLlBeacon2?.visibility = View.VISIBLE
                        navTvBeacon2Name?.text = beacon.name
                        navTvBeacon2Rssi?.text = "${beacon.rssi} dBm"
                        navViewBeacon2Indicator?.let { updateIndicatorColor(it, beacon.rssi) }
                    }
                    2 -> {
                        navLlBeacon3?.visibility = View.VISIBLE
                        navTvBeacon3Name?.text = beacon.name
                        navTvBeacon3Rssi?.text = "${beacon.rssi} dBm"
                        navViewBeacon3Indicator?.let { updateIndicatorColor(it, beacon.rssi) }
                    }
                }
            }
        }
    }
    
    private fun updateIndicatorColor(view: View, rssi: Int) {
        val color = when {
            rssi > -60 -> ContextCompat.getColor(this, R.color.status_success)
            rssi > -80 -> ContextCompat.getColor(this, R.color.status_warning)
            else -> ContextCompat.getColor(this, R.color.status_error)
        }
        val drawable = view.background as? GradientDrawable
        drawable?.setColor(color)
    }

    // =========================================================================
    // Voice Command
    // =========================================================================

    private var listeningDialog: ListeningDialogHelper? = null

    private fun initVoiceCommand() {
        geminiCommandProcessor = GeminiCommandProcessor(lifecycleScope)
        listeningDialog = ListeningDialogHelper(this)

        // Wire TTS ↔ wake word: pause mic when TTS speaks, resume when done
        ttsManager.setWakeWordCallbacks(
            onStart = { voiceCommandManager?.pauseForTTS() },
            onFinish = { voiceCommandManager?.resumeAfterTTS() }
        )

        voiceCommandManager = VoiceCommandManager(
            context = this,
            geminiProcessor = geminiCommandProcessor,
            listener = object : VoiceCommandManager.OnCommandListener {
                override fun onCommandRecognized(spokenText: String, intent: VoiceIntent) {
                    Log.d(TAG, "Voice: '$spokenText' → $intent")
                    runOnUiThread { listeningDialog?.dismiss() }
                    handleVoiceIntent(intent, spokenText)
                }

                override fun onWakeWordDetected() {
                    runOnUiThread {
                        (fabMic as? AndroidImageButton)?.setImageResource(R.drawable.ic_mic_active)
                        (fabMic as? FloatingActionButton)?.setImageResource(R.drawable.ic_mic_active)
                        fabMic?.startAnimation(pulseAnimation)
                        listeningDialog?.show(
                            statusText = "Mendengarkan...",
                            hintText = "Ucapkan perintah Anda"
                        )
                    }
                }

                override fun onListeningStarted() {
                    runOnUiThread {
                        (fabMic as? AndroidImageButton)?.setImageResource(R.drawable.ic_mic_active)
                        (fabMic as? FloatingActionButton)?.setImageResource(R.drawable.ic_mic_active)
                        fabMic?.startAnimation(pulseAnimation)
                    }
                }

                override fun onListeningStopped() {
                    runOnUiThread {
                        fabMic?.clearAnimation()
                        (fabMic as? AndroidImageButton)?.setImageResource(R.drawable.ic_mic)
                        (fabMic as? FloatingActionButton)?.setImageResource(R.drawable.ic_mic)
                        listeningDialog?.dismiss()
                    }
                }

                override fun onError(message: String) {
                    Log.e(TAG, "Voice error: $message")
                    runOnUiThread {
                        ttsManager.speak(message)
                    }
                }
            }
        )

        voiceCommandManager?.setAllowedIntents(setOf(
            VoiceIntent.CHECK_LOCATION,
            VoiceIntent.LOCATION_DETAIL,
            VoiceIntent.SELECT_DESTINATION,
            VoiceIntent.START_NAVIGATION,
            VoiceIntent.STOP_NAVIGATION,
            VoiceIntent.DESCRIBE_SCENE,
            VoiceIntent.SWITCH_CAMERA,
            VoiceIntent.GO_BACK,
            VoiceIntent.HELP
        ))
    }

    private fun handleVoiceIntent(intent: VoiceIntent, spokenText: String = "") {
        provideHapticFeedback()
        when (intent) {
            VoiceIntent.CHECK_LOCATION -> {
                handleCheckLocation()
            }
            VoiceIntent.LOCATION_DETAIL -> {
                handleShowLocationDetail()
            }
            VoiceIntent.SELECT_DESTINATION -> {
                handleSelectDestination(spokenText)
            }
            VoiceIntent.START_NAVIGATION -> {
                if (!isNavigating) startNavigation()
                else ttsManager.speak("Navigasi sudah berjalan")
            }
            VoiceIntent.STOP_NAVIGATION -> {
                if (isNavigating) stopNavigation()
                else ttsManager.speak("Navigasi belum dimulai")
            }
            VoiceIntent.DESCRIBE_SCENE -> {
                if (currentPage == PAGE_CAMERA && isCameraActive) {
                    describeCurrentScene()
                } else {
                    ttsManager.speak("Geser ke kiri untuk membuka kamera terlebih dahulu")
                }
            }
            VoiceIntent.SWITCH_CAMERA -> {
                if (currentPage == PAGE_CAMERA && isCameraActive) {
                    switchNavCameraLens(CameraManager.parseRequestedFrontCamera(spokenText), fromVoiceCommand = true)
                } else {
                    ttsManager.speak("Geser ke kiri untuk membuka kamera terlebih dahulu")
                }
            }
            VoiceIntent.GO_BACK -> {
                ttsManager.speak("Kembali")
                finish()
            }
            VoiceIntent.HELP -> {
                ttsManager.speak("Ucapkan Hello Orion diikuti perintah. " +
                        "Perintah yang tersedia: " +
                        "Di mana saya, untuk cek lokasi saat ini. " +
                        "Detail tempat, untuk informasi detail dan fasilitas ruangan. " +
                        "Saya ingin ke, diikuti nama tujuan untuk memilih tujuan. " +
                        "Mulai navigasi, untuk memulai panduan. " +
                        "Berhenti, untuk menghentikan navigasi. " +
                        "Jelaskan, untuk deskripsi kamera. " +
                        "Ganti kamera, untuk menukar kamera depan atau belakang. " +
                        "Kembali, untuk keluar.")
            }
            VoiceIntent.UNKNOWN -> {
                if (checkVoiceFloorSwitch(spokenText)) {
                    return
                }
                if (spokenText.isBlank()) {
                    ttsManager.speak("Maaf, suara tidak terdengar jelas. Silakan ucapkan Hello Orion dan coba lagi.")
                } else {
                    ttsManager.speak("Perintah \"$spokenText\" tidak dikenali. Katakan bantuan untuk daftar perintah.")
                }
            }
            else -> {
                if (checkVoiceFloorSwitch(spokenText)) {
                    return
                }
                ttsManager.speak("Perintah tidak tersedia di halaman ini.")
            }
        }
    }

    private fun checkVoiceFloorSwitch(spokenText: String): Boolean {
        if (spokenText.isBlank()) return false
        val lower = spokenText.lowercase()
            .replace("satu", "1")
            .replace("dua", "2")
            .replace("tiga", "3")
            .replace("empat", "4")
            .replace("lima", "5")

        if (!lower.contains("lantai") && !lower.contains("floor") && !lower.contains("ground") && !lower.contains("layer")) {
            return false
        }

        if (isNavigating) {
            ttsManager.speak("Hentikan navigasi terlebih dahulu untuk berpindah lantai")
            return true
        }

        val layers = MapDataLoader.getAvailableLayers(this)
        for (layer in layers) {
            val fLower = layer.floorName.lowercase()
            if (lower.contains(fLower) || (fLower.startsWith("lantai ") && lower.contains(fLower.substring(7)))) {
                MapDataLoader.setActiveLayer(this, layer.id)
                ttsManager.speak("Beralih ke layer ${layer.floorName}")
                setupFloorSpinner()
                setupCamFloorSpinner()
                refreshRoomSpinners()
                return true
            }
        }
        return false
    }

    private fun handleCheckLocation() {
        if (detectedBeacons.isEmpty()) {
            val start = navigationManager.getCurrentRoom() ?: (navSpinnerStartLocation?.selectedItem as? String)
            if (start != null) {
                ttsManager.speak("Titik awal yang dipilih adalah $start. Beacon belum terdeteksi.")
            } else {
                ttsManager.speak("Lokasi belum ditemukan, masih mencari sinyal beacon.")
            }
            return
        }
        // Get the beacon with strongest signal (highest RSSI)
        val strongest = detectedBeacons.values.maxByOrNull { it.rssi }
        if (strongest != null) {
            if (strongest.rssi >= CLOSE_BEACON_RSSI_THRESHOLD) {
                ttsManager.speak("Anda di sekitar ${strongest.name}.")
            } else {
                ttsManager.speak("Sinyal tempat belum cukup dekat. Silakan mendekat ke ruangan.")
            }
        } else {
            ttsManager.speak("Lokasi belum ditemukan, masih mencari sinyal beacon.")
        }
    }

    private fun handleShowLocationDetail() {
        if (detectedBeacons.isEmpty()) {
            val start = navigationManager.getCurrentRoom() ?: (navSpinnerStartLocation?.selectedItem as? String)
            if (start != null) {
                val detail = LocationDetailRepository.findDetail(this, start)
                if (detail != null) {
                    ttsManager.speak(detail.ttsText)
                    LocationDetailDialog.show(this, detail)
                    return
                }
            }
            ttsManager.speak("Lokasi belum ditemukan, masih mencari sinyal beacon.")
            return
        }

        val strongest = detectedBeacons.values.maxByOrNull { it.rssi }
        if (strongest != null) {
            if (strongest.rssi >= CLOSE_BEACON_RSSI_THRESHOLD) {
                val detail = LocationDetailRepository.findDetail(this, strongest.name)
                if (detail != null) {
                    ttsManager.speak(detail.ttsText)
                    LocationDetailDialog.show(this, detail)
                } else {
                    ttsManager.speak("Anda di sekitar ${strongest.name}. Informasi detail tempat ini belum tersedia.")
                }
            } else {
                ttsManager.speak("Sinyal tempat belum cukup dekat untuk mendengar informasi detail. Silakan mendekat ke ruangan.")
            }
        } else {
            ttsManager.speak("Lokasi belum ditemukan, masih mencari sinyal beacon.")
        }
    }

    private fun handleSelectDestination(spokenText: String) {
        if (isNavigating) {
            ttsManager.speak("Hentikan navigasi terlebih dahulu sebelum memilih rute baru")
            return
        }

        val lower = spokenText.lowercase().trim()
        val startPrefixes = listOf(
            "saya mulai dari ", "mulai dari ", "berangkat dari ", 
            "start dari ", "posisi saya di ", "saya di ", "posisi di ", "dari "
        )
        
        var isSettingStart = false
        var keyword = lower
        
        for (prefix in startPrefixes) {
            if (keyword.contains(prefix)) {
                keyword = keyword.substringAfter(prefix).trim()
                isSettingStart = true
                break
            }
        }
        
        if (!isSettingStart) {
            val destPrefixes = listOf(
                "saya ingin ke ", "saya mau ke ", "tujuan ke ",
                "pergi ke ", "arahkan ke ", "navigasi ke ",
                "antar ke ", "bawa ke ", "ke "
            )
            for (prefix in destPrefixes) {
                if (keyword.contains(prefix)) {
                    keyword = keyword.substringAfter(prefix).trim()
                    break
                }
            }
        }

        if (keyword.isEmpty()) {
            ttsManager.speak(if (isSettingStart) "Silakan sebutkan titik awal. Contoh: mulai dari lobby." else "Silakan sebutkan nama tujuan. Contoh: saya ingin ke kantin.")
            return
        }

        // Use GraphData fuzzy matching
        val matchedNode = GraphData.findDestinationByKeyword(keyword)
        if (matchedNode != null) {
            val rooms = navigationManager.getAllRooms()
            val position = rooms.indexOfFirst { it.equals(matchedNode.nameSpoken, ignoreCase = true) }
            if (position >= 0) {
                runOnUiThread {
                    if (isSettingStart) {
                        isSyncingStartSpinner = true
                        navSpinnerStartLocation?.setSelection(position)
                        camSpinnerStartLocation?.setSelection(position)
                        isSyncingStartSpinner = false
                        navCurrentRoom?.text = "Lokasi Awal: ${matchedNode.nameSpoken}"
                        camTvCurrentRoom?.text = "Lokasi Awal: ${matchedNode.nameSpoken}"
                        navigationManager.setStartingRoom(matchedNode.nameSpoken)
                    } else {
                        isSyncingSpinner = true
                        navSpinnerDestination?.setSelection(position)
                        camSpinnerDestination?.setSelection(position)
                        isSyncingSpinner = false
                    }
                }
                if (isSettingStart) {
                    ttsManager.speak("Titik awal dipilih: ${matchedNode.nameSpoken}.")
                } else {
                    ttsManager.speak("Tujuan dipilih: ${matchedNode.nameSpoken}. Katakan Mulai Navigasi untuk memulai.")
                }
            } else {
                ttsManager.speak("Ruangan ${matchedNode.nameSpoken} tidak ditemukan di daftar. Silakan coba lagi.")
            }
        } else {
            ttsManager.speak("Ruangan tidak ditemukan. Silakan coba lagi dengan nama ruangan yang benar.")
        }
    }

    /** Toggle wake word listening on/off */
    private fun toggleWakeWord() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        if (isWakeWordEnabled) {
            isWakeWordEnabled = false
            voiceCommandManager?.stopWakeWordMode()
            btnWakeWord?.setImageResource(R.drawable.ic_wakeword_off)
            btnWakeWord?.contentDescription = "Perintah suara Hello Orion, nonaktif"
            ttsManager.speakUiAnnouncement("Hello Orion dinonaktifkan")
        } else {
            isWakeWordEnabled = true
            voiceCommandManager?.startWakeWordMode()
            btnWakeWord?.setImageResource(R.drawable.ic_wakeword)
            btnWakeWord?.contentDescription = "Perintah suara Hello Orion, aktif"
            ttsManager.speakUiAnnouncement("Hello Orion diaktifkan. Ucapkan Hello Orion diikuti perintah.")
        }
    }

    /** Direct listen — one-shot command without wake word */
    private fun directListen() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        listeningDialog?.show(
            statusText = "Mendengarkan...",
            hintText = "Ucapkan perintah Anda"
        )
        voiceCommandManager?.startListening()
    }

    private fun updateWakeWordIcon() {
        val isActive = voiceCommandManager?.isWakeWordActive() == true
        btnWakeWord?.setImageResource(
            if (isActive) R.drawable.ic_wakeword else R.drawable.ic_wakeword_off
        )
    }
}
