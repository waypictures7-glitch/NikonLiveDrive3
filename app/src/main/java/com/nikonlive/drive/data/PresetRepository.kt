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
        return builtInPresets() + userPresets
    }

    fun saveUserPreset(name: String, params: EditParams): EditPreset {
        val existingUser = getAllPresets().filter { !it.isBuiltIn }.toMutableList()
        val newPreset = EditPreset(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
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
                id = "builtin_natural",
                name = "Natural Event",
                params = EditParams(exposure = 0.15f, contrast = 10f, shadows = 18f, highlights = -12f, saturation = 8f),
                isBuiltIn = true
            ),
            EditPreset(
                id = "builtin_bright",
                name = "Clean Bright",
                params = EditParams(exposure = 0.35f, contrast = 6f, shadows = 28f, highlights = -15f, temperature = 6f),
                isBuiltIn = true
            ),
            EditPreset(
                id = "builtin_warm",
                name = "Warm Golden",
                params = EditParams(exposure = 0.10f, contrast = 14f, saturation = 12f, temperature = 26f, tint = 4f),
                isBuiltIn = true
            ),
            EditPreset(
                id = "builtin_moody",
                name = "Moody Film",
                params = EditParams(exposure = -0.15f, contrast = 24f, shadows = -10f, saturation = -16f, temperature = -8f),
                isBuiltIn = true
            )
        )
    }
}
