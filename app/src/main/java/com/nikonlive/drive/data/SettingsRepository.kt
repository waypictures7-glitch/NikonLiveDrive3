package com.nikonlive.drive.data

import android.content.Context
import com.google.gson.Gson
import com.nikonlive.drive.model.ExportSettings

class SettingsRepository(context: Context) {

    private val prefs = context.getSharedPreferences("nikonlive_settings", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun load(): ExportSettings {
        val json = prefs.getString(KEY_SETTINGS, null) ?: return ExportSettings()
        return try {
            gson.fromJson(json, ExportSettings::class.java) ?: ExportSettings()
        } catch (_: Exception) {
            ExportSettings()
        }
    }

    fun save(settings: ExportSettings) {
        prefs.edit().putString(KEY_SETTINGS, gson.toJson(settings)).apply()
    }

    @Synchronized
    fun nextSequenceNumber(): Int {
        val current = load()
        val seq = current.sequenceCounter
        save(current.copy(sequenceCounter = seq + 1))
        return seq
    }

    companion object {
        private const val KEY_SETTINGS = "export_settings_json"
    }
}
