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
import com.nikonlive.drive.data.SettingsRepository
import com.nikonlive.drive.editor.ImageProcessor
import com.nikonlive.drive.model.NikonCameraInfo
import com.nikonlive.drive.model.PhotoItem
import com.nikonlive.drive.model.StorageSourceMode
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Rock-solid USB OTG MTP/PTP manager for Nikon cameras (classic DSLRs to Z-Series).
 * Fixes:
 * 1. Strictly idempotent start() + Mutex-locked connectToDevice() so onCreate/onStart never race.
 * 2. Smart retry queue (up to 6 retries) for newly captured handles while Nikon is flushing
 *    the JPEG to SD/CFexpress card — never permanently skips a photo if the first read is busy!
 * 3. DigiCam-style StorageSourceMode:
 *    - CAMERA_ONLY: Keeps photo on Nikon SD card; app uses temporary local cache only.
 *    - SMARTPHONE_ONLY: Saves copy to HP Pictures/NikonLiveDrive (scaled %) & deletes from camera SD card after verified save.
 *    - BOTH: Keeps photo on Nikon SD card AND saves copy to HP Pictures/NikonLiveDrive (scaled %).
 */
class NikonUsbManager(private val context: Context) {

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val settingsRepo = SettingsRepository(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()

    private val _connectedCamera = MutableStateFlow<NikonCameraInfo?>(null)
    val connectedCamera: StateFlow<NikonCameraInfo?> = _connectedCamera

    private val _newPhotos = MutableSharedFlow<PhotoItem>(extraBufferCapacity = 64)
    val newPhotos: SharedFlow<PhotoItem> = _newPhotos

    private val _statusLog = MutableStateFlow("Menunggu kamera Nikon via kabel OTG…")
    val statusLog: StateFlow<String> = _statusLog

    @Volatile
    private var isStarted = false
    private var activeDeviceId: Int = -1
    private var activeMtpDevice: MtpDevice? = null
    private var watcherJob: Job? = null

    // Handles already present before connection OR successfully processed/ignored
    private val completedHandles = ConcurrentHashMap.newKeySet<Int>()
    // Retry counters for handles that failed temporarily while camera was still writing to SD card
    private val retryCounts = ConcurrentHashMap<Int, Int>()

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
                        scope.launch { disconnectLocked() }
                    }
                }
            }
        }
    }

    @Synchronized
    fun start() {
        if (isStarted) {
            // Already registered; only scan if not currently connected
            if (activeMtpDevice == null) {
                scanConnectedDevices()
            }
            return
        }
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
        isStarted = true
        scanConnectedDevices()
    }

    @Synchronized
    fun stop() {
        if (!isStarted) return
        isStarted = false
        try {
            context.unregisterReceiver(usbReceiver)
        } catch (_: IllegalArgumentException) {
            // Already unregistered
        }
        scope.launch { disconnectLocked() }
    }

    fun scanConnectedDevices() {
        val nikonDevice = usbManager.deviceList.values.firstOrNull {
            NikonCameraRegistry.isNikonDevice(it.vendorId)
        }
        if (nikonDevice != null) {
            if (activeMtpDevice != null && activeDeviceId == nikonDevice.deviceId) {
                return // Already connected to this exact camera
            }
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
        scope.launch {
            connectMutex.withLock {
                if (activeMtpDevice != null && activeDeviceId == device.deviceId) {
                    return@withLock
                }
                closeActiveResources()
                try {
                    val connection = usbManager.openDevice(device)
                    if (connection == null) {
                        _statusLog.value = "Gagal membuka koneksi USB Nikon"
                        return@withLock
                    }
                    val mtp = MtpDevice(device)
                    if (!mtp.open(connection)) {
                        connection.close()
                        _statusLog.value = "Kamera Nikon terdeteksi, pastikan mode USB = MTP/PTP"
                        return@withLock
                    }
                    activeMtpDevice = mtp
                    activeDeviceId = device.deviceId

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

                    // Brief settle before initial handle snapshot so dual-slot Nikons enumerate cleanly
                    delay(200)
                    seedExistingHandles(mtp)
                    startShutterWatcher(mtp, cameraInfo)
                } catch (e: Exception) {
                    _statusLog.value = "Error USB: ${e.message ?: "Tidak diketahui"}"
                }
            }
        }
    }

    private fun seedExistingHandles(mtp: MtpDevice) {
        completedHandles.clear()
        retryCounts.clear()
        val storageIds = mtp.storageIds ?: return
        for (storageId in storageIds) {
            val handles = mtp.getObjectHandles(storageId, 0, 0) ?: continue
            for (h in handles) {
                completedHandles.add(h)
            }
        }
    }

    private fun startShutterWatcher(mtp: MtpDevice, cameraInfo: NikonCameraInfo) {
        watcherJob?.cancel()
        watcherJob = scope.launch {
            while (isActive && activeMtpDevice == mtp) {
                try {
                    val storageIds = mtp.storageIds
                    if (storageIds != null && storageIds.isNotEmpty()) {
                        for (storageId in storageIds) {
                            val handles = mtp.getObjectHandles(storageId, 0, 0) ?: continue
                            for (handle in handles) {
                                if (!completedHandles.contains(handle)) {
                                    processNewHandle(mtp, handle, cameraInfo)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Camera temporarily busy writing to SD/CFexpress; retry smoothly next cycle
                }
                delay(450)
            }
        }
    }

    private suspend fun processNewHandle(
        mtp: MtpDevice,
        handle: Int,
        cameraInfo: NikonCameraInfo
    ) {
        val objInfo = mtp.getObjectInfo(handle)
        if (objInfo == null) {
            recordRetryOrSkip(handle)
            return
        }

        // Ignore folders / associations immediately
        if (objInfo.format == MtpConstants.FORMAT_ASSOCIATION) {
            completedHandles.add(handle)
            return
        }

        val name = objInfo.name ?: "DSC_$handle.JPG"
        val isJpeg = objInfo.format == MtpConstants.FORMAT_EXIF_JPEG ||
            name.endsWith(".jpg", ignoreCase = true) ||
            name.endsWith(".jpeg", ignoreCase = true)

        if (!isJpeg) {
            // Skip NEF/MOV/etc. so live JPEG delivery stays instant
            completedHandles.add(handle)
            return
        }

        // Give camera 160ms to finish flushing JPEG bytes before reading
        if ((retryCounts[handle] ?: 0) == 0) {
            delay(160)
        }

        val destFile = File(sessionDir, "${System.currentTimeMillis()}_$name")
        val ok = try {
            mtp.importFile(handle, destFile.absolutePath)
        } catch (_: Exception) {
            false
        }

        if (ok && destFile.exists() && destFile.length() > 1024L) {
            // Mark handle completed ONLY after verified non-empty import!
            completedHandles.add(handle)
            retryCounts.remove(handle)

            // Apply DigiCam-style storage target behavior
            val settings = settingsRepo.load()
            when (settings.storageSourceMode) {
                StorageSourceMode.CAMERA_ONLY -> {
                    // Keep on camera SD card; do not copy to HP public gallery
                }
                StorageSourceMode.BOTH -> {
                    // Keep on camera SD card AND save scaled copy to HP Pictures/NikonLiveDrive
                    ImageProcessor.saveCopyToSmartphoneGallery(
                        context = context,
                        sourceFile = destFile,
                        displayName = name,
                        scalePercent = settings.smartphoneSaveScalePercent
                    )
                }
                StorageSourceMode.SMARTPHONE_ONLY -> {
                    // Save to HP Pictures/NikonLiveDrive first; only if verified saved, remove from camera SD
                    val savedToPhone = ImageProcessor.saveCopyToSmartphoneGallery(
                        context = context,
                        sourceFile = destFile,
                        displayName = name,
                        scalePercent = settings.smartphoneSaveScalePercent
                    )
                    if (savedToPhone) {
                        try {
                            mtp.deleteObject(handle)
                        } catch (_: Exception) {
                            // Some older Nikon bodies block MTP delete in certain modes; safe to ignore
                        }
                    }
                }
            }

            val item = PhotoItem(
                id = UUID.randomUUID().toString(),
                localPath = destFile.absolutePath,
                originalName = name,
                cameraModel = cameraInfo.modelName,
                capturedAtMillis = System.currentTimeMillis()
            )
            _newPhotos.emit(item)
        } else {
            destFile.delete()
            recordRetryOrSkip(handle)
        }
    }

    private fun recordRetryOrSkip(handle: Int) {
        val count = (retryCounts[handle] ?: 0) + 1
        if (count >= MAX_HANDLE_RETRIES) {
            completedHandles.add(handle)
            retryCounts.remove(handle)
        } else {
            retryCounts[handle] = count
        }
    }

    private suspend fun disconnectLocked() {
        connectMutex.withLock {
            closeActiveResources()
        }
    }

    private fun closeActiveResources() {
        watcherJob?.cancel()
        watcherJob = null
        try {
            activeMtpDevice?.close()
        } catch (_: Exception) {
        }
        activeMtpDevice = null
        activeDeviceId = -1
        completedHandles.clear()
        retryCounts.clear()
        _connectedCamera.value = null
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.nikonlive.drive.USB_PERMISSION"
        private const val MAX_HANDLE_RETRIES = 6
    }
}
