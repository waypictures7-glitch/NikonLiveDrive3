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
            // Fujifilm Film Simulation inspired presets
            EditPreset(
                id = "fuji_classic_chrome",
                name = "Fuji Classic Chrome",
                params = EditParams(
                    exposure = 0.05f,
                    contrast = 18f,
                    highlights = -18f,
                    shadows = -8f,
                    saturation = -18f,
                    temperature = 6f,
                    tint = -2f
                ),
                isBuiltIn = true
            ),
            EditPreset(
                id = "fuji_classic_neg",
                name = "Fuji Classic Neg",
                params = EditParams(
                    exposure = -0.05f,
                    contrast = 24f,
                    highlights = -14f,
                    shadows = -16f,
                    saturation = -8f,
                    temperature = 12f,
                    tint = -10f
                ),
                isBuiltIn = true
            ),
            EditPreset(
                id = "fuji_pro_neg_hi",
                name = "Fuji Pro Neg Hi",
                params = EditParams(
                    exposure = 0.15f,
                    contrast = 8f,
                    highlights = -10f,
                    shadows = 16f,
                    saturation = -6f,
                    temperature = 4f,
                    tint = 4f
                ),
                isBuiltIn = true
            ),
            EditPreset(
                id = "fuji_velvia",
                name = "Fuji Velvia Vivid",
                params = EditParams(
                    exposure = 0.05f,
                    contrast = 20f,
                    highlights = -8f,
                    shadows = 4f,
                    saturation = 28f,
                    temperature = 8f,
                    tint = 6f
                ),
                isBuiltIn = true
            ),
            EditPreset(
                id = "fuji_astia",
                name = "Fuji Astia Soft",
                params = EditParams(
                    exposure = 0.20f,
                    contrast = 4f,
                    highlights = -12f,
                    shadows = 22f,
                    saturation = 6f,
                    temperature = 10f,
                    tint = 5f
                ),
                isBuiltIn = true
            ),
            EditPreset(
                id = "fuji_nostalgic_neg",
                name = "Fuji Nostalgic Neg",
                params = EditParams(
                    exposure = 0.10f,
                    contrast = 12f,
                    highlights = -20f,
                    shadows = 14f,
                    saturation = 4f,
                    temperature = 28f,
                    tint = 6f
                ),
                isBuiltIn = true
            ),
            EditPreset(
                id = "fuji_acros_bw",
                name = "Fuji Acros B&W",
                params = EditParams(
                    exposure = 0.05f,
                    contrast = 28f,
                    highlights = -10f,
                    shadows = -12f,
                    saturation = -100f,
                    temperature = 0f,
                    tint = 0f
                ),
                isBuiltIn = true
            ),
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
            )
        )
    }
}
