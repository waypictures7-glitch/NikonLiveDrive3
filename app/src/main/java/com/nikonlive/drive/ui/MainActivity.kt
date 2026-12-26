package com.nikonlive.drive.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.EditText
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.google.gson.Gson
import com.nikonlive.drive.R
import com.nikonlive.drive.camera.NikonUsbManager
import com.nikonlive.drive.data.LightroomPresetParser
import com.nikonlive.drive.data.PresetRepository
import com.nikonlive.drive.data.SettingsRepository
import com.nikonlive.drive.databinding.ActivityMainBinding
import com.nikonlive.drive.drive.PhotoUploadWorker
import com.nikonlive.drive.editor.ImageProcessor
import com.nikonlive.drive.editor.LightroomEngine
import com.nikonlive.drive.model.EditParams
import com.nikonlive.drive.model.EditPreset
import com.nikonlive.drive.model.PhotoItem
import com.nikonlive.drive.model.StorageSourceMode
import com.nikonlive.drive.model.UploadStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var nikonUsbManager: NikonUsbManager
    private lateinit var presetRepo: PresetRepository
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var filmstripAdapter: PhotoFilmstripAdapter
    private lateinit var presetAdapter: PresetChipAdapter

    private val gson = Gson()
    private val photos = mutableListOf<PhotoItem>()
    private var selectedIndex: Int = -1
    private var basePreviewBitmap: Bitmap? = null
    private var facePreviewBitmap: Bitmap? = null
    private var faceRenderJob: Job? = null
    private var activePreset: EditPreset? = null

    private var activeColorTool: ColorTool = ColorTool.EXPOSURE
    private var isUpdatingSlider = false
    private var queuedCount = 0
    private var uploadedCount = 0

    private enum class ColorTool(val label: String) {
        EXPOSURE("Exposure"),
        FACE_BRIGHTEN("Wajah"),
        CONTRAST("Kontras"),
        HIGHLIGHTS("Highlight"),
        SHADOWS("Shadow"),
        SATURATION("Saturasi"),
        TEMP("Suhu WB"),
        TINT("Tint")
    }

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Optional permission */ }

    private val importPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) importFromGalleryUris(uris)
    }

    private val importLrPresetLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) importLightroomPresets(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        presetRepo = PresetRepository(this)
        settingsRepo = SettingsRepository(this)
        nikonUsbManager = NikonUsbManager(this)

        requestNotificationPermissionIfNeeded()
        setupFilmstrip()
        setupPresets()
        setupEditorControls()
        setupTopBarAndActions()
        observeCamera()
        applyStorageSourceModeUi()
        nikonUsbManager.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        nikonUsbManager.scanConnectedDevices()
    }

    override fun onDestroy() {
        nikonUsbManager.stop()
        super.onDestroy()
    }

    private fun applyStorageSourceModeUi() {
        // All 3 DigiCam-style storage modes keep Nikon USB OTG active and allow gallery import
        binding.btnImportPhoto.visibility = View.VISIBLE
        refreshCameraStatusHeader()
    }

    private fun refreshCameraStatusHeader() {
        val cam = nikonUsbManager.connectedCamera.value
        if (cam != null) {
            val modeShort = when (settingsRepo.load().storageSourceMode) {
                StorageSourceMode.CAMERA_ONLY -> "Kamera Only"
                StorageSourceMode.SMARTPHONE_ONLY -> "HP Only"
                StorageSourceMode.BOTH -> "Kamera+HP"
            }
            val count = nikonUsbManager.liveFileCount.value
            val countPart = if (count > 0) " • $count file" else ""
            binding.tvCameraStatus.text = "${cam.displayLabel()}$countPart • $modeShort"
            binding.viewCameraDot.setBackgroundColor(Color.parseColor("#22C55E"))
        } else {
            binding.tvCameraStatus.text = getString(R.string.camera_disconnected)
            binding.viewCameraDot.setBackgroundColor(Color.parseColor("#EF4444"))
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun setupFilmstrip() {
        filmstripAdapter = PhotoFilmstripAdapter { index ->
            selectPhoto(index)
        }
        binding.rvFilmstrip.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvFilmstrip.adapter = filmstripAdapter
    }

    private fun setupPresets() {
        presetAdapter = PresetChipAdapter(
            onApply = { preset ->
                activePreset = preset
                presetAdapter.setActive(preset.id)
                applyPresetToSelected(preset)
            },
            onLongClick = { preset ->
                if (!preset.isBuiltIn) {
                    AlertDialog.Builder(this)
                        .setTitle("Hapus Preset?")
                        .setMessage("Hapus preset \"${preset.name}\"?")
                        .setPositiveButton("Hapus") { _, _ ->
                            presetRepo.deleteUserPreset(preset.id)
                            refreshPresets()
                        }
                        .setNegativeButton("Batal", null)
                        .show()
                }
            }
        )
        binding.rvPresets.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvPresets.adapter = presetAdapter
        refreshPresets()
    }

    private fun refreshPresets() {
        presetAdapter.submit(presetRepo.getAllPresets(), activePreset?.id)
    }

    private fun setupTopBarAndActions() {
        binding.tvCameraStatus.setOnClickListener {
            nikonUsbManager.scanConnectedDevices()
            showCompactPill("Memeriksa foto baru dari Nikon…", "#FFE100")
        }
        binding.tvCameraStatus.setOnLongClickListener {
            nikonUsbManager.pullLatestPhotoFromCamera()
            showCompactPill("Menarik 1 foto terakhir dari SD Nikon…", "#FFE100")
            true
        }
        binding.btnSyncCamera.setOnClickListener {
            nikonUsbManager.scanConnectedDevices()
            showCompactPill("Memeriksa foto baru dari Nikon…", "#FFE100")
        }
        binding.btnSyncCamera.setOnLongClickListener {
            nikonUsbManager.pullLatestPhotoFromCamera()
            showCompactPill("Menarik 1 foto terakhir dari SD Nikon…", "#FFE100")
            true
        }
        binding.btnSettings.setOnClickListener {
            val dlg = SettingsDialogFragment()
            dlg.onSettingsSaved = { applyStorageSourceModeUi() }
            dlg.show(supportFragmentManager, "settings")
        }
        binding.btnQrCode.setOnClickListener {
            QrCodeDialogFragment().show(supportFragmentManager, "qrcode")
        }
        binding.btnImportPhoto.setOnClickListener {
            importPhotoLauncher.launch("image/*")
        }
        binding.btnImportLrPreset.setOnClickListener {
            importLrPresetLauncher.launch(arrayOf("*/*"))
        }
        binding.btnSavePreset.setOnClickListener {
            promptSavePreset()
        }
        binding.btnApplyEdit.setOnClickListener {
            applyCurrentEditKeepingEditable()
        }
        binding.btnSendDrive.setOnClickListener {
            enqueueSelectedPhotoUpload()
        }
        binding.btnResetEdit.setOnClickListener {
            val photo = currentPhoto() ?: return@setOnClickListener
            photo.editParams = EditParams()
            photo.uploadStatus = UploadStatus.NEW
            syncEditorUiToPhoto(photo)
            filmstripAdapter.notifyItemChanged(selectedIndex)
        }
        binding.btnDeletePhoto.setOnClickListener {
            deleteSelectedPhotoFromAppOnly()
        }
    }

    private fun importLightroomPresets(uris: List<Uri>) {
        lifecycleScope.launch {
            var importedCount = 0
            var lastPreset: EditPreset? = null
            withContext(Dispatchers.IO) {
                for (uri in uris) {
                    try {
                        val fileName = getDisplayName(uri) ?: "Preset_LR"
                        val cleanName = fileName
                            .substringBeforeLast('.')
                            .trim()
                            .ifEmpty { "Preset LR" }
                        val parsed = contentResolver.openInputStream(uri)?.use { stream ->
                            LightroomPresetParser.parseFromStream(stream)
                        }
                        if (parsed != null) {
                            lastPreset = presetRepo.saveUserPreset(cleanName, parsed)
                            importedCount++
                        }
                    } catch (_: Exception) {
                        // Skip unreadable files
                    }
                }
            }
            if (importedCount > 0) {
                activePreset = lastPreset
                refreshPresets()
                lastPreset?.let { applyPresetToSelected(it) }
                showCompactPill("✓ $importedCount preset Lightroom (.DNG/.XMP) ditambahkan!", "#22C55E")
            } else {
                Toast.makeText(
                    this@MainActivity,
                    "Tidak ditemukan metadata Lightroom di file tersebut. Pastikan pilih file .dng atau .xmp hasil ekstrak.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun getDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun setupEditorControls() {
        binding.btnTabColor.setOnClickListener {
            binding.panelColor.visibility = View.VISIBLE
            binding.panelCrop.visibility = View.GONE
            binding.cropOverlay.visibility = View.GONE
            binding.btnTabColor.setTextColor(ContextCompat.getColor(this, R.color.nikon_yellow))
            binding.btnTabCrop.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }
        binding.btnTabCrop.setOnClickListener {
            binding.panelColor.visibility = View.GONE
            binding.panelCrop.visibility = View.VISIBLE
            if (currentPhoto() != null) binding.cropOverlay.visibility = View.VISIBLE
            binding.btnTabCrop.setTextColor(ContextCompat.getColor(this, R.color.nikon_yellow))
            binding.btnTabColor.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }

        binding.chipGroupColorTool.setOnCheckedStateChangeListener { _, checkedIds ->
            activeColorTool = when (checkedIds.firstOrNull()) {
                R.id.chipExposure -> ColorTool.EXPOSURE
                R.id.chipFaceBrighten -> ColorTool.FACE_BRIGHTEN
                R.id.chipContrast -> ColorTool.CONTRAST
                R.id.chipHighlights -> ColorTool.HIGHLIGHTS
                R.id.chipShadows -> ColorTool.SHADOWS
                R.id.chipSaturation -> ColorTool.SATURATION
                R.id.chipTemp -> ColorTool.TEMP
                R.id.chipTint -> ColorTool.TINT
                else -> ColorTool.EXPOSURE
            }
            binding.tvSliderLabel.text = activeColorTool.label
            currentPhoto()?.let { syncColorSlider(it.editParams) }
        }

        binding.seekColorValue.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isUpdatingSlider) return
                val photo = currentPhoto() ?: return
                val p = photo.editParams
                if (activeColorTool == ColorTool.FACE_BRIGHTEN) {
                    val faceVal = progress.coerceIn(0, 100).toFloat()
                    photo.editParams = p.copy(faceBrighten = faceVal)
                } else {
                    val delta = (progress - 100).toFloat()
                    photo.editParams = when (activeColorTool) {
                        ColorTool.EXPOSURE -> p.copy(exposure = delta / 50f)
                        ColorTool.CONTRAST -> p.copy(contrast = delta)
                        ColorTool.HIGHLIGHTS -> p.copy(highlights = delta)
                        ColorTool.SHADOWS -> p.copy(shadows = delta)
                        ColorTool.SATURATION -> p.copy(saturation = delta)
                        ColorTool.TEMP -> p.copy(temperature = delta)
                        ColorTool.TINT -> p.copy(tint = delta)
                        ColorTool.FACE_BRIGHTEN -> p
                    }
                }
                if (photo.uploadStatus == UploadStatus.NEW) {
                    photo.uploadStatus = UploadStatus.EDITED
                    filmstripAdapter.notifyItemChanged(selectedIndex)
                }
                updateSliderValueText(photo.editParams)
                applyLivePreviewTransform(photo.editParams)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        binding.chipGroupAspect.setOnCheckedStateChangeListener { _, checkedIds ->
            val ratio = when (checkedIds.firstOrNull()) {
                R.id.chipRatio1x1 -> 1f
                R.id.chipRatio4x5 -> 4f / 5f
                R.id.chipRatio3x2 -> 3f / 2f
                R.id.chipRatio16x9 -> 16f / 9f
                else -> null
            }
            binding.cropOverlay.setAspectRatio(ratio)
        }

        binding.cropOverlay.onCropChanged = { l, t, r, b ->
            currentPhoto()?.let { photo ->
                photo.editParams = photo.editParams.copy(
                    cropLeft = l, cropTop = t, cropRight = r, cropBottom = b
                )
            }
        }

        binding.seekTilt.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isUpdatingSlider) return
                val photo = currentPhoto() ?: return
                val tilt = (progress - 45).toFloat()
                photo.editParams = photo.editParams.copy(tiltDegrees = tilt)
                binding.tvTiltValue.text = "${tilt.roundToInt()}°"
                applyLivePreviewTransform(photo.editParams)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        binding.btnRotate90.setOnClickListener {
            val photo = currentPhoto() ?: return@setOnClickListener
            val nextStep = (photo.editParams.rotate90Steps + 1) % 4
            photo.editParams = photo.editParams.copy(rotate90Steps = nextStep)
            applyLivePreviewTransform(photo.editParams)
        }
    }

    private fun observeCamera() {
        lifecycleScope.launch {
            nikonUsbManager.connectedCamera.collect {
                refreshCameraStatusHeader()
            }
        }

        lifecycleScope.launch {
            nikonUsbManager.liveFileCount.collect {
                refreshCameraStatusHeader()
            }
        }

        lifecycleScope.launch {
            var isFirstStatus = true
            nikonUsbManager.statusLog.collect { msg ->
                if (isFirstStatus) {
                    isFirstStatus = false
                    return@collect
                }
                if (msg.isNotBlank() && msg != "Kamera Nikon belum terkoneksi") {
                    val color = when {
                        msg.startsWith("✓") || msg.startsWith("Siap") -> "#22C55E"
                        msg.startsWith("Error") || msg.startsWith("Gagal") || msg.startsWith("Izin") -> "#EF4444"
                        else -> "#FFE100"
                    }
                    showCompactPill(msg, color)
                }
            }
        }

        lifecycleScope.launch {
            nikonUsbManager.newPhotos.collect { incoming ->
                addIncomingPhoto(incoming)
            }
        }
    }

    private fun addIncomingPhoto(photo: PhotoItem) {
        if (binding.switchAutoPreset.isChecked && activePreset != null) {
            photo.editParams = activePreset!!.params.copyColorOnlyTo(photo.editParams)
            photo.uploadStatus = UploadStatus.EDITED
        }
        photos.add(0, photo)
        val newIndex = 0
        filmstripAdapter.submitPhotos(photos, newIndex)
        binding.rvFilmstrip.scrollToPosition(0)
        selectPhoto(newIndex)
        showCompactPill("Foto baru masuk: ${photo.originalName}", "#FFE100")
    }

    private fun importFromGalleryUris(uris: List<Uri>) {
        lifecycleScope.launch {
            val importedList = withContext(Dispatchers.IO) {
                val dir = File(filesDir, "sessions/current").apply { mkdirs() }
                val list = mutableListOf<PhotoItem>()
                for (uri in uris) {
                    val dest = File(dir, "IMP_${System.currentTimeMillis()}_${list.size}.jpg")
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(dest).use { output -> input.copyTo(output) }
                    }
                    if (dest.exists() && dest.length() > 0L) {
                        list.add(
                            PhotoItem(
                                id = UUID.randomUUID().toString(),
                                localPath = dest.absolutePath,
                                originalName = getDisplayName(uri) ?: dest.name,
                                cameraModel = nikonUsbManager.connectedCamera.value?.modelName ?: "Nikon",
                                capturedAtMillis = System.currentTimeMillis()
                            )
                        )
                    }
                }
                list
            }
            for (item in importedList) {
                addIncomingPhoto(item)
            }
        }
    }

    private fun selectPhoto(index: Int) {
        if (index !in photos.indices) {
            selectedIndex = -1
            binding.ivPreview.setImageBitmap(null)
            binding.tvEmptyHint.visibility = View.VISIBLE
            binding.cropOverlay.visibility = View.GONE
            return
        }
        selectedIndex = index
        filmstripAdapter.updateSelection(index)
        val photo = photos[index]
        binding.tvEmptyHint.visibility = View.GONE

        lifecycleScope.launch {
            faceRenderJob?.cancel()
            val bmp = withContext(Dispatchers.IO) {
                ImageProcessor.decodeSampledBitmap(photo.localPath, maxDimension = 960)
            }
            facePreviewBitmap = null
            basePreviewBitmap = bmp
            binding.ivPreview.setImageBitmap(bmp)
            syncEditorUiToPhoto(photo)
        }
    }

    private fun syncEditorUiToPhoto(photo: PhotoItem) {
        syncColorSlider(photo.editParams)
        isUpdatingSlider = true
        binding.seekTilt.progress = (photo.editParams.tiltDegrees.roundToInt() + 45).coerceIn(0, 90)
        binding.tvTiltValue.text = "${photo.editParams.tiltDegrees.roundToInt()}°"
        isUpdatingSlider = false

        binding.cropOverlay.setNormalizedCrop(
            photo.editParams.cropLeft,
            photo.editParams.cropTop,
            photo.editParams.cropRight,
            photo.editParams.cropBottom
        )
        applyLivePreviewTransform(photo.editParams)
    }

    private fun syncColorSlider(p: EditParams) {
        isUpdatingSlider = true
        if (activeColorTool == ColorTool.FACE_BRIGHTEN) {
            binding.seekColorValue.max = 100
            binding.seekColorValue.progress = p.faceBrighten.roundToInt().coerceIn(0, 100)
        } else {
            binding.seekColorValue.max = 200
            val progress = when (activeColorTool) {
                ColorTool.EXPOSURE -> (p.exposure * 50f + 100f).roundToInt()
                ColorTool.CONTRAST -> (p.contrast + 100f).roundToInt()
                ColorTool.HIGHLIGHTS -> (p.highlights + 100f).roundToInt()
                ColorTool.SHADOWS -> (p.shadows + 100f).roundToInt()
                ColorTool.SATURATION -> (p.saturation + 100f).roundToInt()
                ColorTool.TEMP -> (p.temperature + 100f).roundToInt()
                ColorTool.TINT -> (p.tint + 100f).roundToInt()
                ColorTool.FACE_BRIGHTEN -> 0
            }.coerceIn(0, 200)
            binding.seekColorValue.progress = progress
        }
        updateSliderValueText(p)
        isUpdatingSlider = false
    }

    private fun updateSliderValueText(p: EditParams) {
        binding.tvSliderValue.text = when (activeColorTool) {
            ColorTool.EXPOSURE -> String.format("%.1f", p.exposure)
            ColorTool.FACE_BRIGHTEN -> "${p.faceBrighten.roundToInt()}%"
            ColorTool.CONTRAST -> p.contrast.roundToInt().toString()
            ColorTool.HIGHLIGHTS -> p.highlights.roundToInt().toString()
            ColorTool.SHADOWS -> p.shadows.roundToInt().toString()
            ColorTool.SATURATION -> p.saturation.roundToInt().toString()
            ColorTool.TEMP -> p.temperature.roundToInt().toString()
            ColorTool.TINT -> p.tint.roundToInt().toString()
        }
    }

    private fun applyLivePreviewTransform(p: EditParams) {
        binding.ivPreview.colorFilter = ColorMatrixColorFilter(ImageProcessor.buildColorMatrix(p))
        binding.ivPreview.rotation = (p.rotate90Steps * 90f) + p.tiltDegrees

        val base = basePreviewBitmap ?: return
        if (base.isRecycled) return
        if (!p.needsPixelPipeline()) {
            faceRenderJob?.cancel()
            facePreviewBitmap = null
            binding.ivPreview.setImageBitmap(base)
        } else {
            faceRenderJob?.cancel()
            val paramsSnapshot = p.copy()
            faceRenderJob = lifecycleScope.launch {
                val processed = withContext(Dispatchers.Default) {
                    try {
                        LightroomEngine.applyRecipeAndFace(base, paramsSnapshot)
                    } catch (_: Throwable) {
                        base
                    }
                }
                if (!processed.isRecycled) {
                    facePreviewBitmap = processed
                    binding.ivPreview.setImageBitmap(processed)
                }
            }
        }
    }

    private fun applyPresetToSelected(preset: EditPreset) {
        val photo = currentPhoto() ?: return
        photo.editParams = preset.params.copyColorOnlyTo(photo.editParams)
        if (photo.uploadStatus == UploadStatus.NEW) {
            photo.uploadStatus = UploadStatus.EDITED
            filmstripAdapter.notifyItemChanged(selectedIndex)
        }
        syncEditorUiToPhoto(photo)
        showCompactPill("Preset diterapkan: ${preset.name}", "#FFE100")
    }

    /**
     * "Terapkan" button on screen: commits active edit/preset to the current photo
     * while keeping all color & face sliders fully editable for further fine-tuning.
     */
    private fun applyCurrentEditKeepingEditable() {
        val photo = currentPhoto()
        if (photo == null) {
            Toast.makeText(this, "Pilih foto terlebih dahulu", Toast.LENGTH_SHORT).show()
            return
        }
        photo.uploadStatus = UploadStatus.EDITED
        filmstripAdapter.notifyItemChanged(selectedIndex)
        applyLivePreviewTransform(photo.editParams)
        // Return focus smoothly to color tab so user can continue fine-tuning anytime
        if (binding.panelCrop.visibility == View.VISIBLE) {
            binding.panelCrop.visibility = View.GONE
            binding.cropOverlay.visibility = View.GONE
            binding.panelColor.visibility = View.VISIBLE
            binding.btnTabColor.setTextColor(ContextCompat.getColor(this, R.color.nikon_yellow))
            binding.btnTabCrop.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }
        showCompactPill("✓ Edit diterapkan — warna tetap bisa diatur ulang", "#22C55E")
    }

    private fun promptSavePreset() {
        val photo = currentPhoto()
        if (photo == null) {
            Toast.makeText(this, "Pilih foto terlebih dahulu", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply {
            hint = "Nama preset (mis. Akad Cerah)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        AlertDialog.Builder(this)
            .setTitle("Simpan Preset Editing")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    val saved = presetRepo.saveUserPreset(name, photo.editParams)
                    activePreset = saved
                    refreshPresets()
                    showCompactPill("Preset \"$name\" tersimpan", "#22C55E")
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun enqueueSelectedPhotoUpload() {
        val photo = currentPhoto()
        if (photo == null) {
            Toast.makeText(this, "Belum ada foto dipilih", Toast.LENGTH_SHORT).show()
            return
        }
        val settings = settingsRepo.load()
        if (settings.driveFolderUrl.isBlank() && settings.driveFolderId.isBlank()) {
            Toast.makeText(this, "Isi link folder Google Drive di Pengaturan (⚙) dulu", Toast.LENGTH_LONG).show()
            SettingsDialogFragment().show(supportFragmentManager, "settings")
            return
        }

        photo.uploadStatus = UploadStatus.QUEUED
        queuedCount++
        updateQueueHeader()
        filmstripAdapter.notifyItemChanged(selectedIndex)

        val request = OneTimeWorkRequestBuilder<PhotoUploadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .setInputData(
                workDataOf(
                    PhotoUploadWorker.KEY_PHOTO_ID to photo.id,
                    PhotoUploadWorker.KEY_SOURCE_PATH to photo.localPath,
                    PhotoUploadWorker.KEY_CAMERA_MODEL to (photo.cameraModel ?: "Nikon"),
                    PhotoUploadWorker.KEY_EDIT_PARAMS_JSON to gson.toJson(photo.editParams)
                )
            )
            .build()

        val wm = WorkManager.getInstance(this)
        wm.enqueue(request)

        wm.getWorkInfoByIdLiveData(request.id).observe(this) { info ->
            if (info == null) return@observe
            val idx = photos.indexOfFirst { it.id == photo.id }
            when (info.state) {
                WorkInfo.State.RUNNING -> {
                    if (idx >= 0) {
                        photos[idx].uploadStatus = UploadStatus.UPLOADING
                        filmstripAdapter.notifyItemChanged(idx)
                    }
                }
                WorkInfo.State.SUCCEEDED -> {
                    queuedCount = (queuedCount - 1).coerceAtLeast(0)
                    uploadedCount++
                    updateQueueHeader()
                    val name = info.outputData.getString(PhotoUploadWorker.KEY_UPLOADED_NAME) ?: "Foto"
                    if (idx >= 0) {
                        photos[idx].uploadStatus = UploadStatus.UPLOADED
                        photos[idx].uploadedFileName = name
                        filmstripAdapter.notifyItemChanged(idx)
                    }
                    showCompactPill("✓ Masuk Drive: $name", "#22C55E")
                }
                WorkInfo.State.FAILED -> {
                    queuedCount = (queuedCount - 1).coerceAtLeast(0)
                    updateQueueHeader()
                    val err = info.outputData.getString(PhotoUploadWorker.KEY_ERROR) ?: "Gagal kirim"
                    if (idx >= 0) {
                        photos[idx].uploadStatus = UploadStatus.FAILED
                        filmstripAdapter.notifyItemChanged(idx)
                    }
                    showCompactPill("✕ $err", "#EF4444")
                }
                else -> Unit
            }
        }

        showCompactPill("Mengirim di latar belakang… lanjut edit foto lain!", "#3B82F6")

        val nextIdx = photos.indexOfFirst { it.uploadStatus == UploadStatus.NEW || it.uploadStatus == UploadStatus.EDITED }
        if (nextIdx >= 0 && nextIdx != selectedIndex) {
            selectPhoto(nextIdx)
        }
    }

    /**
     * Deletes the photo ONLY from the app's active list (and its temporary internal cache copy).
     * Never deletes original files saved in Smartphone public storage / Gallery.
     */
    private fun deleteSelectedPhotoFromAppOnly() {
        if (selectedIndex !in photos.indices) return
        val removed = photos.removeAt(selectedIndex)
        val internalSessionsRoot = File(filesDir, "sessions").canonicalPath
        val targetFile = File(removed.localPath)
        if (targetFile.canonicalPath.startsWith(internalSessionsRoot)) {
            targetFile.delete()
        }
        val nextSelect = if (photos.isEmpty()) -1 else selectedIndex.coerceAtMost(photos.lastIndex)
        filmstripAdapter.submitPhotos(photos, nextSelect)
        selectPhoto(nextSelect)
        showCompactPill("Dihapus dari aplikasi (file di HP tetap aman)", "#9AA4B2")
    }

    private fun updateQueueHeader() {
        binding.tvUploadQueueStatus.text = "Antrean: $queuedCount • Terkirim: $uploadedCount"
    }

    private fun showCompactPill(message: String, hexColor: String) {
        binding.tvCompactNotification.text = message
        binding.tvCompactNotification.setTextColor(Color.parseColor(hexColor))
        binding.tvCompactNotification.visibility = View.VISIBLE
        lifecycleScope.launch {
            delay(2600)
            binding.tvCompactNotification.visibility = View.GONE
        }
    }

    private fun currentPhoto(): PhotoItem? = photos.getOrNull(selectedIndex)
}
