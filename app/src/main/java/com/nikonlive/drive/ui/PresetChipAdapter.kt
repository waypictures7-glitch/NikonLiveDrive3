package com.nikonlive.drive.ui

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.nikonlive.drive.databinding.ItemPresetChipBinding
import com.nikonlive.drive.model.EditPreset

class PresetChipAdapter(
    private val onApply: (EditPreset) -> Unit,
    private val onLongClick: (EditPreset) -> Unit
) : RecyclerView.Adapter<PresetChipAdapter.PresetHolder>() {

    private val presets = mutableListOf<EditPreset>()
    private var activePresetId: String? = null

    fun submit(list: List<EditPreset>, activeId: String? = activePresetId) {
        presets.clear()
        presets.addAll(list)
        activePresetId = activeId
        notifyDataSetChanged()
    }

    fun setActive(presetId: String?) {
        activePresetId = presetId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PresetHolder {
        val binding = ItemPresetChipBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return PresetHolder(binding)
    }

    override fun getItemCount(): Int = presets.size

    override fun onBindViewHolder(holder: PresetHolder, position: Int) {
        val preset = presets[position]
        holder.binding.tvPresetName.text = preset.name
        val isSelected = preset.id == activePresetId
        holder.binding.tvPresetName.setTextColor(
            if (isSelected) Color.parseColor("#FFE100") else Color.parseColor("#F5F7FA")
        )
        holder.binding.tvPresetName.setOnClickListener { onApply(preset) }
        holder.binding.tvPresetName.setOnLongClickListener {
            onLongClick(preset)
            true
        }
    }

    class PresetHolder(val binding: ItemPresetChipBinding) : RecyclerView.ViewHolder(binding.root)
}
