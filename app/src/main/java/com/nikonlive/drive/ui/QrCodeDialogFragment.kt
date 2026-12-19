package com.nikonlive.drive.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.fragment.app.DialogFragment
import com.nikonlive.drive.data.SettingsRepository
import com.nikonlive.drive.databinding.DialogQrCodeBinding
import com.nikonlive.drive.drive.DriveLinkParser
import com.nikonlive.drive.qr.QrCodeGenerator
import java.io.File
import java.io.FileOutputStream

/**
 * Full-screen QR Code Toolkit (inspired by EventPixel & GuestCam):
 * Guests scan this QR code to open the live Google Drive gallery instantly.
 */
class QrCodeDialogFragment : DialogFragment() {

    private var _binding: DialogQrCodeBinding? = null
    private val binding get() = _binding!!
    private var qrBitmap: Bitmap? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogQrCodeBinding.inflate(inflater, container, false)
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
        val settings = SettingsRepository(requireContext()).load()
        val shareUrl = DriveLinkParser.toShareableFolderUrl(settings.driveFolderUrl)
            ?: settings.driveFolderUrl.takeIf { it.startsWith("http") }

        binding.tvQrEventTitle.text = settings.eventTitle

        if (shareUrl.isNullOrBlank()) {
            binding.tvQrUrl.text = "Atur link folder Google Drive di Pengaturan (⚙) terlebih dahulu."
            binding.btnCopyLink.isEnabled = false
            binding.btnShareQr.isEnabled = false
            return
        }

        binding.tvQrUrl.text = shareUrl
        qrBitmap = QrCodeGenerator.generate(shareUrl, 720)
        binding.ivQrBitmap.setImageBitmap(qrBitmap)

        binding.btnCopyLink.setOnClickListener {
            val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Link Google Drive", shareUrl))
            Toast.makeText(requireContext(), "Link Google Drive disalin", Toast.LENGTH_SHORT).show()
        }

        binding.btnShareQr.setOnClickListener {
            val bmp = qrBitmap ?: return@setOnClickListener
            val qrDir = File(requireContext().cacheDir, "qr").apply { mkdirs() }
            val qrFile = File(qrDir, "event_qr.png")
            FileOutputStream(qrFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            val uri = FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.fileprovider",
                qrFile
            )
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, "${settings.eventTitle}\n$shareUrl")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Bagikan QR Galeri"))
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
