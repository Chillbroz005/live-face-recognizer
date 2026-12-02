package com.example.scanme

import android.Manifest
import android.app.Activity
import android.app.ProgressDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.YuvImage
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import java.io.File
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import android.util.Size
import com.bumptech.glide.Glide
import com.example.scanme.databinding.ActivityMainBinding
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var folderManager: FolderManager
    private lateinit var embeddingHelper: FaceEmbeddingHelper
    private lateinit var feedbackHelper: FeedbackHelper
    private lateinit var updateManager: UpdateManager
    private lateinit var notificationHelper: NotificationHelper
    private lateinit var detectionAdapter: DetectionAdapter
    private lateinit var backupManager: BackupManager
    private var backupRestoreDialog: BackupRestoreDialog? = null

    private val db by lazy { FaceDatabase.getInstance(this) }
    private val cameraExecutor = Executors.newSingleThreadExecutor()

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private val registrationFrame = AtomicReference<CompletableDeferred<Bitmap?>?>()
    private var registrationInProgress = false
    private val registerPreferences by lazy { getSharedPreferences("scan_me_prefs", MODE_PRIVATE) }
    private val liveRegisterMode
        get() = LiveRegisterMode.entries.firstOrNull {
            it.name == registerPreferences.getString("live_register_mode", null)
        } ?: LiveRegisterMode.REGISTERED

    private enum class LiveRegisterMode(val label: String) {
        INDEXED("Merge with indexed photos"),
        REGISTERED("Keep in Registered"),
        DISABLED("Disabled")
    }
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var isTorchOn = false
    private var isPaused = false
    private var isCameraPoweredOff = false
    private var isStealthMode = false
    private var isAppInBackground = false
    private var isSoundEnabled = true
    private var isVibrationEnabled = true
    private var isNotificationEnabled = true

    private var matchThreshold = 0.60f
    private val cachedReferenceFaces = mutableListOf<ReferenceFaceEntity>()
    private val parsedEmbeddings = mutableListOf<Pair<ReferenceFaceEntity, FloatArray>>()
    private val personCentroids = mutableMapOf<String, FloatArray>()
    private val personPrimaryEntity = mutableMapOf<String, ReferenceFaceEntity>()
    private var addPersonTargetName: String? = null
    private var isIndexingInProgress = false

    // Receives progress and completion broadcasts from FolderIndexingService
    private val indexingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                FolderIndexingService.ACTION_PROGRESS -> {
                    val current = intent.getIntExtra(FolderIndexingService.EXTRA_CURRENT, 0)
                    val total = intent.getIntExtra(FolderIndexingService.EXTRA_TOTAL, 0)
                    val fileName = intent.getStringExtra(FolderIndexingService.EXTRA_FILENAME) ?: ""
                    isIndexingInProgress = true
                    binding.pbIndexing.visibility = View.VISIBLE
                    binding.pbIndexing.isIndeterminate = false
                    binding.pbIndexing.max = total
                    binding.pbIndexing.progress = current
                    binding.tvFolderStats.text = "Indexing $current/$total: $fileName"
                    binding.btnChangeFolder.isEnabled = false
                    binding.btnViewFaces.isEnabled = true
                }
                FolderIndexingService.ACTION_DONE -> {
                    isIndexingInProgress = false
                    val folderUriStr = intent.getStringExtra(FolderIndexingService.EXTRA_FOLDER_URI) ?: return
                    val indexedCount = intent.getIntExtra(FolderIndexingService.EXTRA_INDEXED_COUNT, 0)
                    val peopleCount  = intent.getIntExtra(FolderIndexingService.EXTRA_PEOPLE_COUNT, 0)

                    // Refresh UI on main thread
                    binding.pbIndexing.visibility = View.GONE
                    binding.btnReindex.isEnabled = true
                    binding.btnChangeFolder.isEnabled = true
                    binding.btnViewFaces.isEnabled = true
                    binding.tvFolderStats.text =
                        if (intent.getBooleanExtra(FolderIndexingService.EXTRA_FAILED, false)) {
                            "Indexing failed. Tap Re-index to retry."
                        } else {
                            "$peopleCount people indexed ($indexedCount photos)"
                        }
                    Toast.makeText(this@MainActivity,
                        "Indexed $peopleCount people ($indexedCount photos)", Toast.LENGTH_SHORT).show()

                    // Reload embeddings into memory
                    lifecycleScope.launch {
                        val faces = withContext(Dispatchers.IO) {
                            db.faceDao().getReferenceFacesForFolder(folderUriStr)
                        }
                        cacheEmbeddings(faces)
                    }
                }
            }
        }
    }

    // Body & Face Continuity Tracker
    private data class ActiveBodyTrack(
        val personName: String,
        val matchedEntity: ReferenceFaceEntity,
        var lastFaceBox: RectF,
        var lastTorsoBox: RectF,
        var confidence: Float,
        var lastFaceMatchTime: Long,
        var lastSeenTime: Long,
        var framesSinceFaceMatch: Int = 0
    )
    private var activeBodyTrack: ActiveBodyTrack? = null
    private var frameCounter = 0
    private val faceMatchGeneration = java.util.concurrent.atomic.AtomicInteger()
    private var recentMatchGeneration = -1
    private var recentFaceMatches = emptyMap<Int, RecentFaceMatch>()

    private data class RecentFaceMatch(
        val entity: ReferenceFaceEntity,
        val score: Float,
        val box: RectF,
        val checkedAt: Long
    )


    // Throttling to avoid recording duplicate detections within short interval
    private val lastDetectionTimestamps = mutableMapOf<String, Long>()
    private val THROTTLE_MS = 3500L
    private var hideMatchBannerJob: Job? = null

    private val liveDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .enableTracking()
            .setMinFaceSize(0.04f)
            .build()
    )

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            folderManager.saveFolderUri(treeUri)
            updateFolderUI()
            startIndexingReferenceFolder(treeUri)
        }
    }

    private val addPersonPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            for (uri in uris) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (error: SecurityException) {
                    Log.d("ScanMe", "Photo provider does not grant lasting read access", error)
                }
            }
            val targetName = addPersonTargetName
            addPersonTargetName = null
            handleMultiplePersonEnrollment(uris, targetName)
        }
    }

    private val ringtonePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            }
            saveMatchTone(uri)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] ?: false
        if (cameraGranted) {
            startCamera()
        } else {
            Toast.makeText(this, "Camera permission is required for live matching", Toast.LENGTH_LONG).show()
        }
    }

    private val backupFolderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            backupManager.setBackupFolderUri(uri)
            backupRestoreDialog?.updateLocationText()
            Toast.makeText(this, "Backup location: ${backupManager.getBackupFolderDisplayName()}", Toast.LENGTH_SHORT).show()
        }
    }

    private val restoreZipPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            executeRestoreFromZip(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        folderManager = FolderManager(this)
        embeddingHelper = FaceEmbeddingHelper(this)
        feedbackHelper = FeedbackHelper(this)
        updateManager = UpdateManager(this)
        notificationHelper = NotificationHelper(this)
        backupManager = BackupManager(this)

        setupUI()
        setupHistoryList()
        checkAndRequestPermissions()
        loadSavedReferenceData()
        checkForAppUpdates(isManual = false)
    }

    private fun setupUI() {
        val prefs = getSharedPreferences("scan_me_prefs", Context.MODE_PRIVATE)
        matchThreshold = prefs.getFloat("match_threshold", 0.60f)
        isSoundEnabled = prefs.getBoolean("pref_sound_enabled", true)
        isVibrationEnabled = prefs.getBoolean("pref_vibration_enabled", true)
        isNotificationEnabled = prefs.getBoolean("pref_notification_enabled", true)

        feedbackHelper.isSoundEnabled = isSoundEnabled
        feedbackHelper.isVibrationEnabled = isVibrationEnabled
        val soundUri = prefs.getString("pref_sound_uri", null)
        feedbackHelper.soundUriString = soundUri
        updateSoundToneUI()

        binding.switchSoundAlert.isChecked = isSoundEnabled
        binding.switchSoundAlert.setOnCheckedChangeListener { _, isChecked ->
            isSoundEnabled = isChecked
            feedbackHelper.isSoundEnabled = isChecked
            prefs.edit().putBoolean("pref_sound_enabled", isChecked).apply()
            updateSoundToneUI()
        }

        binding.layoutSelectTone.setOnClickListener {
            if (isSoundEnabled) {
                showRingtonePicker()
            } else {
                Toast.makeText(this, "Enable sound alert first to choose tone", Toast.LENGTH_SHORT).show()
            }
        }

        binding.switchVibrationAlert.isChecked = isVibrationEnabled
        binding.switchVibrationAlert.setOnCheckedChangeListener { _, isChecked ->
            isVibrationEnabled = isChecked
            feedbackHelper.isVibrationEnabled = isChecked
            prefs.edit().putBoolean("pref_vibration_enabled", isChecked).apply()
        }

        binding.switchNotificationAlert.isChecked = isNotificationEnabled
        binding.switchNotificationAlert.setOnCheckedChangeListener { _, isChecked ->
            isNotificationEnabled = isChecked
            prefs.edit().putBoolean("pref_notification_enabled", isChecked).apply()
        }

        binding.btnCloseMatchBanner.setOnClickListener {
            hideMatchBannerJob?.cancel()
            binding.cardLiveMatch.visibility = View.GONE
        }

        setupNavigation()
        binding.btnWhatsAppAlerts.setOnClickListener { showWhatsAppSettings(this) }
        feedbackHelper.isVoiceEnabled = prefs.getBoolean("pref_voice_enabled", true)
        binding.switchVoiceAlert.isChecked = feedbackHelper.isVoiceEnabled
        binding.switchVoiceAlert.setOnCheckedChangeListener { _, enabled ->
            feedbackHelper.isVoiceEnabled = enabled
            prefs.edit().putBoolean("pref_voice_enabled", enabled).apply()
        }
        updateMatchingSettingsLabels()
        binding.btnRegisterMode.setOnClickListener { showLiveRegisterMode() }
        binding.btnCameraRegisterMode.setOnClickListener { showLiveRegisterMode() }
        binding.btnMatchingSensitivity.setOnClickListener { showMatchingSensitivity() }
        binding.btnBackupRestore.setOnClickListener { showBackupRestoreDialog() }
        binding.btnDeleteIndexed.setOnClickListener { confirmDeleteAllReferenceFaces() }
        binding.btnCheckUpdates.setOnClickListener { checkForAppUpdates(isManual = true) }
        binding.btnAbout.setOnClickListener { showAbout() }
        binding.tvMonitorCountdown.setOnClickListener { showAbout() }
        refreshMonitorCountdown()
        binding.btnOpenRegistered.setOnClickListener { showRegisteredFaces() }
        binding.btnLibraryAddPerson.setOnClickListener {
            addPersonTargetName = null
            addPersonPickerLauncher.launch(arrayOf("image/*"))
        }

        binding.cardQuickFolder.setOnClickListener {
            folderPickerLauncher.launch(folderManager.getFolderUri())
        }

        binding.btnChangeFolder.setOnClickListener {
            folderPickerLauncher.launch(folderManager.getFolderUri())
        }

        binding.btnViewFaces.setOnClickListener {
            showIndexedFacesDialog()
        }

        binding.btnReindex.setOnClickListener {
            val uri = folderManager.getFolderUri()
            if (uri != null) {
                startIndexingReferenceFolder(uri)
            } else {
                folderPickerLauncher.launch(null)
            }
        }

        binding.btnClearHistory.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear detection history?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear") { _, _ ->
                    lifecycleScope.launch(Dispatchers.IO) { db.faceDao().clearAllDetections() }
                }
                .show()
        }

        binding.btnUnhidePreview.setOnClickListener {
            toggleStealthMode(false)
        }

        // Camera Power On/Off Toggle
        binding.btnTurnCameraOn.setOnClickListener {
            toggleCameraPower(true)
        }

        // Pause / Resume Toggle
        binding.fabPauseResume.setOnClickListener {
            isPaused = !isPaused
            faceMatchGeneration.incrementAndGet()
            if (isPaused) {
                binding.fabPauseResume.setImageResource(R.drawable.ic_play)

                binding.overlayView.clearBoxes()
                Toast.makeText(this, "Scanner Paused", Toast.LENGTH_SHORT).show()
            } else {
                binding.fabPauseResume.setImageResource(R.drawable.ic_pause)

                Toast.makeText(this, "Scanner Resumed", Toast.LENGTH_SHORT).show()
            }
            updateLiveCameraControls()
        }

        binding.btnLiveRegister.setOnClickListener { promptLiveRegistration() }
        updateLiveCameraControls()

        // Switch Camera (Front / Rear)
        binding.fabSwitchCamera.setOnClickListener {
            val nextLens = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            val selector = CameraSelector.Builder().requireLensFacing(nextLens).build()
            if (runCatching { cameraProvider?.hasCamera(selector) }.getOrNull() != true) {
                Toast.makeText(this, "Other camera unavailable", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val previousLens = lensFacing
            lensFacing = nextLens
            if (!bindCameraUseCases()) {
                lensFacing = previousLens
                bindCameraUseCases()
            }
        }

        binding.btnPreviewVisibility.setOnClickListener { toggleStealthMode() }
        binding.btnCameraPower.setOnClickListener { toggleCameraPower() }

        // Background Live Detection Switch
        val bgDetectionSaved = prefs.getBoolean("bg_detection_enabled", false)
        binding.switchBackgroundDetection.isChecked = bgDetectionSaved
        binding.switchBackgroundDetection.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("bg_detection_enabled", isChecked).apply()
            if (isChecked) {
                Toast.makeText(this, "Background detection active: scanner will notify when matched", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Background detection disabled", Toast.LENGTH_SHORT).show()
            }
        }

        // Restore Stealth Mode preference
        val savedStealth = prefs.getBoolean("stealth_mode", false)
        if (savedStealth) {
            toggleStealthMode(true)
        }
    }

    private fun setupNavigation() {
        binding.mainNavigation.setOnItemSelectedListener { item -> showPage(item.itemId) }
        showPage(binding.mainNavigation.selectedItemId)
        binding.btnCameraOptions.setOnClickListener { anchor ->
            androidx.appcompat.widget.PopupMenu(this, anchor).apply {
                inflate(R.menu.main_menu)
                menu.findItem(R.id.action_flash).apply {
                    title = if (isTorchOn) "Turn flash off" else "Turn flash on"
                    isEnabled = !isCameraPoweredOff && camera?.cameraInfo?.hasFlashUnit() == true
                }
                setOnMenuItemClickListener { item ->
                    if (item.itemId != R.id.action_flash) return@setOnMenuItemClickListener false
                    val currentCamera = camera ?: return@setOnMenuItemClickListener false
                    isTorchOn = !isTorchOn
                    currentCamera.cameraControl.enableTorch(isTorchOn)
                    true
                }
                show()
            }
        }
    }

    private var monitorCountdownJob: Job? = null
    private var updateAboutReport: (() -> Unit)? = null

    private fun refreshMonitorCountdown() {
        fun render(): Boolean {
            val remaining = MatchMonitor.secondsRemaining()
            binding.tvMonitorCountdown.visibility = if (remaining > 0) View.VISIBLE else View.GONE
            binding.tvMonitorCountdown.text = getString(
                R.string.monitor_remaining, remaining / 60, remaining % 60
            )
            updateAboutReport?.invoke()
            return remaining > 0
        }

        if (!render() || monitorCountdownJob?.isActive == true) return
        monitorCountdownJob = lifecycleScope.launch {
            do {
                delay(1000)
            } while (render())
        }
    }

    private fun showAbout() {
        val density = resources.displayMetrics.density
        val content = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((24 * density).toInt(), 0, (24 * density).toInt(), 0)
        }
        val version = com.google.android.material.button.MaterialButton(this).apply {
            text = getString(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
            isAllCaps = false
        }
        val copyright = TextView(this).apply { setText(R.string.about_copyright) }
        val report = TextView(this).apply {
            setPadding(0, (12 * density).toInt(), 0, 0)
            setTextIsSelectable(true)
        }
        content.addView(version)
        content.addView(copyright)
        content.addView(report)
        val scroll = ScrollView(this).apply { addView(content) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.about_title)
            .setView(scroll)
            .setNeutralButton(R.string.monitor_share) { _, _ ->
                val summary = MatchMonitor.lastReport(this) ?: return@setNeutralButton
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, summary)
                }
                startActivity(Intent.createChooser(send, getString(R.string.monitor_share)))
            }
            .setPositiveButton(android.R.string.ok, null)
            .create()

        var taps = 0
        var lastTap = 0L
        version.setOnClickListener {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastTap > 2000) taps = 0
            lastTap = now
            if (++taps == 7) {
                taps = 0
                val wasActive = MatchMonitor.secondsRemaining() > 0
                if (wasActive) MatchMonitor.stop() else MatchMonitor.start(this)
                Toast.makeText(
                    this, if (wasActive) R.string.monitor_stopped else R.string.monitor_started,
                    Toast.LENGTH_SHORT
                ).show()
                refreshMonitorCountdown()
            }
        }
        dialog.setOnDismissListener { updateAboutReport = null }
        dialog.show()
        updateAboutReport = {
            val remaining = MatchMonitor.secondsRemaining()
            val summary = MatchMonitor.lastReport(this)
            report.text = if (remaining > 0) {
                getString(R.string.monitor_remaining, remaining / 60, remaining % 60)
            } else {
                summary.orEmpty()
            }
            report.visibility = if (report.text.isEmpty()) View.GONE else View.VISIBLE
            dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).visibility =
                if (remaining == 0 && summary != null) View.VISIBLE else View.GONE
        }
        refreshMonitorCountdown()
    }

    private fun showPage(id: Int): Boolean {
        val page = when (id) {
            R.id.nav_camera -> binding.pageCamera to "Live Camera"
            R.id.nav_library -> binding.pageLibrary to "Face Library"
            R.id.nav_history -> binding.pageHistory to "Detection History"
            R.id.nav_settings -> binding.pageSettings to "Settings"
            else -> return false
        }
        listOf(binding.pageCamera, binding.pageLibrary, binding.pageHistory, binding.pageSettings)
            .forEach { it.visibility = if (it == page.first) View.VISIBLE else View.GONE }
        binding.btnCameraOptions.visibility = if (id == R.id.nav_camera) View.VISIBLE else View.GONE
        binding.toolbar.title = page.second
        binding.pageScroll.scrollTo(0, 0)
        return true
    }

    private fun updateMatchingSettingsLabels() {
        binding.btnRegisterMode.text = "Live Register Mode ? ${liveRegisterMode.label}"
        binding.btnCameraRegisterMode.contentDescription = "Live registration mode: ${liveRegisterMode.label}"
        val sensitivity = when (matchThreshold) {
            0.70f -> "Strict"
            0.60f -> "Balanced"
            0.52f -> "Relaxed"
            else -> "${(matchThreshold * 100).toInt()}%"
        }
        binding.btnMatchingSensitivity.text = "Matching sensitivity ? $sensitivity"
    }

    private fun showMatchingSensitivity() {
        val thresholds = listOf(0.70f, 0.60f, 0.52f)
        AlertDialog.Builder(this)
            .setTitle("Matching sensitivity")
            .setSingleChoiceItems(
                arrayOf("Strict", "Balanced", "Relaxed / low light"),
                thresholds.indexOf(matchThreshold)
            ) { dialog, which ->
                matchThreshold = thresholds[which]
                faceMatchGeneration.incrementAndGet()
                registerPreferences.edit().putFloat("match_threshold", matchThreshold).apply()
                updateMatchingSettingsLabels()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateLiveCameraControls() {
        binding.layoutCameraOffOverlay.visibility = if (isCameraPoweredOff) View.VISIBLE else View.GONE
        binding.layoutStealthModeOverlay.visibility =
            if (!isCameraPoweredOff && isStealthMode) View.VISIBLE else View.GONE
        binding.tvPausedOverlay.visibility =
            if (!isCameraPoweredOff && !isStealthMode && isPaused) View.VISIBLE else View.GONE
        binding.fabPauseResume.isEnabled = !isCameraPoweredOff
        binding.btnPreviewVisibility.isEnabled = !isCameraPoweredOff
        binding.btnPreviewVisibility.setImageResource(
            if (isStealthMode) R.drawable.ic_visibility_off else R.drawable.ic_visibility
        )
        binding.btnPreviewVisibility.contentDescription =
            if (isStealthMode) "Show camera preview" else "Hide camera preview"
        binding.btnCameraPower.alpha = if (isCameraPoweredOff) 0.55f else 1f
        binding.btnCameraPower.contentDescription =
            if (isCameraPoweredOff) "Turn camera on" else "Turn camera off"

        val cameraName = if (lensFacing == CameraSelector.LENS_FACING_FRONT) "Front" else "Back"
        val otherCamera = if (cameraName == "Front") "back" else "front"
        binding.fabSwitchCamera.text = cameraName
        binding.fabSwitchCamera.contentDescription = "$cameraName camera active. Switch to $otherCamera camera"
        val deviceCameraAvailable = camera != null && !isCameraPoweredOff
        binding.fabSwitchCamera.isEnabled = deviceCameraAvailable && !registrationInProgress
        binding.btnLiveRegister.isEnabled = deviceCameraAvailable && !isStealthMode &&
            !registrationInProgress && liveRegisterMode != LiveRegisterMode.DISABLED
    }

    private fun showLiveRegisterMode() {
        val modes = LiveRegisterMode.entries
        AlertDialog.Builder(this)
            .setTitle("Live Register Mode")
            .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), liveRegisterMode.ordinal) { dialog, which ->
                registerPreferences.edit().putString("live_register_mode", modes[which].name).apply()
                updateLiveCameraControls()
                updateMatchingSettingsLabels()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptLiveRegistration() {
        val input = EditText(this).apply {
            hint = "Person name"
            setSingleLine()
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Live Face Register")
            .setMessage("Position one face in the camera preview.")
            .setView(input)
            .setPositiveButton("Capture", null)
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isEmpty()) {
                input.error = "Enter a name"
                return@setOnClickListener
            }
            dialog.dismiss()
            captureRegisteredFace(name)
        }
    }

    private fun captureRegisteredFace(name: String) {
        val mode = liveRegisterMode
        if (!binding.btnLiveRegister.isEnabled || mode == LiveRegisterMode.DISABLED) return
        val requestedFrame = CompletableDeferred<Bitmap?>()
        registrationFrame.set(requestedFrame)
        registrationInProgress = true
        updateLiveCameraControls()
        lifecycleScope.launch {
            try {
                val frame = withTimeoutOrNull(3000) { requestedFrame.await() }
                if (frame == null) {
                    Toast.makeText(this@MainActivity, "Could not capture face", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val saved = withContext(Dispatchers.IO) { saveRegisteredCapture(name, frame, mode) }
                if (saved && mode == LiveRegisterMode.INDEXED) refreshCachedEmbeddings()
                val message = when {
                    !saved -> "Capture one clear face that meets the existing filters"
                    mode == LiveRegisterMode.INDEXED -> "Photo added to Indexed"
                    else -> "Photo saved in Registered"
                }
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e("ScanMe", "Could not save live registration", error)
                Toast.makeText(this@MainActivity, "Could not save face", Toast.LENGTH_SHORT).show()
            } finally {
                registrationFrame.compareAndSet(requestedFrame, null)
                // Claim and release a completed frame even if cancellation raced delivery.
                if (!requestedFrame.complete(null)) {
                    withContext(NonCancellable) {
                        requestedFrame.await()?.recycle()
                    }
                }
                registrationInProgress = false
                updateLiveCameraControls()
            }
        }
    }

    private suspend fun saveRegisteredCapture(name: String, frame: Bitmap, mode: LiveRegisterMode): Boolean {
        val indexer = ReferenceFolderIndexer(this)
        try {
            val crop = indexer.extractFaceCrops(frame, requireSingleFace = true).singleOrNull() ?: return false
            try {
                val face = indexer.prepareFaceEnrollment(name, crop, thumbnailDirectory = "registered_thumbnails")
                var saved = false
                try {
                    when (mode) {
                        LiveRegisterMode.INDEXED -> db.withTransaction {
                            val folder = folderManager.getFolderUri()?.toString() ?: "enrolled"
                            addToIndex(face, folder, db.faceDao().getReferenceFacesForFolder(folder))
                        }
                        LiveRegisterMode.REGISTERED -> db.faceDao().insertRegisteredFace(
                            RegisteredFaceEntity(
                                personName = face.personName,
                                photoUriString = face.photoUriString,
                                embeddingCsv = face.embeddingCsv,
                                createdAt = face.createdAt
                            )
                        )
                        LiveRegisterMode.DISABLED -> return false
                    }
                    saved = true
                    return true
                } finally {
                    if (!saved) Uri.parse(face.photoUriString).path?.let { File(it).delete() }
                }
            } finally {
                crop.recycle()
            }
        } finally {
            indexer.closeEnrollmentResources()
        }
    }

    private suspend fun addToIndex(
        face: ReferenceFaceEntity,
        folder: String,
        indexed: List<ReferenceFaceEntity>
    ): ReferenceFaceEntity {
        val embedding = face.embeddingCsv.split(',').map { it.toFloat() }.toFloatArray()
        val matchingPerson = indexed.asSequence()
            .mapNotNull { existing ->
                val values = existing.embeddingCsv.split(',').mapNotNull { it.toFloatOrNull() }
                if (values.size != embedding.size) return@mapNotNull null
                val score = embeddingHelper.calculateCosineSimilarity(embedding, values.toFloatArray())
                if (score >= matchThreshold) existing.personName to score else null
            }
            .maxByOrNull { it.second }
            ?.first
        val indexedNames = indexed.mapTo(hashSetOf()) { it.personName }
        val name = matchingPerson ?: generateSequence(1) { it + 1 }
            .map { if (it == 1) face.personName else "${face.personName} ($it)" }
            .first { it !in indexedNames }
        val moved = face.copy(
            id = 0,
            personName = name,
            folderUriString = folder,
            createdAt = System.currentTimeMillis()
        )
        db.faceDao().insertReferenceFace(moved)
        return moved
    }

    private fun showRegisteredFaces() {
        lifecycleScope.launch {
            val faces = db.faceDao().getRegisteredFaces().map { it.asReferenceFace() }
            RegisteredFacesDialog(
                context = this@MainActivity,
                faces = faces,
                onIndexedRequested = { showIndexedFacesDialog() },
                onMoveRequested = { ids -> moveRegisteredFaces(ids) }
            ).show()
        }
    }

    private fun moveRegisteredFaces(ids: Set<Long>) {
        lifecycleScope.launch {
            try {
                val moved = db.withTransaction {
                    val dao = db.faceDao()
                    val folder = folderManager.getFolderUri()?.toString() ?: "enrolled"
                    val indexed = dao.getReferenceFacesForFolder(folder).toMutableList()
                    val selected = dao.getRegisteredFaces().filter { it.id in ids }
                    for (entry in selected) {
                        indexed.add(addToIndex(entry.asReferenceFace(), folder, indexed))
                        dao.deleteRegisteredFace(entry.id)
                    }
                    selected.size
                }
                refreshCachedEmbeddings()
                Toast.makeText(this@MainActivity, "Moved $moved photos to Indexed", Toast.LENGTH_SHORT).show()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e("ScanMe", "Could not move registered faces", error)
                Toast.makeText(this@MainActivity, "Could not move registered photos", Toast.LENGTH_LONG).show()
            }
            showRegisteredFaces()
        }
    }

    private fun showIndexedFacesDialog() {
        val dialog = IndexedFacesDialog(
            context = this,
            onRegisteredRequested = { showRegisteredFaces() },
            onPersonRenamed = { oldName, newName ->
                lifecycleScope.launch(Dispatchers.IO) {
                    db.faceDao().renamePerson(oldName, newName)
                    db.faceDao().renamePersonInDetections(oldName, newName)
                    refreshCachedEmbeddings()
                }
            },
            onPersonDeleted = { personName ->
                lifecycleScope.launch(Dispatchers.IO) {
                    db.faceDao().deletePerson(personName)
                    refreshCachedEmbeddings()
                }
            },
            onPeopleMerged = { targetName, oldNames ->
                lifecycleScope.launch(Dispatchers.IO) {
                    db.faceDao().mergePeople(targetName, oldNames)
                    db.faceDao().mergePeopleInDetections(targetName, oldNames)
                    refreshCachedEmbeddings()
                }
            },
            onAddPersonRequested = {
                addPersonTargetName = null
                addPersonPickerLauncher.launch(arrayOf("image/*"))
            },
            onAddPhotosToPerson = { personName ->
                addPersonTargetName = personName
                addPersonPickerLauncher.launch(arrayOf("image/*"))
            },
            onSinglePhotoDeleted = { photoId, personName ->
                lifecycleScope.launch(Dispatchers.IO) {
                    db.faceDao().deleteReferenceFace(photoId)
                    refreshCachedEmbeddings()
                }
            },
            onChangeFolder = {
                folderPickerLauncher.launch(folderManager.getFolderUri())
            },
            onSinglePhotoMoved = { photoId, newPersonName ->
                lifecycleScope.launch(Dispatchers.IO) {
                    db.faceDao().updateFacePersonName(photoId, newPersonName)
                    refreshCachedEmbeddings()
                }
            },
            onDeleteAllRequested = {
                confirmDeleteAllReferenceFaces()
            }
        )
        dialog.show()
        val folder = folderManager.getFolderUri()?.toString() ?: "enrolled"
        val observer = lifecycleScope.launch {
            db.faceDao().observeReferenceFacesForFolder(folder)
                .combine(FolderIndexingService.indexPreview) { faces, preview ->
                    val activePreview = preview?.takeIf { it.folder == folder }
                    (activePreview?.faces ?: faces) to (activePreview != null)
                }.collectLatest { (faces, isPreview) ->
                    dialog.updateFaces(faces, isPreview)
                }
        }
        dialog.setOnDismissListener { observer.cancel() }
    }

    private fun confirmDeleteAllReferenceFaces() {
        AlertDialog.Builder(this)
            .setTitle("Delete All Reference Faces?")
            .setMessage("This will permanently remove all enrolled people and reference photos from the database.\n\nThis action cannot be undone.")
            .setPositiveButton("Delete All") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    db.withTransaction {
                        val dao = db.faceDao()
                        val registeredThumbnailDir = File(filesDir, "registered_thumbnails")
                        val movedThumbnails = dao.getAllReferenceFaces().mapNotNull { face ->
                            Uri.parse(face.photoUriString).path?.let(::File)
                                ?.takeIf { it.parentFile == registeredThumbnailDir }
                        }
                        dao.deleteAllReferenceFaces()
                        try {
                            File(filesDir, "face_thumbnails").deleteRecursively()
                            movedThumbnails.forEach { it.delete() }
                        } catch (_: SecurityException) {}
                    }

                    withContext(Dispatchers.Main) {
                        cachedReferenceFaces.clear()
                        faceMatchGeneration.incrementAndGet()
                        parsedEmbeddings.clear()
                        personCentroids.clear()
                        personPrimaryEntity.clear()
                        activeBodyTrack = null
                        binding.overlayView.clearBoxes()
                        updateFolderUI()
                        binding.tvFolderStats.text = "0 reference faces indexed"
                        Toast.makeText(this@MainActivity, "All reference faces deleted", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showBackupRestoreDialog() {
        val dialog = BackupRestoreDialog(
            context = this,
            backupManager = backupManager,
            onChangeFolder = {
                backupFolderPickerLauncher.launch(backupManager.getBackupFolderUri())
            },
            onResetDefaultFolder = {
                backupManager.resetToDefaultFolder()
            },
            onStartBackup = { onComplete ->
                lifecycleScope.launch {
                    val allFaces = withContext(Dispatchers.IO) {
                        db.faceDao().getAllReferenceFaces()
                    }
                    val allDetections = withContext(Dispatchers.IO) {
                        db.faceDao().getAllDetectionRecords()
                    }
                    val result = backupManager.createBackup(allFaces, allDetections)
                    onComplete(result)
                }
            },
            onStartRestore = {
                restoreZipPickerLauncher.launch("application/zip")
            }
        )
        backupRestoreDialog = dialog
        dialog.show()
    }

    private fun executeRestoreFromZip(zipUri: Uri) {
        @Suppress("DEPRECATION")
        val progress = ProgressDialog(this).apply {
            setMessage("Restoring indexed faces & embeddings from backup...")
            setCancelable(false)
            show()
        }

        lifecycleScope.launch {
            val result = backupManager.restoreFromBackup(zipUri, db)
            progress.dismiss()

            if (result.success) {
                refreshCachedEmbeddings()
                updateFolderUI()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Restore Successful")
                    .setMessage("Successfully restored ${result.peopleCount} people (${result.photosCount} reference photos) and ${result.detectionsCount} detection logs!")
                    .setPositiveButton("OK") { _, _ ->
                        backupRestoreDialog?.dismiss()
                    }
                    .show()
            } else {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Restore Failed")
                    .setMessage(result.errorMessage ?: "Unknown error while reading backup ZIP.")
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    private suspend fun refreshCachedEmbeddings() {
        val folderUri = folderManager.getFolderUri()
        val faces = withContext(Dispatchers.IO) {
            if (folderUri != null) {
                db.faceDao().getReferenceFacesForFolder(folderUri.toString())
            } else {
                db.faceDao().getReferenceFacesForFolder("enrolled")
            }
        }
        cacheEmbeddings(faces)
        withContext(Dispatchers.Main) {
            val distinctPeople = faces.map { it.personName }.distinct().size
            binding.tvFolderStats.text = "$distinctPeople people indexed (${faces.size} photos)"
        }
    }

    private fun toggleStealthMode(enabled: Boolean? = null) {
        isStealthMode = enabled ?: !isStealthMode
        getSharedPreferences("scan_me_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("stealth_mode", isStealthMode).apply()

        if (isStealthMode) {

            binding.overlayView.clearBoxes()
            Toast.makeText(this, "Stealth Mode Active: Camera preview hidden", Toast.LENGTH_SHORT).show()
        } else {

            Toast.makeText(this, "Camera preview visible", Toast.LENGTH_SHORT).show()
        }
        updateLiveCameraControls()
    }

    private fun toggleCameraPower(powerOn: Boolean? = null) {
        val nextPower = powerOn ?: isCameraPoweredOff
        if (nextPower) {
            isCameraPoweredOff = false

            bindCameraUseCases()
            updateLiveCameraControls()
            Toast.makeText(this, "Camera turned on", Toast.LENGTH_SHORT).show()
        } else {
            isCameraPoweredOff = true
            isTorchOn = false


            binding.overlayView.clearBoxes()
            faceMatchGeneration.incrementAndGet()
            cameraProvider?.unbindAll()
            camera = null
            updateLiveCameraControls()
            Toast.makeText(this, "Camera turned off", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showRingtonePicker() {
        val currentUri = if (!feedbackHelper.soundUriString.isNullOrBlank()) {
            Uri.parse(feedbackHelper.soundUriString)
        } else {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        }
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Select Match Sound")
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, currentUri)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
        }
        try {
            ringtonePickerLauncher.launch(intent)
        } catch (error: android.content.ActivityNotFoundException) {
            showLocalTonePicker(currentUri)
        } catch (error: SecurityException) {
            showLocalTonePicker(currentUri)
        }
    }

    private fun showLocalTonePicker(currentUri: Uri?) {
        lifecycleScope.launch {
            val tones = withContext(Dispatchers.IO) {
                val choices = linkedMapOf(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) to "Default notification sound"
                )
                try {
                    val manager = RingtoneManager(this@MainActivity).apply {
                        setType(RingtoneManager.TYPE_NOTIFICATION)
                    }
                    manager.cursor.use { cursor ->
                        while (cursor.moveToNext()) {
                            val uri = manager.getRingtoneUri(cursor.position) ?: continue
                            choices[uri] = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX)
                        }
                    }
                } catch (error: RuntimeException) {
                    Log.w("ScanMe", "Notification tone list unavailable", error)
                }
                choices.entries.toList()
            }
            if (isFinishing || isDestroyed) return@launch
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Select Match Sound")
                .setSingleChoiceItems(
                    tones.map { it.value }.toTypedArray(),
                    tones.indexOfFirst { it.key == currentUri }
                ) { dialog, which ->
                    saveMatchTone(tones[which].key)
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun saveMatchTone(uri: Uri?) {
        val uriString = uri?.toString().orEmpty()
        feedbackHelper.soundUriString = uriString
        getSharedPreferences("scan_me_prefs", Context.MODE_PRIVATE)
            .edit().putString("pref_sound_uri", uriString).apply()
        updateSoundToneUI()
        feedbackHelper.playTone()
        Toast.makeText(this, "Notification tone updated!", Toast.LENGTH_SHORT).show()
    }

    private fun updateSoundToneUI() {
        val currentUri = if (!feedbackHelper.soundUriString.isNullOrBlank()) {
            Uri.parse(feedbackHelper.soundUriString)
        } else {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        }
        val title = try {
            RingtoneManager.getRingtone(this, currentUri)?.getTitle(this) ?: "Default Sound"
        } catch (_: Exception) {
            "Default Sound"
        }
        binding.tvSelectedSoundTone.text = "Tone: $title"
        binding.layoutSelectTone.visibility = if (isSoundEnabled) View.VISIBLE else View.GONE
    }

    private fun handleMultiplePersonEnrollment(uris: List<Uri>, prefilledName: String? = null) {
        if (uris.isEmpty()) return

        val photoCountText = if (uris.size == 1) "1 photo" else "${uris.size} photos"

        if (prefilledName != null) {
            enrollPhotosForPerson(uris, prefilledName, photoCountText)
            return
        }

        val nextNumber = cachedReferenceFaces.map { it.personName }.distinct().size + 1
        val input = EditText(this).apply {
            setText("Person $nextNumber")
            selectAll()
        }
        val container = FrameLayout(this).apply {
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle("Enroll Reference Person")
            .setMessage("Selected $photoCountText. Enter person's name:")
            .setView(container)
            .setPositiveButton("Enroll") { _, _ ->
                val name = input.text.toString().trim().ifBlank { "Person $nextNumber" }
                enrollPhotosForPerson(uris, name, photoCountText)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun enrollPhotosForPerson(uris: List<Uri>, name: String, photoCountText: String) {
        @Suppress("DEPRECATION")
        val progressDialog = ProgressDialog(this).apply {
            setMessage("Extracting faces from $photoCountText for '$name'...")
            setCancelable(false)
            show()
        }

        lifecycleScope.launch {
            val indexer = ReferenceFolderIndexer(this@MainActivity)
            val folderUri = folderManager.getFolderUri()?.toString() ?: "enrolled"
            var totalFacesEnrolled = 0

            withContext(Dispatchers.IO) {
                for ((idx, uri) in uris.withIndex()) {
                    withContext(Dispatchers.Main) {
                        progressDialog.setMessage("Processing photo ${idx + 1} of ${uris.size}...")
                    }
                    val faceCrops = indexer.extractFaceCropsFromUri(uri)
                    for (faceCrop in faceCrops) {
                        try {
                            indexer.enrollSingleFaceCrop(name, faceCrop, folderUri, uri.toString())
                            totalFacesEnrolled++
                        } catch (e: Throwable) {
                            Log.e("ScanMe", "Error enrolling single face", e)
                        } finally {
                            faceCrop.recycle()
                        }
                    }
                }
            }

            progressDialog.dismiss()
            refreshCachedEmbeddings()
            updateFolderUI()

            if (totalFacesEnrolled > 0) {
                Toast.makeText(
                    this@MainActivity,
                    "Enrolled $totalFacesEnrolled reference faces for '$name' successfully!",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("No Faces Detected")
                    .setMessage("Could not find any clear faces in the $photoCountText selected. Please select photos with clearly visible faces.")
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    private fun setupHistoryList() {
        detectionAdapter = DetectionAdapter { record ->
            lifecycleScope.launch {
                val original = db.faceDao().getOriginalPhotoUri(record.photoUriString)
                PhotoZoomDialog(this@MainActivity, record.personName, record.photoUriString, original).show()
            }
        }
        binding.rvDetections.layoutManager = LinearLayoutManager(this)
        binding.rvDetections.adapter = detectionAdapter

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                db.faceDao().getAllDetectionsFlow().collectLatest { list ->
                    detectionAdapter.submitList(list)
                    binding.tvHistoryHeader.text = resources.getQuantityString(
                        R.plurals.detection_count, list.size, list.size
                    )
                    binding.btnClearHistory.isEnabled = list.isNotEmpty()
                    if (list.isEmpty()) {
                        binding.tvEmptyHistory.visibility = View.VISIBLE
                        binding.rvDetections.visibility = View.GONE
                    } else {
                        binding.tvEmptyHistory.visibility = View.GONE
                        binding.rvDetections.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun checkAndRequestPermissions() {
        val permissions = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startCamera()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun loadSavedReferenceData() {
        val folderUri = folderManager.getFolderUri()
        updateFolderUI()
        lifecycleScope.launch(Dispatchers.IO) {
            val faces = if (folderUri != null) {
                db.faceDao().getReferenceFacesForFolder(folderUri.toString())
            } else {
                db.faceDao().getReferenceFacesForFolder("enrolled")
            }
            cacheEmbeddings(faces)
            val distinctPeople = faces.map { it.personName }.distinct().size
            withContext(Dispatchers.Main) {
                binding.tvFolderStats.text = if (distinctPeople > 0) {
                    "$distinctPeople people indexed (${faces.size} photos)"
                } else {
                    if (folderUri != null) "No reference faces found in folder" else "No reference people enrolled"
                }
            }
        }
    }

    private fun updateFolderUI() {
        val name = folderManager.getFolderName()
        if (name != null) {
            binding.tvFolderName.text = name
            binding.btnChangeFolder.text = getString(R.string.btn_change_folder)
            binding.tvQuickFolderName.text = name
        } else {
            binding.tvFolderName.text = getString(R.string.no_folder_selected)
            binding.btnChangeFolder.text = getString(R.string.btn_select_folder)
            binding.tvFolderStats.text = "No reference photos loaded"
            binding.tvQuickFolderName.text = "Select Folder"
        }
    }

    private fun startIndexingReferenceFolder(folderUri: Uri) {
        if (isIndexingInProgress || FolderIndexingService.isRunning) {
            FolderIndexingService.startIndexing(this, folderUri)
            Toast.makeText(this, "Indexing queued for after the current pass", Toast.LENGTH_SHORT).show()
            return
        }
        isIndexingInProgress = true

        // Show progress in UI immediately
        binding.pbIndexing.visibility = View.VISIBLE
        binding.pbIndexing.isIndeterminate = true
        binding.btnChangeFolder.isEnabled = false
        binding.btnViewFaces.isEnabled = true
        binding.tvFolderStats.text = "Indexing in background — you can switch apps safely"

        // Hand off to ForegroundService so it survives app going to background
        FolderIndexingService.startIndexing(this, folderUri)
        Toast.makeText(this, "Indexing started — you'll get a notification when done", Toast.LENGTH_SHORT).show()
    }

    private fun cacheEmbeddings(faces: List<ReferenceFaceEntity>) {
        faceMatchGeneration.incrementAndGet()
        cachedReferenceFaces.clear()
        cachedReferenceFaces.addAll(faces)
        parsedEmbeddings.clear()
        personCentroids.clear()
        personPrimaryEntity.clear()

        for (face in faces) {
            val floats = face.embeddingCsv.split(",").mapNotNull { it.toFloatOrNull() }.toFloatArray()
            if (floats.isNotEmpty()) {
                parsedEmbeddings.add(Pair(face, floats))
            }
        }

        // Calculate normalized multi-photo centroid embedding per person for ultra-high accuracy
        val grouped = parsedEmbeddings.groupBy { it.first.personName }
        for ((name, pairList) in grouped) {
            personPrimaryEntity[name] = pairList.first().first
            val dim = pairList.first().second.size
            val centroid = FloatArray(dim)
            for ((_, vec) in pairList) {
                for (d in 0 until dim) {
                    centroid[d] += vec[d]
                }
            }
            var sumSq = 0f
            for (v in centroid) {
                sumSq += v * v
            }
            val norm = kotlin.math.sqrt(sumSq)
            if (norm > 0f) {
                for (d in 0 until dim) {
                    centroid[d] /= norm
                }
            }
            personCentroids[name] = centroid
        }
    }

    private fun compareEmbedding(
        queryEmbedding: FloatArray,
        monitor: MatchMonitor.Frame?
    ): Triple<String?, Float, ReferenceFaceEntity?> {
        val started = if (monitor != null) System.nanoTime() else 0L
        var runnerUp = Float.NEGATIVE_INFINITY
        var bestName: String? = null
        var bestScore = 0f
        var bestEntity: ReferenceFaceEntity? = null

        // 1. Compare against normalized person centroid (multi-photo averaged)
        for ((name, centroid) in personCentroids) {
            val sim = embeddingHelper.calculateCosineSimilarity(queryEmbedding, centroid)
            if (sim > bestScore) {
                if (monitor != null && bestName != name && bestName != null) {
                    runnerUp = maxOf(runnerUp, bestScore)
                }
                bestScore = sim
                bestName = name
                bestEntity = personPrimaryEntity[name]
            } else if (monitor != null && bestName != name) {
                runnerUp = maxOf(runnerUp, sim)
            }
        }

        // 2. Compare against individual reference photo embeddings to catch distinct poses
        for ((refEntity, refVec) in parsedEmbeddings) {
            val sim = embeddingHelper.calculateCosineSimilarity(queryEmbedding, refVec)
            if (sim > bestScore) {
                if (monitor != null && bestName != refEntity.personName && bestName != null) {
                    runnerUp = maxOf(runnerUp, bestScore)
                }
                bestScore = sim
                bestName = refEntity.personName
                bestEntity = refEntity
            } else if (monitor != null && bestName != refEntity.personName) {
                runnerUp = maxOf(runnerUp, sim)
            }
        }

        monitor?.comparison(started, bestScore, runnerUp, bestName != null)
        return Triple(bestName, bestScore, bestEntity)
    }

    private fun extractLiveEmbedding(bitmap: Bitmap, monitor: MatchMonitor.Frame?): FloatArray {
        if (monitor == null) return embeddingHelper.extractEmbedding(bitmap)
        val started = System.nanoTime()
        return try {
            embeddingHelper.extractEmbedding(bitmap)
        } finally {
            monitor.embedding(started)
        }
    }

    private fun calculateIOU(rect1: RectF, rect2: RectF): Float {
        val left = maxOf(rect1.left, rect2.left)
        val top = maxOf(rect1.top, rect2.top)
        val right = minOf(rect1.right, rect2.right)
        val bottom = minOf(rect1.bottom, rect2.bottom)

        if (right <= left || bottom <= top) return 0f

        val intersection = (right - left) * (bottom - top)
        val area1 = rect1.width() * rect1.height()
        val area2 = rect2.width() * rect2.height()
        val union = area1 + area2 - intersection

        return if (union > 0f) intersection / union else 0f
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()
            bindCameraUseCases()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases(): Boolean {
        faceMatchGeneration.incrementAndGet()
        if (isCameraPoweredOff) return false
        val provider = cameraProvider ?: return false
        val preview = Preview.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_16_9)
            .build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }

        val analysis = ImageAnalysis.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_16_9)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()

        analysis.setAnalyzer(cameraExecutor) { imageProxy ->
            processCameraFrame(imageProxy)
        }

        val cameraSelector = CameraSelector.Builder()
            .requireLensFacing(lensFacing)
            .build()

        isTorchOn = false

        return try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, cameraSelector, preview, analysis)
            true
        } catch (_: Exception) {
            camera = null
            Toast.makeText(this, "Failed to bind camera use cases", Toast.LENGTH_SHORT).show()
            false
        } finally {
            updateLiveCameraControls()
        }
    }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun processCameraFrame(imageProxy: ImageProxy) {
        registrationFrame.getAndSet(null)?.let { request ->
            val frame = try {
                registrationBitmap(imageProxy)
            } catch (error: Exception) {
                Log.e("ScanMe", "Could not read live registration frame", error)
                null
            }
            if (!request.complete(frame)) frame?.recycle()
        }
        if (isPaused || isCameraPoweredOff) {
            imageProxy.close()
            return
        }

        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }

        val rotation = imageProxy.imageInfo.rotationDegrees
        val inputImage = InputImage.fromMediaImage(mediaImage, rotation)

        val monitor = MatchMonitor.beginFrame(imageProxy.imageInfo.timestamp)
        var generation = 0
        var completed = false
        try {
            val detectionStarted = if (monitor != null) System.nanoTime() else 0L
            val task = liveDetector.process(inputImage)
            val faces = Tasks.await(task)
            monitor?.detection(detectionStarted, faces.size)

            val boxes = mutableListOf<FaceBox>()
            val now = System.currentTimeMillis()
            frameCounter++

            // Clean up stale body track older than 4 seconds
            if (activeBodyTrack != null && (now - activeBodyTrack!!.lastSeenTime > 4000L)) {
                activeBodyTrack = null
            }

            val previewW = binding.previewView.width.toFloat()
            val previewH = binding.previewView.height.toFloat()

            // Calculate upright dimensions based on rotation
            val isRotated = (rotation == 90 || rotation == 270)
            val uprightW = if (isRotated) imageProxy.height.toFloat() else imageProxy.width.toFloat()
            val uprightH = if (isRotated) imageProxy.width.toFloat() else imageProxy.height.toFloat()

            // PreviewView FILL_CENTER scale and center offsets
            val scale = if (uprightW > 0 && uprightH > 0) {
                maxOf(previewW / uprightW, previewH / uprightH)
            } else 1f
            val previewOffsetX = (previewW - uprightW * scale) / 2f
            val previewOffsetY = (previewH - uprightH * scale) / 2f
            val isFrontCamera = (lensFacing == CameraSelector.LENS_FACING_FRONT)

            // Matrix to accurately map upright ML Kit face boxes to PreviewView HUD overlay
            val hudMatrix = Matrix().apply {
                postScale(scale, scale)
                postTranslate(previewOffsetX, previewOffsetY)
                if (isFrontCamera) {
                    // Mirror horizontally around center of preview for front selfie camera
                    postScale(-1f, 1f, previewW / 2f, previewH / 2f)
                }
            }

            val matchTime = android.os.SystemClock.elapsedRealtime()
            generation = faceMatchGeneration.get()
            if (generation != recentMatchGeneration) {
                recentMatchGeneration = generation
                recentFaceMatches = emptyMap()
            }
            val reusedMatches = faces.mapNotNull { face ->
                val id = face.trackingId ?: return@mapNotNull null
                val match = recentFaceMatches[id] ?: return@mapNotNull null
                if (matchTime - match.checkedAt <= 250L &&
                    match.score >= matchThreshold + 0.05f &&
                    calculateIOU(RectF(face.boundingBox), match.box) >= 0.55f
                ) id to match else null
            }.toMap()
            val nextMatches = mutableMapOf<Int, RecentFaceMatch>()

            // Extract upright frame bitmap matching ML Kit coordinate space
            val uprightFrame = if (faces.size > reusedMatches.size && parsedEmbeddings.isNotEmpty()) {
                try {
                    val sensorBmp = imageProxyToBitmapSafe(imageProxy)
                    if (sensorBmp != null) {
                        if (rotation != 0) {
                            val rotMatrix = Matrix().apply { postRotate(rotation.toFloat()) }
                            val rotated = Bitmap.createBitmap(
                                sensorBmp, 0, 0, sensorBmp.width, sensorBmp.height, rotMatrix, true
                            )
                            sensorBmp.recycle()
                            rotated
                        } else {
                            sensorBmp
                        }
                    } else null
                } catch (e: Throwable) {
                    Log.e("ScanMe", "Error extracting uprightFrame", e)
                    null
                }
            } else null

            for (face in faces) {
                val box = face.boundingBox

                // Accurately map upright bounding box to PreviewView HUD overlay
                val scaledBox = RectF(box)
                hudMatrix.mapRect(scaledBox)

                var matchedName: String? = null
                val trackId = face.trackingId
                val reusedMatch = trackId?.let { reusedMatches[it] }
                var matchedScore = reusedMatch?.score ?: 0f
                var matchedEntity: ReferenceFaceEntity? = null

                if (reusedMatch != null) {
                    matchedName = reusedMatch.entity.personName
                    matchedEntity = reusedMatch.entity
                }
                if (reusedMatch == null && uprightFrame != null && parsedEmbeddings.isNotEmpty()) {
                    // 1. High-accuracy canonical eye-landmark affine alignment
                    val alignedCrop = ReferenceFolderIndexer.alignFaceCanonical(uprightFrame, face)
                    if (alignedCrop != null) {
                        try {
                            val alignedEmbedding = extractLiveEmbedding(alignedCrop, monitor)
                            val (cName, cScore, cEntity) = compareEmbedding(alignedEmbedding, monitor)
                            if (cScore > matchedScore) {
                                matchedScore = cScore
                                matchedName = cName
                                matchedEntity = cEntity
                            }
                        } catch (e: Throwable) {
                            Log.e("ScanMe", "Aligned embedding extraction failed", e)
                        } finally {
                            alignedCrop.recycle()
                        }
                    }

                    // 2. Square crop fallback with mirror flip and Euler roll tilt
                    if (matchedScore < matchThreshold) {
                        val faceCrop = ReferenceFolderIndexer.cropSquareFace(uprightFrame, box, 0f)
                        if (faceCrop != null) {
                            try {
                                val naturalEmbedding = extractLiveEmbedding(faceCrop, monitor)
                                val (cName, cScore, cEntity) = compareEmbedding(naturalEmbedding, monitor)
                                if (cScore > matchedScore) {
                                    matchedScore = cScore
                                    matchedName = cName
                                    matchedEntity = cEntity
                                }

                                // Selfie mirror flipped embedding
                                if (matchedScore < matchThreshold) {
                                    val flipMatrix = Matrix().apply { postScale(-1f, 1f) }
                                    val flippedCrop = Bitmap.createBitmap(
                                        faceCrop, 0, 0, faceCrop.width, faceCrop.height, flipMatrix, true
                                    )
                                    val flippedEmbedding = extractLiveEmbedding(flippedCrop, monitor)
                                    flippedCrop.recycle()
                                    val (fName, fScore, fEntity) = compareEmbedding(flippedEmbedding, monitor)
                                    if (fScore > matchedScore) {
                                        matchedScore = fScore
                                        matchedName = fName
                                        matchedEntity = fEntity
                                    }
                                }

                                // Roll angle aligned embedding if head is tilted
                                if (matchedScore < matchThreshold && kotlin.math.abs(face.headEulerAngleZ) > 8f) {
                                    for (angleSign in floatArrayOf(-1f, 1f)) {
                                        val angle = angleSign * face.headEulerAngleZ
                                        val rotMatrix = Matrix().apply { postRotate(angle) }
                                        val rotCrop = Bitmap.createBitmap(
                                            faceCrop, 0, 0, faceCrop.width, faceCrop.height, rotMatrix, true
                                        )
                                        val rotEmbedding = extractLiveEmbedding(rotCrop, monitor)
                                        rotCrop.recycle()
                                        val (rName, rScore, rEntity) = compareEmbedding(rotEmbedding, monitor)
                                        if (rScore > matchedScore) {
                                            matchedScore = rScore
                                            matchedName = rName
                                            matchedEntity = rEntity
                                        }
                                        if (matchedScore >= matchThreshold) break
                                    }
                                }
                            } catch (e: Throwable) {
                                Log.e("ScanMe", "Square embedding extraction failed", e)
                            } finally {
                                faceCrop.recycle()
                            }
                        }
                    }
                }

                val isDirectMatch = (matchedName != null && matchedEntity != null && matchedScore >= matchThreshold)
                monitor?.track(trackId, reusedMatch != null, isDirectMatch)
                if (isDirectMatch) {
                    if (trackId != null) {
                        nextMatches[trackId] = RecentFaceMatch(
                            entity = matchedEntity!!,
                            score = matchedScore,
                            box = RectF(box),
                            checkedAt = reusedMatch?.checkedAt ?: matchTime
                        )
                    }
                    val percent = (matchedScore * 100).toInt()
                    val torsoBox = RectF(
                        scaledBox.left - scaledBox.width() * 0.2f,
                        scaledBox.bottom,
                        scaledBox.right + scaledBox.width() * 0.2f,
                        scaledBox.bottom + scaledBox.height() * 1.4f
                    )
                    activeBodyTrack = ActiveBodyTrack(
                        personName = matchedName!!,
                        matchedEntity = matchedEntity!!,
                        lastFaceBox = scaledBox,
                        lastTorsoBox = torsoBox,
                        confidence = matchedScore,
                        lastFaceMatchTime = now,
                        lastSeenTime = now,
                        framesSinceFaceMatch = 0
                    )
                    boxes.add(FaceBox(scaledBox, "$matchedName ($percent%)", isMatched = true, isBodyTracked = false))
                    handlePositiveMatch(matchedEntity!!, matchedScore)
                } else {
                    // Check if this detected face correlates with our active tracked person
                    val track = activeBodyTrack
                    val isTrackedFaceContinuation = track != null && (now - track.lastFaceMatchTime <= 3500L) &&
                        (calculateIOU(scaledBox, track.lastFaceBox) > 0.15f ||
                         (kotlin.math.abs(scaledBox.centerX() - track.lastFaceBox.centerX()) < scaledBox.width() * 0.75f &&
                          kotlin.math.abs(scaledBox.centerY() - track.lastFaceBox.centerY()) < scaledBox.height() * 0.75f))

                    if (isTrackedFaceContinuation && track != null) {
                        track.lastFaceBox = scaledBox
                        track.lastTorsoBox = RectF(
                            scaledBox.left - scaledBox.width() * 0.2f,
                            scaledBox.bottom,
                            scaledBox.right + scaledBox.width() * 0.2f,
                            scaledBox.bottom + scaledBox.height() * 1.4f
                        )
                        track.lastSeenTime = now
                        track.framesSinceFaceMatch++

                        if (track.framesSinceFaceMatch > 2) {
                            boxes.add(FaceBox(scaledBox, "${track.personName} (Body Tracked)", isMatched = false, isBodyTracked = true))
                        } else {
                            val p = (track.confidence * 100).toInt()
                            boxes.add(FaceBox(scaledBox, "${track.personName} ($p%)", isMatched = true, isBodyTracked = false))
                        }
                    } else {
                        val percent = (matchedScore * 100).toInt()
                        val label = if (matchedName != null && percent >= 30) {
                            "Scanning $matchedName ($percent%)"
                        } else if (percent > 0) {
                            "Scanning ($percent%)"
                        } else {
                            "Scanning..."
                        }
                        boxes.add(FaceBox(scaledBox, label, isMatched = false, isBodyTracked = false))
                    }
                }
            }

            // Continuity fallback when face is turned completely away or occluded (no face detected)
            if (faces.isEmpty()) {
                val track = activeBodyTrack
                if (track != null && (now - track.lastFaceMatchTime <= 3000L)) {
                    boxes.add(FaceBox(track.lastTorsoBox, "${track.personName} (Body Tracked)", isMatched = false, isBodyTracked = true))
                }
            }

            recentFaceMatches = nextMatches
            completed = true
            uprightFrame?.recycle()

            runOnUiThread {
                if (isStealthMode) {
                    binding.overlayView.clearBoxes()
                } else {
                    binding.overlayView.updateBoxes(boxes)
                }
            }
        } catch (e: Throwable) {
            Log.e("ScanMe", "Camera frame processing error", e)
            runOnUiThread {
                binding.overlayView.clearBoxes()
            }
        } finally {
            imageProxy.close()
            monitor?.finish(generation, completed)
        }
    }

    private fun registrationBitmap(image: ImageProxy): Bitmap? {
        val bitmap = imageProxyToBitmapSafe(image) ?: return null
        val rotation = image.imageInfo.rotationDegrees
        if (rotation == 0) return bitmap
        var rotated: Bitmap? = null
        try {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            return rotated
        } finally {
            if (rotated !== bitmap) bitmap.recycle()
        }
    }

    private fun imageProxyToBitmapSafe(imageProxy: ImageProxy): Bitmap? {
        try {
            return imageProxy.toBitmap()
        } catch (e: Throwable) {
            Log.w("ScanMe", "toBitmap() failed, falling back to YuvImage decoder", e)
        }
        return try {
            val nv21 = yuv420ToNv21(imageProxy)
            val yuvImage = YuvImage(
                nv21,
                ImageFormat.NV21,
                imageProxy.width,
                imageProxy.height,
                null
            )
            val out = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, imageProxy.width, imageProxy.height), 90, out)
            val bytes = out.toByteArray()
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Throwable) {
            Log.e("ScanMe", "YuvImage fallback failed", e)
            null
        }
    }

    private fun yuv420ToNv21(image: ImageProxy): ByteArray {
        val yBuffer = image.planes[0].buffer
        val uBuffer = image.planes[1].buffer
        val vBuffer = image.planes[2].buffer

        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()

        val nv21 = ByteArray(ySize + uSize + vSize)

        yBuffer.get(nv21, 0, ySize)

        val pixelStride = image.planes[2].pixelStride
        val rowStride = image.planes[2].rowStride

        val width = image.width
        val height = image.height

        var pos = ySize
        for (row in 0 until height / 2) {
            for (col in 0 until width / 2) {
                val vIndex = row * rowStride + col * pixelStride
                val uIndex = row * image.planes[1].rowStride + col * image.planes[1].pixelStride
                nv21[pos++] = vBuffer.get(vIndex)
                nv21[pos++] = uBuffer.get(uIndex)
            }
        }
        return nv21
    }

    private fun handlePositiveMatch(entity: ReferenceFaceEntity, score: Float) {
        val now = System.currentTimeMillis()
        val lastTime = lastDetectionTimestamps[entity.personName] ?: 0L

        if (now - lastTime > THROTTLE_MS) {
            lastDetectionTimestamps[entity.personName] = now

            lifecycleScope.launch(Dispatchers.IO) {
                val record = DetectionRecordEntity(
                    personName = entity.personName,
                    photoUriString = entity.photoUriString,
                    confidence = score,
                    timestamp = now
                )
                db.faceDao().insertDetectionRecord(record)
                val count = db.faceDao().getDetectionCountForPerson(entity.personName)

                withContext(Dispatchers.Main) {
                    if (isSoundEnabled) {
                        feedbackHelper.playTone()
                    }
                    if (isVibrationEnabled) {
                        feedbackHelper.vibrate()
                    }
                    if (isNotificationEnabled) {
                        notificationHelper.notifyFaceMatched(entity.personName, score, count)
                    }

                    showMatchBanner(entity, count, score, now)

                    val bgEnabled = binding.switchBackgroundDetection.isChecked
                    if (isAppInBackground && bgEnabled) {
                        notificationHelper.notifyPeopleFound(entity.personName, 1, count)
                    }
                }
            }
        }
    }

    private fun showMatchBanner(
        entity: ReferenceFaceEntity,
        count: Int,
        score: Float,
        timestamp: Long
    ) {
        binding.cardLiveMatch.visibility = View.VISIBLE
        binding.tvMatchPersonName.text = entity.personName
        val percent = (score * 100).toInt()
        val countText = if (count == 1) "Detected 1 time" else "Detected $count times"
        binding.tvMatchCountAndScore.text = "$countText ($percent% match)"

        val timeStr = SimpleDateFormat("hh:mm:ss a", Locale.getDefault()).format(Date(timestamp))
        binding.tvMatchTimestamp.text = "Logged at $timeStr"

        Glide.with(this)
            .load(Uri.parse(entity.photoUriString))
            .centerCrop()
            .placeholder(R.drawable.badge_background)
            .into(binding.ivMatchFolderPhoto)

        binding.cardLiveMatch.setOnClickListener {
            PhotoZoomDialog(this, entity.personName, entity.photoUriString, entity.originalPhotoUriString).show()
        }

        // Auto-dismiss match banner after 7 seconds of no new match
        hideMatchBannerJob?.cancel()
        hideMatchBannerJob = lifecycleScope.launch {
            delay(7000L)
            binding.cardLiveMatch.visibility = View.GONE
        }
    }

    private fun checkForAppUpdates(isManual: Boolean) {
        if (isManual) {
            Toast.makeText(this, "Checking for updates...", Toast.LENGTH_SHORT).show()
        }
        lifecycleScope.launch {
            val updateInfo = updateManager.checkForUpdates()
            if (updateInfo.hasUpdate) {
                updateManager.showUpdateDialog(updateInfo) {
                    downloadAndApplyUpdate(updateInfo)
                }
            } else if (isManual) {
                if (updateInfo.errorMessage != null) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Update Check")
                        .setMessage("Could not fetch updates: ${updateInfo.errorMessage}")
                        .setPositiveButton("OK", null)
                        .show()
                } else {
                    val msg = if (updateInfo.assetApiUrl != null) {
                        "Current installed version: ${updateInfo.currentVersion}\nLatest available release: ${updateInfo.latestVersion}\n\nWould you like to re-download the latest APK anyway?"
                    } else {
                        "You are using the latest version (${updateInfo.currentVersion})."
                    }

                    val builder = AlertDialog.Builder(this@MainActivity)
                        .setTitle("App is Up to Date")
                        .setMessage(msg)

                    if (updateInfo.assetApiUrl != null) {
                        builder.setPositiveButton("Re-download") { _, _ ->
                            downloadAndApplyUpdate(updateInfo)
                        }
                        builder.setNegativeButton("Close", null)
                    } else {
                        builder.setPositiveButton("OK", null)
                    }
                    builder.show()
                }
            }
        }
    }

    private fun downloadAndApplyUpdate(updateInfo: UpdateInfo) {
        @Suppress("DEPRECATION")
        val progressDialog = ProgressDialog(this).apply {
            setTitle("Downloading Update")
            setMessage("Downloading ${updateInfo.latestVersion} directly...")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = 100
            progress = 0
            setCancelable(false)
            show()
        }

        lifecycleScope.launch {
            val success = updateManager.downloadAndInstallApk(updateInfo.assetApiUrl) { percent ->
                progressDialog.progress = percent
            }
            progressDialog.dismiss()
            if (!success) {
                Toast.makeText(this@MainActivity, "Download failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isAppInBackground = false
        val folderUri = folderManager.getFolderUri()
        if (folderUri != null && cachedReferenceFaces.isEmpty()) {
            loadSavedReferenceData()
        }

        // Check if service is currently indexing
        if (FolderIndexingService.isRunning) {
            isIndexingInProgress = true
            binding.pbIndexing.visibility = View.VISIBLE
            if (FolderIndexingService.lastProgressTotal > 0) {
                binding.pbIndexing.isIndeterminate = false
                binding.pbIndexing.max = FolderIndexingService.lastProgressTotal
                binding.pbIndexing.progress = FolderIndexingService.lastProgressCurrent
                binding.tvFolderStats.text = "Indexing ${FolderIndexingService.lastProgressCurrent}/${FolderIndexingService.lastProgressTotal}: ${FolderIndexingService.lastProgressFileName}"
            } else {
                binding.pbIndexing.isIndeterminate = true
                binding.tvFolderStats.text = "Indexing in progress..."
            }
            binding.btnChangeFolder.isEnabled = false
            binding.btnViewFaces.isEnabled = true
        }

        // Re-register receiver for live progress and completion broadcasts
        val filter = IntentFilter().apply {
            addAction(FolderIndexingService.ACTION_PROGRESS)
            addAction(FolderIndexingService.ACTION_DONE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(indexingReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(indexingReceiver, filter)
        }
    }

    override fun onPause() {
        super.onPause()
        isAppInBackground = true
        try { unregisterReceiver(indexingReceiver) } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        embeddingHelper.close()
        feedbackHelper.release()
        cameraExecutor.shutdown()
    }
}
