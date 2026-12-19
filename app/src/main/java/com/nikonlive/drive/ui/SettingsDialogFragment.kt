package com.nikonlive.drive.ui

import android.app.Activity
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
import com.nikonlive.drive.model.WatermarkPosition

class SettingsDialogFragment : DialogFragment() {

    private var _binding: DialogSettingsBinding? = null
    private val binding get() = _binding!!

    private lateinit var settingsRepo: SettingsRepository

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
            Toast.makeText(requireContext(), "Login Google dibatalkan atau belum setup OAuth Client ID", Toast.LENGTH_LONG).show()
        }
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

        // Watermark Position Spinner
        val posLabels = WatermarkPosition.entries.map { it.label }
        binding.spinnerWatermarkPos.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            posLabels
        )
        binding.spinnerWatermarkPos.setSelection(WatermarkPosition.entries.indexOf(current.watermarkPosition))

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
            val updated = current.copy(
                driveFolderUrl = rawLink,
                driveFolderId = extractedId,
                eventTitle = binding.etEventTitle.text.toString().trim().ifEmpty { "Galeri Live Event" },
                renamePrefix = binding.etRenamePrefix.text.toString().trim().ifEmpty { "EVENT_" },
                includeCameraModelInName = binding.cbIncludeCameraModel.isChecked,
                watermarkEnabled = binding.cbWatermarkEnabled.isChecked,
                watermarkText = binding.etWatermarkText.text.toString().trim(),
                watermarkPosition = WatermarkPosition.entries[binding.spinnerWatermarkPos.selectedItemPosition],
                maxLongEdgePx = longEdgeValues[binding.spinnerLongEdge.selectedItemPosition],
                jpegQuality = binding.seekJpegQuality.progress + 50
            )
            settingsRepo.save(updated)
            Toast.makeText(requireContext(), "Pengaturan disimpan", Toast.LENGTH_SHORT).show()
            dismiss()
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
