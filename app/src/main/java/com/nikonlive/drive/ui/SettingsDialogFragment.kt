package com.nikonlive.drive.ui

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.DialogFragment
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope
import com.nikonlive.drive.data.SettingsRepository
import com.nikonlive.drive.databinding.DialogSettingsBinding
import com.nikonlive.drive.drive.DriveLinkParser
import com.nikonlive.drive.model.StorageSourceMode
import com.nikonlive.drive.model.WatermarkPosition
import com.nikonlive.drive.model.WatermarkType
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

class SettingsDialogFragment : DialogFragment() {

    var onSettingsSaved: (() -> Unit)? = null

    private var _binding: DialogSettingsBinding? = null
    private val binding get() = _binding!!

    private lateinit var settingsRepo: SettingsRepository
    private var selectedWatermarkPath: String = ""

    private val longEdgeLabels = listOf(
        "2048px (Lightroom Standar — Cepat)",
        "2560px (HD Web Tajam)",
        "1600px (Super Ringan)",
        "Resolusi Asli (Full)"
    )
    private val longEdgeValues = listOf(2048, 2560, 1600, 0)

    private val signInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            updateAccountUi()
            Toast.makeText(requireContext(), "Akun Google Drive tersambung", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(requireContext(), "Login Google dibatalkan atau SHA-1 belum cocok", Toast.LENGTH_LONG).show()
        }
    }

    private val watermarkPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) copyWatermarkToInternal(uri)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        settingsRepo = SettingsRepository(requireContext())
        val current = settingsRepo.load()
        selectedWatermarkPath = current.watermarkImagePath

        updateAccountUi()

        binding.btnGoogleSignIn.setOnClickListener {
            val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestEmail()
                .requestScopes(Scope("https://www.googleapis.com/auth/drive"))
                .build()
            val client = GoogleSignIn.getClient(requireContext(), gso)
            signInLauncher.launch(client.signInIntent)
        }

        binding.etDriveLink.setText(current.driveFolderUrl)
        binding.etEventTitle.setText(current.eventTitle)
        binding.etRenamePrefix.setText(current.renamePrefix)
        binding.cbIncludeCameraModel.isChecked = current.includeCameraModelInName
        binding.cbWatermarkEnabled.isChecked = current.watermarkEnabled
        binding.etWatermarkText.setText(current.watermarkText)

        // Storage / Source Mode Spinner
        val sourceLabels = StorageSourceMode.entries.map { it.label }
        binding.spinnerStorageSource.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            sourceLabels
        )
        val srcIdx = StorageSourceMode.entries.indexOf(current.storageSourceMode).let { if (it >= 0) it else 2 }
        binding.spinnerStorageSource.setSelection(srcIdx)
        binding.spinnerStorageSource.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val mode = StorageSourceMode.entries[pos]
                binding.panelSmartphoneScale.visibility =
                    if (mode == StorageSourceMode.CAMERA_ONLY) View.GONE else View.VISIBLE
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        // Smartphone Save Scale (10%..100% mapped to 0..90)
        val initialPhoneScale = current.smartphoneSaveScalePercent.coerceIn(10, 100)
        binding.seekSmartphoneScale.progress = initialPhoneScale - 10
        binding.tvSmartphoneScale.text = "$initialPhoneScale%"
        binding.seekSmartphoneScale.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.tvSmartphoneScale.text = "${progress + 10}%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        // Watermark Type Spinner (Text vs PNG/JPG/SVG)
        val typeLabels = WatermarkType.entries.map { it.label }
        binding.spinnerWatermarkType.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            typeLabels
        )
        binding.spinnerWatermarkType.setSelection(WatermarkType.entries.indexOf(current.watermarkType))
        binding.spinnerWatermarkType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val isImage = WatermarkType.entries[pos] == WatermarkType.IMAGE
                binding.panelWatermarkImage.visibility = if (isImage) View.VISIBLE else View.GONE
                binding.etWatermarkText.visibility = if (isImage) View.GONE else View.VISIBLE
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        binding.tvWatermarkFileName.text = if (selectedWatermarkPath.isNotBlank()) {
            File(selectedWatermarkPath).name
        } else {
            "Belum dipilih"
        }

        binding.btnPickWatermarkImage.setOnClickListener {
            watermarkPickerLauncher.launch(arrayOf("image/*", "image/svg+xml"))
        }

        // Watermark Position Spinner
        val posLabels = WatermarkPosition.entries.map { it.label }
        binding.spinnerWatermarkPos.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            posLabels
        )
        val posIdx = WatermarkPosition.entries.indexOf(current.watermarkPosition).let { if (it >= 0) it else 0 }
        binding.spinnerWatermarkPos.setSelection(posIdx)

        // Watermark Scale 0%..100%
        val initialScale = current.watermarkScalePercent.coerceIn(0, 100)
        binding.seekWatermarkScale.progress = initialScale
        binding.tvWatermarkScale.text = "$initialScale%"
        binding.seekWatermarkScale.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.tvWatermarkScale.text = "$progress%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        // Watermark Opacity (10%..100% mapped to 0..90)
        val initialOpacityPct = ((current.watermarkOpacity / 255f) * 100f).roundToInt().coerceIn(10, 100)
        binding.seekWatermarkOpacity.progress = initialOpacityPct - 10
        binding.tvWatermarkOpacity.text = "$initialOpacityPct%"
        binding.seekWatermarkOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.tvWatermarkOpacity.text = "${progress + 10}%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        // Long Edge Resize Spinner
        binding.spinnerLongEdge.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            longEdgeLabels
        )
        val idx = longEdgeValues.indexOf(current.maxLongEdgePx).let { if (it >= 0) it else 0 }
        binding.spinnerLongEdge.setSelection(idx)

        // JPEG Quality SeekBar (50..100 mapped to 0..50)
        val initialQ = current.jpegQuality.coerceIn(50, 100)
        binding.seekJpegQuality.progress = initialQ - 50
        binding.tvJpegQuality.text = "$initialQ%"
        binding.seekJpegQuality.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.tvJpegQuality.text = "${progress + 50}%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        binding.btnSaveSettings.setOnClickListener {
            val rawLink = binding.etDriveLink.text.toString().trim()
            val extractedId = DriveLinkParser.extractFolderId(rawLink).orEmpty()
            val opacityPct = binding.seekWatermarkOpacity.progress + 10
            val opacityAlpha = ((opacityPct / 100f) * 255f).roundToInt().coerceIn(25, 255)

            val updated = current.copy(
                driveFolderUrl = rawLink,
                driveFolderId = extractedId,
                eventTitle = binding.etEventTitle.text.toString().trim().ifEmpty { "Galeri Live Event" },
                storageSourceMode = StorageSourceMode.entries[binding.spinnerStorageSource.selectedItemPosition],
                smartphoneSaveScalePercent = binding.seekSmartphoneScale.progress + 10,
                renamePrefix = binding.etRenamePrefix.text.toString().trim().ifEmpty { "EVENT_" },
                includeCameraModelInName = binding.cbIncludeCameraModel.isChecked,
                watermarkEnabled = binding.cbWatermarkEnabled.isChecked,
                watermarkType = WatermarkType.entries[binding.spinnerWatermarkType.selectedItemPosition],
                watermarkText = binding.etWatermarkText.text.toString().trim(),
                watermarkImagePath = selectedWatermarkPath,
                watermarkScalePercent = binding.seekWatermarkScale.progress,
                watermarkOpacity = opacityAlpha,
                watermarkPosition = WatermarkPosition.entries[binding.spinnerWatermarkPos.selectedItemPosition],
                maxLongEdgePx = longEdgeValues[binding.spinnerLongEdge.selectedItemPosition],
                jpegQuality = binding.seekJpegQuality.progress + 50
            )
            settingsRepo.save(updated)
            onSettingsSaved?.invoke()
            Toast.makeText(requireContext(), "Pengaturan disimpan", Toast.LENGTH_SHORT).show()
            dismiss()
        }
    }

    private fun copyWatermarkToInternal(uri: Uri) {
        try {
            val cr = requireContext().contentResolver
            val mime = cr.getType(uri).orEmpty()
            var displayName = "watermark.png"
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrBlank()) displayName = name
                }
            }
            val ext = when {
                mime.contains("svg", ignoreCase = true) || displayName.endsWith(".svg", ignoreCase = true) -> "svg"
                displayName.endsWith(".jpg", ignoreCase = true) || displayName.endsWith(".jpeg", ignoreCase = true) -> "jpg"
                displayName.endsWith(".webp", ignoreCase = true) -> "webp"
                else -> "png"
            }
            val wmDir = File(requireContext().filesDir, "watermark").apply { mkdirs() }
            val dest = File(wmDir, "custom_wm.$ext")
            cr.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            }
            if (dest.exists() && dest.length() > 0L) {
                selectedWatermarkPath = dest.absolutePath
                binding.tvWatermarkFileName.text = displayName
                Toast.makeText(requireContext(), "Watermark dipilih: $displayName", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "Gagal memuat gambar watermark: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateAccountUi() {
        val account = GoogleSignIn.getLastSignedInAccount(requireContext())
        binding.tvAccountStatus.text = if (account != null) {
            "Akun Google: ${account.email}"
        } else {
            "Akun Google: Belum login"
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
