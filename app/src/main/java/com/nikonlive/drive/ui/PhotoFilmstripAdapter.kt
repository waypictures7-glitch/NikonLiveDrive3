package com.nikonlive.drive.ui

import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.nikonlive.drive.databinding.ItemPhotoThumbBinding
import com.nikonlive.drive.model.PhotoItem
import com.nikonlive.drive.model.UploadStatus

class PhotoFilmstripAdapter(
    private val onSelect: (Int) -> Unit
) : RecyclerView.Adapter<PhotoFilmstripAdapter.ThumbHolder>() {

    private val items = mutableListOf<PhotoItem>()
    var selectedIndex: Int = -1
        private set

    fun submitPhotos(newItems: List<PhotoItem>, selectIndex: Int) {
        items.clear()
        items.addAll(newItems)
        selectedIndex = selectIndex
        notifyDataSetChanged()
    }

    fun updateSelection(index: Int) {
        val prev = selectedIndex
        selectedIndex = index
        if (prev in items.indices) notifyItemChanged(prev)
        if (index in items.indices) notifyItemChanged(index)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ThumbHolder {
        val binding = ItemPhotoThumbBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ThumbHolder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: ThumbHolder, position: Int) {
        holder.bind(items[position], position == selectedIndex) {
            onSelect(position)
        }
    }

    class ThumbHolder(private val binding: ItemPhotoThumbBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: PhotoItem, isSelected: Boolean, onClick: () -> Unit) {
            val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
            val thumb = BitmapFactory.decodeFile(item.localPath, opts)
            binding.ivThumb.setImageBitmap(thumb)

            binding.tvThumbStatus.text = item.uploadStatus.badgeText
            val statusColor = when (item.uploadStatus) {
                UploadStatus.UPLOADED -> Color.parseColor("#22C55E")
                UploadStatus.QUEUED, UploadStatus.UPLOADING -> Color.parseColor("#3B82F6")
                UploadStatus.FAILED -> Color.parseColor("#EF4444")
                UploadStatus.EDITED -> Color.parseColor("#FFE100")
                UploadStatus.NEW -> Color.parseColor("#F5F7FA")
            }
            binding.tvThumbStatus.setTextColor(statusColor)
            binding.root.setBackgroundColor(
                if (isSelected) Color.parseColor("#FFE100") else Color.parseColor("#252A34")
            )
            binding.root.setOnClickListener { onClick() }
        }
    }
}
