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
import android.mtp.MtpEvent
import android.os.Build
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.nikonlive.drive.data.SettingsRepository
import com.nikonlive.drive.editor.ImageProcessor
import com.nikonlive.drive.model.NikonCameraInfo
import com.nikonlive.drive.model.PhotoItem
import com.nikonlive.drive.model.StorageSourceMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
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
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Zero-Lock Passive Event USB OTG Manager for Nikon cameras (classic DSLRs to newest Z-Series).
 *
 * Key architectural fix:
 * - NEVER polls getObjectHandles() in a timer loop (polling locks Nikon's SD card bus and
 *   disables the camera's physical shutter release button!).
 * - Uses Android's passive USB Interrupt-IN listener: MtpDevice.readEvent(CancellationSignal).
 *   While idle, USB bulk traffic is ZERO so the Nikon physical shutter works at 100% full speed,
 *   including continuous burst shooting!
 * - When the shutter is pressed, Nikon emits MtpEvent.EVENT_OBJECT_ADDED with the exact new
 *   objectHandle, which is queued into an async Channel for fast non-blocking JPEG import.
 */
class NikonUsbManager(private val context: Context) {

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val settingsRepo = SettingsRepository(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val mtpIoMutex = Mutex()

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
    private var eventCancelSignal: CancellationSignal? = null
    private var eventListenerJob: Job? = null
    private var importWorkerJob: Job? = null
    private var incomingHandlesChannel: Channel<Int>? = null

    private val importedHandles = ConcurrentHashMap.newKeySet<Int>()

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
                return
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
                    importedHandles.clear()

                    val devInfo = mtp.deviceInfo
                    val cameraInfo = NikonCameraRegistry.resolveCamera(
                        vendorId = device.vendorId,
                        productId = device.productId,
                        mtpModelName = devInfo?.model,
                        usbProductName = device.productName,
                        serialNumber = devInfo?.serialNumber
                    )
                    _connectedCamera.value = cameraInfo
                    _statusLog.value = "Siap memotret: ${cameraInfo.displayLabel()}"

                    // Start passive interrupt event listener (ZERO card scanning -> shutter 100% free!)
                    startPassiveEventLoop(mtp, cameraInfo)
                } catch (e: Exception) {
                    _statusLog.value = "Error USB: ${e.message ?: "Tidak diketahui"}"
                }
            }
        }
    }

    /**
     * Listens passively on the USB Interrupt endpoint via MtpDevice.readEvent().
     * Because there is zero polling, Nikon's physical shutter button remains completely
     * unlocked and responsive at all times!
     */
    private fun startPassiveEventLoop(mtp: MtpDevice, cameraInfo: NikonCameraInfo) {
        val channel = Channel<Int>(Channel.UNLIMITED)
        incomingHandlesChannel = channel

        val signal = CancellationSignal()
        eventCancelSignal = signal

        // Worker 1: Passive hardware interrupt listener (never blocks on file transfer)
        eventListenerJob = scope.launch {
            while (isActive && activeMtpDevice == mtp) {
                try {
                    val event: MtpEvent = mtp.readEvent(signal)
                    if (event.eventCode == MtpEvent.EVENT_OBJECT_ADDED) {
                        val handle = event.objectHandle
                        if (handle != 0 && !importedHandles.contains(handle)) {
                            channel.trySend(handle)
                        }
                    }
                } catch (_: OperationCanceledException) {
                    break
                } catch (_: IOException) {
                    // USB disconnected or transient interrupt reset
                    if (!isActive || activeMtpDevice != mtp) break
                    delay(350)
                } catch (_: Exception) {
                    if (!isActive || activeMtpDevice != mtp) break
                    delay(350)
                }
            }
        }

        // Worker 2: Sequential JPEG importer (keeps Nikon bus clean and handles retries safely)
        importWorkerJob = scope.launch {
            for (handle in channel) {
                if (!isActive || activeMtpDevice != mtp) break
                if (importedHandles.contains(handle)) continue
                importSingleHandleWithRetry(mtp, handle, cameraInfo)
            }
        }
    }

    private suspend fun importSingleHandleWithRetry(
        mtp: MtpDevice,
        handle: Int,
        cameraInfo: NikonCameraInfo
    ) {
        // Short initial settle so Nikon finishes flushing the JPEG to SD/CFexpress
        delay(120)

        for (attempt in 1..4) {
            if (activeMtpDevice != mtp) return

            val objInfo = mtpIoMutex.withLock {
                try {
                    mtp.getObjectInfo(handle)
                } catch (_: Exception) {
                    null
                }
            }

            if (objInfo == null) {
                delay(180L * attempt)
                continue
            }

            // Skip folders immediately
            if (objInfo.format == MtpConstants.FORMAT_ASSOCIATION) {
                importedHandles.add(handle)
                return
            }

            val name = objInfo.name ?: "DSC_$handle.JPG"
            val isJpeg = objInfo.format == MtpConstants.FORMAT_EXIF_JPEG ||
                name.endsWith(".jpg", ignoreCase = true) ||
                name.endsWith(".jpeg", ignoreCase = true)

            if (!isJpeg) {
                // Skip NEF RAW / MOV files so live JPEG delivery stays ultra-fast
                importedHandles.add(handle)
                return
            }

            val destFile = File(sessionDir, "${System.currentTimeMillis()}_$name")
            val ok = mtpIoMutex.withLock {
                try {
                    mtp.importFile(handle, destFile.absolutePath)
                } catch (_: Exception) {
                    false
                }
            }

            if (ok && destFile.exists() && destFile.length() > 1024L) {
                importedHandles.add(handle)
                handleStorageTarget(mtp, handle, destFile, name)

                val item = PhotoItem(
                    id = UUID.randomUUID().toString(),
                    localPath = destFile.absolutePath,
                    originalName = name,
                    cameraModel = cameraInfo.modelName,
                    capturedAtMillis = System.currentTimeMillis()
                )
                _newPhotos.emit(item)
                return
            } else {
                destFile.delete()
                delay(200L * attempt)
            }
        }
    }

    private suspend fun handleStorageTarget(
        mtp: MtpDevice,
        handle: Int,
        destFile: File,
        displayName: String
    ) {
        val settings = settingsRepo.load()
        when (settings.storageSourceMode) {
            StorageSourceMode.CAMERA_ONLY -> {
                // Keep on Nikon SD card only; do not save to HP gallery
            }
            StorageSourceMode.BOTH -> {
                ImageProcessor.saveCopyToSmartphoneGallery(
                    context = context,
                    sourceFile = destFile,
                    displayName = displayName,
                    scalePercent = settings.smartphoneSaveScalePercent
                )
            }
            StorageSourceMode.SMARTPHONE_ONLY -> {
                val savedToPhone = ImageProcessor.saveCopyToSmartphoneGallery(
                    context = context,
                    sourceFile = destFile,
                    displayName = displayName,
                    scalePercent = settings.smartphoneSaveScalePercent
                )
                if (savedToPhone) {
                    // Brief pause before optional delete so Nikon shutter stays responsive
                    delay(250)
                    mtpIoMutex.withLock {
                        try {
                            mtp.deleteObject(handle)
                        } catch (_: Exception) {
                            // Some Nikon models disallow MTP delete; safe to ignore
                        }
                    }
                }
            }
        }
    }

    private suspend fun disconnectLocked() {
        connectMutex.withLock {
            closeActiveResources()
        }
    }

    private fun closeActiveResources() {
        try {
            eventCancelSignal?.cancel()
        } catch (_: Exception) {
        }
        eventCancelSignal = null

        eventListenerJob?.cancel()
        eventListenerJob = null

        importWorkerJob?.cancel()
        importWorkerJob = null

        incomingHandlesChannel?.close()
        incomingHandlesChannel = null

        try {
            activeMtpDevice?.close()
        } catch (_: Exception) {
        }
        activeMtpDevice = null
        activeDeviceId = -1
        importedHandles.clear()
        _connectedCamera.value = null
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.nikonlive.drive.USB_PERMISSION"
    }
}
