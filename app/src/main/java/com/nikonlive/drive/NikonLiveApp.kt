package com.nikonlive.drive

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class NikonLiveApp : Application() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_UPLOAD_DONE,
                "Status Upload Foto",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Notifikasi ringkas saat foto berhasil masuk ke Google Drive"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_UPLOAD_DONE = "nikonlive_upload_done"
    }
}
