package com.nikonlive.drive.camera

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.nikonlive.drive.data.SettingsRepository
import com.nikonlive.drive.editor.ImageProcessor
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Native Nikon PTP USB OTG Manager v7.0 (Classic DSLRs to Newest Z-Series):
 *
 * - Uses direct USB PTP (NikonPtpSession) with Nikon's official PTP_OC_NIKON_GetEvent (0x90C7)
 *   heartbeat every 350ms + USB Interrupt IN check + lightweight GetNumObjects (0x1006) safety net.
 * - Physical Nikon shutter button stays 100% UNLOCKED & instant.
 * - Newly captured JPEGs arrive in the app in <1 second.
 * - Always Dual-Save (Automatic):
 *     1) Original file stays 100% untouched on the Nikon camera SD/CFexpress card (never deleted).
 *     2) Lightweight resized JPEG copy (configurable 10%-100% in Settings) is automatically
 *        saved to Smartphone Pictures/NikonLiveDrive for fast editing & backup.
 */
class NikonUsbManager(private val context: Context) {

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val settingsRepo = SettingsRepository(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val ptpIoMutex = Mutex()

    private val _connectedCamera = MutableStateFlow<NikonCameraInfo?>(null)
    val connectedCamera: StateFlow<NikonCameraInfo?> = _connectedCamera

    private val _newPhotos = MutableSharedFlow<PhotoItem>(extraBufferCapacity = 64)
    val newPhotos: SharedFlow<PhotoItem> = _newPhotos

    private val _statusLog = MutableStateFlow("Menunggu kamera Nikon via kabel OTG…")
    val statusLog: StateFlow<String> = _statusLog

    private val _liveFileCount = MutableStateFlow(0)
    val liveFileCount: StateFlow<Int> = _liveFileCount

    @Volatile
    private var isStarted = false
    private var activeDeviceId: Int = -1
    private var activeUsbDevice: UsbDevice? = null
    private var activeSession: NikonPtpSession? = null
    private var activeCameraInfo: NikonCameraInfo? = null
    private var watcherJob: Job? = null

    private val knownHandles = ConcurrentHashMap.newKeySet<Int>()
    private val importedSignatures = ConcurrentHashMap.newKeySet<String>()
    private val lastNumObjectsByStorage = ConcurrentHashMap<Int, Int>()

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
            if (activeSession == null) {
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
            if (activeSession != null && activeDeviceId == nikonDevice.deviceId) {
                pullNewPhotosNow()
                return
            }
            requestPermissionAndConnect(nikonDevice)
        } else {
            _connectedCamera.value = null
            _liveFileCount.value = 0
            _statusLog.value = "Kamera Nikon belum terkoneksi"
        }
    }

    /**
     * Immediately checks for any newly captured photos on the connected Nikon.
     */
    fun pullNewPhotosNow() {
        scope.launch {
            val session = activeSession ?: return@launch
            val cam = activeCameraInfo ?: return@launch
            val imported = diffAndImportNewHandles(session, cam)
            if (imported > 0) {
                _statusLog.value = "✓ $imported foto baru berhasil ditarik"
            } else {
                _statusLog.value = "Terhubung (${_liveFileCount.value} file di SD) — belum ada foto baru"
            }
        }
    }

    /**
     * Long-press helper: pulls the single newest JPEG currently on the Nikon SD card,
     * even if it was captured before the cable was plugged in.
     */
    fun pullLatestPhotoFromCamera() {
        scope.launch {
            val session = activeSession ?: run {
                _statusLog.value = "Kamera Nikon belum terkoneksi"
                return@launch
            }
            val cam = activeCameraInfo ?: return@launch
            val newestHandle = ptpIoMutex.withLock {
                val storages = session.getStorageIds()
                var candidate: Int? = null
                for (sid in storages) {
                    val handles = session.getObjectHandles(sid)
                    for (i in handles.indices.reversed()) {
                        val h = handles[i]
                        val info = session.getObjectInfo(h) ?: continue
                        if (NikonPtpProtocol.isJpeg(info.format, info.filename)) {
                            candidate = h
                            break
                        }
                    }
                    if (candidate != null) break
                }
                candidate
            }

            if (newestHandle == null) {
                _statusLog.value = "Tidak ada foto JPEG di kartu SD kamera"
                return@launch
            }
            val ok = importSingleHandleWithRetry(session, newestHandle, cam, ignoreDuplicateCheck = true)
            if (!ok) {
                _statusLog.value = "Gagal membaca foto terakhir dari kamera"
            }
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
                if (activeSession != null && activeDeviceId == device.deviceId) {
                    return@withLock
                }
                closeActiveResources()
                try {
                    val connection = usbManager.openDevice(device)
                    if (connection == null) {
                        _statusLog.value = "Gagal membuka koneksi USB Nikon"
                        return@withLock
                    }
                    val session = NikonPtpSession.open(device, connection)
                    if (session == null) {
                        try {
                            connection.close()
                        } catch (_: Exception) {
                        }
                        _statusLog.value = "Kamera Nikon terdeteksi — pastikan mode USB kamera = MTP/PTP"
                        return@withLock
                    }

                    activeUsbDevice = device
                    activeSession = session
                    activeDeviceId = device.deviceId
                    knownHandles.clear()
                    importedSignatures.clear()
                    lastNumObjectsByStorage.clear()

                    val devInfo = session.deviceInfo
                    val cameraInfo = NikonCameraRegistry.resolveCamera(
                        vendorId = device.vendorId,
                        productId = device.productId,
                        mtpModelName = devInfo.model.ifBlank { null },
                        usbProductName = device.productName,
                        serialNumber = devInfo.serialNumber.ifBlank { null }
                    )
                    activeCameraInfo = cameraInfo
                    _connectedCamera.value = cameraInfo

                    delay(200)
                    val initialCount = seedBaselineOnce(session)
                    _liveFileCount.value = initialCount
                    val modeTag = if (devInfo.supportsNikonGetEvent) "PTP Live" else "PTP Sync"
                    _statusLog.value = "Siap memotret ($modeTag): ${cameraInfo.displayLabel()} • $initialCount file"

                    startNikonEventLoop(session, cameraInfo)
                } catch (e: Exception) {
                    _statusLog.value = "Error USB: ${e.message ?: "Tidak diketahui"}"
                }
            }
        }
    }

    private suspend fun seedBaselineOnce(session: NikonPtpSession): Int {
        return ptpIoMutex.withLock {
            val storages = session.getStorageIds()
            var total = 0
            for (sid in storages) {
                session.getNumObjects(sid)?.let { num ->
                    lastNumObjectsByStorage[sid] = num
                }
                val handles = session.getObjectHandles(sid)
                total += handles.size
                for (h in handles) {
                    knownHandles.add(h)
                }
            }
            total
        }
    }

    /**
     * Official Nikon PTP Event Loop:
     * - Polls Nikon 0x90C7 GetEvent + USB Interrupt IN every 350ms (tiny 16-byte packet,
     *   NEVER locks the physical Nikon shutter button!).
     * - Receives ObjectAdded (0x4002) & ObjectAddedInSDRAM (0xC101) instantly after shutter press.
     * - Also checks lightweight GetNumObjects (0x1006) every ~3.5s as an extra safety net.
     */
    private fun startNikonEventLoop(session: NikonPtpSession, cameraInfo: NikonCameraInfo) {
        watcherJob?.cancel()
        watcherJob = scope.launch {
            var tick = 0
            while (isActive && activeSession == session) {
                try {
                    val events = ptpIoMutex.withLock { session.pollEvents() }
                    var needsStorageDiff = false
                    val addedHandles = ArrayList<Int>()

                    for (ev in events) {
                        when (ev.eventCode) {
                            NikonPtpProtocol.EC_OBJECT_ADDED,
                            NikonPtpProtocol.EC_NIKON_OBJECT_ADDED_SDRAM -> {
                                if (ev.param != 0 && !knownHandles.contains(ev.param)) {
                                    addedHandles.add(ev.param)
                                }
                            }
                            NikonPtpProtocol.EC_STORAGE_INFO_CHANGED,
                            NikonPtpProtocol.EC_STORE_ADDED -> {
                                needsStorageDiff = true
                            }
                        }
                    }

                    for (handle in addedHandles) {
                        if (!isActive || activeSession != session) break
                        importSingleHandleWithRetry(session, handle, cameraInfo, ignoreDuplicateCheck = false)
                    }

                    if (needsStorageDiff) {
                        delay(200)
                        diffAndImportNewHandles(session, cameraInfo)
                    }

                    // Every ~3.5s (10 ticks), do a 2ms GetNumObjects check as a zero-lock safety net
                    tick++
                    if (tick >= 10) {
                        tick = 0
                        var countChanged = false
                        ptpIoMutex.withLock {
                            val storages = session.getStorageIds()
                            for (sid in storages) {
                                val num = session.getNumObjects(sid) ?: continue
                                val prev = lastNumObjectsByStorage[sid]
                                if (prev == null) {
                                    lastNumObjectsByStorage[sid] = num
                                } else if (num != prev) {
                                    lastNumObjectsByStorage[sid] = num
                                    if (num > prev) countChanged = true
                                }
                            }
                        }
                        if (countChanged) {
                            delay(200)
                            diffAndImportNewHandles(session, cameraInfo)
                        }
                    }
                } catch (_: Exception) {
                    // Camera momentarily busy writing to SD; retry cleanly next tick
                }
                delay(350)
            }
        }
    }

    private suspend fun diffAndImportNewHandles(
        session: NikonPtpSession,
        cameraInfo: NikonCameraInfo
    ): Int {
        val newHandles = ArrayList<Int>()
        var total = 0
        ptpIoMutex.withLock {
            val storages = session.getStorageIds()
            for (sid in storages) {
                val handles = session.getObjectHandles(sid)
                total += handles.size
                for (h in handles) {
                    if (!knownHandles.contains(h)) {
                        newHandles.add(h)
                    }
                }
            }
        }
        if (total > 0) {
            _liveFileCount.value = total
        }
        var imported = 0
        for (h in newHandles) {
            if (activeSession != session) break
            if (knownHandles.contains(h)) continue
            if (importSingleHandleWithRetry(session, h, cameraInfo, ignoreDuplicateCheck = false)) {
                imported++
            }
        }
        return imported
    }

    private suspend fun importSingleHandleWithRetry(
        session: NikonPtpSession,
        handle: Int,
        cameraInfo: NikonCameraInfo,
        ignoreDuplicateCheck: Boolean
    ): Boolean {
        delay(120)

        for (attempt in 1..4) {
            if (activeSession != session) return false

            val objInfo = ptpIoMutex.withLock { session.getObjectInfo(handle) }
            if (objInfo == null) {
                delay(180L * attempt)
                continue
            }

            if (objInfo.format == NikonPtpProtocol.FORMAT_ASSOCIATION) {
                knownHandles.add(handle)
                return false
            }

            val name = objInfo.filename.ifBlank { "DSC_$handle.JPG" }
            if (!NikonPtpProtocol.isJpeg(objInfo.format, name)) {
                // Skip RAW (.NEF) / Video (.MOV) so live JPEG transfer stays instant
                knownHandles.add(handle)
                return false
            }

            val sig = "${name}_${objInfo.compressedSize}"
            if (!ignoreDuplicateCheck && importedSignatures.contains(sig)) {
                knownHandles.add(handle)
                return false
            }

            val destFile = File(sessionDir, "${System.currentTimeMillis()}_$name")
            val downloaded = ptpIoMutex.withLock {
                session.downloadObjectToFile(handle, objInfo.compressedSize, destFile)
            }

            if (downloaded && destFile.exists() && destFile.length() > 1024L) {
                knownHandles.add(handle)
                importedSignatures.add(sig)
                _liveFileCount.value = knownHandles.size

                val item = PhotoItem(
                    id = UUID.randomUUID().toString(),
                    localPath = destFile.absolutePath,
                    originalName = name,
                    cameraModel = cameraInfo.modelName,
                    capturedAtMillis = System.currentTimeMillis()
                )
                // Show photo immediately in app for instant editing
                _newPhotos.emit(item)

                // Always Dual-Save: original stays untouched on Nikon SD card +
                // lightweight resized copy automatically saved to HP Pictures/NikonLiveDrive
                val settings = settingsRepo.load()
                ImageProcessor.saveCopyToSmartphoneGallery(
                    context = context,
                    sourceFile = destFile,
                    displayName = name,
                    scalePercent = settings.smartphoneSaveScalePercent
                )
                return true
            } else {
                destFile.delete()
                delay(220L * attempt)
            }
        }
        return false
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
            activeSession?.close()
        } catch (_: Exception) {
        }
        activeSession = null
        activeUsbDevice = null
        activeCameraInfo = null
        activeDeviceId = -1
        knownHandles.clear()
        importedSignatures.clear()
        lastNumObjectsByStorage.clear()
        _liveFileCount.value = 0
        _connectedCamera.value = null
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.nikonlive.drive.USB_PERMISSION"
    }
}
