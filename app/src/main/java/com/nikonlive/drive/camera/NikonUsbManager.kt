package com.nikonlive.drive.camera

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.mtp.MtpConstants
import android.mtp.MtpDevice
import android.os.Build
import com.nikonlive.drive.model.NikonCameraInfo
import com.nikonlive.drive.model.PhotoItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/**
 * Manages USB OTG connection to Nikon cameras via Android MtpDevice (PTP/MTP).
 * Automatically reads camera model info and watches for newly captured shutter photos,
 * importing JPEG frames immediately into the app's session directory.
 */
class NikonUsbManager(private val context: Context) {

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectedCamera = MutableStateFlow<NikonCameraInfo?>(null)
    val connectedCamera: StateFlow<NikonCameraInfo?> = _connectedCamera

    private val _newPhotos = MutableSharedFlow<PhotoItem>(extraBufferCapacity = 32)
    val newPhotos: SharedFlow<PhotoItem> = _newPhotos

    private val _statusLog = MutableStateFlow("Menunggu kamera Nikon via kabel OTG…")
    val statusLog: StateFlow<String> = _statusLog

    private var activeMtpDevice: MtpDevice? = null
    private var watcherJob: Job? = null
    private val knownHandles = HashSet<Int>()

    private val sessionDir: File by lazy {
        File(context.filesDir, "sessions/current").apply { mkdirs() }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }

            when (action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted && device != null) {
                        connectToDevice(device)
                    } else {
                        _statusLog.value = "Izin USB ditolak. Cabut & pasang kembali kabel OTG."
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    if (device != null && NikonCameraRegistry.isNikonDevice(device.vendorId)) {
                        requestPermissionAndConnect(device)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (device != null && NikonCameraRegistry.isNikonDevice(device.vendorId)) {
                        disconnect()
                    }
                }
            }
        }
    }

    fun start() {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(usbReceiver, filter)
        }
        scanConnectedDevices()
    }

    fun stop() {
        try {
            context.unregisterReceiver(usbReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver already unregistered
        }
        disconnect()
    }

    fun scanConnectedDevices() {
        val nikonDevice = usbManager.deviceList.values.firstOrNull {
            NikonCameraRegistry.isNikonDevice(it.vendorId)
        }
        if (nikonDevice != null) {
            requestPermissionAndConnect(nikonDevice)
        } else {
            _connectedCamera.value = null
            _statusLog.value = "Kamera Nikon belum terkoneksi"
        }
    }

    private fun requestPermissionAndConnect(device: UsbDevice) {
        if (usbManager.hasPermission(device)) {
            connectToDevice(device)
        } else {
            _statusLog.value = "Meminta izin akses USB Nikon…"
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            val pi = PendingIntent.getBroadcast(
                context,
                0,
                Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
                flags
            )
            usbManager.requestPermission(device, pi)
        }
    }

    private fun connectToDevice(device: UsbDevice) {
        disconnect()
        scope.launch {
            try {
                val connection = usbManager.openDevice(device)
                if (connection == null) {
                    _statusLog.value = "Gagal membuka koneksi USB Nikon"
                    return@launch
                }
                val mtp = MtpDevice(device)
                if (!mtp.open(connection)) {
                    connection.close()
                    _statusLog.value = "Kamera Nikon terdeteksi, pastikan mode USB = MTP/PTP"
                    return@launch
                }
                activeMtpDevice = mtp
                val devInfo = mtp.deviceInfo
                val cameraInfo = NikonCameraRegistry.resolveCamera(
                    vendorId = device.vendorId,
                    productId = device.productId,
                    mtpModelName = devInfo?.model,
                    usbProductName = device.productName,
                    serialNumber = devInfo?.serialNumber
                )
                _connectedCamera.value = cameraInfo
                _statusLog.value = "Terkoneksi: ${cameraInfo.displayLabel()}"

                // Snapshot existing handles so only newly shot photos transfer automatically
                seedExistingHandles(mtp)
                startShutterWatcher(mtp, cameraInfo)
            } catch (e: Exception) {
                _statusLog.value = "Error USB: ${e.message ?: "Tidak diketahui"}"
            }
        }
    }

    private fun seedExistingHandles(mtp: MtpDevice) {
        knownHandles.clear()
        val storageIds = mtp.storageIds ?: return
        for (storageId in storageIds) {
            val handles = mtp.getObjectHandles(storageId, 0, 0) ?: continue
            for (h in handles) {
                knownHandles.add(h)
            }
        }
    }

    /**
     * Fast low-overhead watcher: polls MTP handles every 550ms for instant shutter pickup
     * across both old Nikon DSLRs (D40/D90/D750) and newest Z-series bodies.
     */
    private fun startShutterWatcher(mtp: MtpDevice, cameraInfo: NikonCameraInfo) {
        watcherJob?.cancel()
        watcherJob = scope.launch {
            while (isActive && activeMtpDevice == mtp) {
                try {
                    val storageIds = mtp.storageIds
                    if (storageIds != null) {
                        for (storageId in storageIds) {
                            val handles = mtp.getObjectHandles(storageId, 0, 0) ?: continue
                            for (handle in handles) {
                                if (knownHandles.add(handle)) {
                                    importIfJpeg(mtp, handle, cameraInfo)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Transient camera busy while writing to SD/CFexpress card; retry next cycle
                }
                delay(550)
            }
        }
    }

    private suspend fun importIfJpeg(
        mtp: MtpDevice,
        handle: Int,
        cameraInfo: NikonCameraInfo
    ) {
        val objInfo = mtp.getObjectInfo(handle) ?: return
        val name = objInfo.name ?: "DSC_$handle.JPG"
        val isJpeg = objInfo.format == MtpConstants.FORMAT_EXIF_JPEG ||
            name.endsWith(".jpg", ignoreCase = true) ||
            name.endsWith(".jpeg", ignoreCase = true)

        if (!isJpeg) return // Skip heavy NEF RAW files to keep live transfer ultra-fast

        val destFile = File(sessionDir, "${System.currentTimeMillis()}_$name")
        val ok = mtp.importFile(handle, destFile.absolutePath)
        if (ok && destFile.exists() && destFile.length() > 0L) {
            val item = PhotoItem(
                id = UUID.randomUUID().toString(),
                localPath = destFile.absolutePath,
                originalName = name,
                cameraModel = cameraInfo.modelName,
                capturedAtMillis = System.currentTimeMillis()
            )
            _newPhotos.emit(item)
        }
    }

    fun disconnect() {
        watcherJob?.cancel()
        watcherJob = null
        try {
            activeMtpDevice?.close()
        } catch (_: Exception) {
        }
        activeMtpDevice = null
        knownHandles.clear()
        _connectedCamera.value = null
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.nikonlive.drive.USB_PERMISSION"
    }
}
