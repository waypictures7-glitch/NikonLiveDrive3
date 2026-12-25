package com.nikonlive.drive.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nikonlive.drive.model.EditParams
import com.nikonlive.drive.model.EditPreset
import java.util.UUID

class PresetRepository(context: Context) {

    private val prefs = context.getSharedPreferences("nikonlive_presets", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun getAllPresets(): List<EditPreset> {
        val json = prefs.getString(KEY_USER_PRESETS, null)
        val userPresets: List<EditPreset> = if (json.isNullOrBlank()) {
            emptyList()
        } else {
            try {
                val type = object : TypeToken<List<EditPreset>>() {}.type
                gson.fromJson(json, type) ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
        }
        // Show user's imported Lightroom presets FIRST so they are immediately accessible
        return userPresets + builtInPresets()
    }

    fun saveUserPreset(name: String, params: EditParams): EditPreset {
        val existingUser = getAllPresets().filter { !it.isBuiltIn }.toMutableList()
        val cleanName = name.trim().ifEmpty { "Preset LR" }
        // Replace existing preset with identical name to avoid duplicates on re-import
        existingUser.removeAll { it.name.equals(cleanName, ignoreCase = true) }
        val newPreset = EditPreset(
            id = UUID.randomUUID().toString(),
            name = cleanName,
            params = params,
            isBuiltIn = false
        )
        existingUser.add(0, newPreset)
        prefs.edit().putString(KEY_USER_PRESETS, gson.toJson(existingUser)).apply()
        return newPreset
    }

    fun deleteUserPreset(id: String) {
        val updated = getAllPresets().filter { !it.isBuiltIn && it.id != id }
        prefs.edit().putString(KEY_USER_PRESETS, gson.toJson(updated)).apply()
    }

    companion object {
        private const val KEY_USER_PRESETS = "user_presets_json"

        fun builtInPresets(): List<EditPreset> = listOf(
            EditPreset(
                id = "lr_neutral",
                name = "Asli (Netral)",
                params = EditParams(),
                isBuiltIn = true
            ),
            EditPreset(
                id = "lr_clean_event",
                name = "LR Clean Event",
                params = EditParams(
                    exposure = 0.15f,
                    contrast = 8f,
                    highlights = -12f,
                    shadows = 18f,
                    saturation = 5f,
                    temperature = 4f
                ),
                isBuiltIn = true
            )
        )
    }
}
