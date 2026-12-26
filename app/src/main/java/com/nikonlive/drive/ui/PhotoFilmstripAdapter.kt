package com.nikonlive.drive.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.LruCache
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.nikonlive.drive.databinding.ItemPhotoThumbBinding
import com.nikonlive.drive.model.PhotoItem
import com.nikonlive.drive.model.UploadStatus
import kotlin.math.max

class PhotoFilmstripAdapter(
    private val onSelect: (Int) -> Unit
) : RecyclerView.Adapter<PhotoFilmstripAdapter.ThumbHolder>() {

    private val items = mutableListOf<PhotoItem>()
    private val thumbCache = LruCache<String, Bitmap>(48)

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
        return ThumbHolder(binding, thumbCache)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: ThumbHolder, position: Int) {
        holder.bind(items[position], position == selectedIndex) {
            onSelect(position)
        }
    }

    class ThumbHolder(
        private val binding: ItemPhotoThumbBinding,
        private val thumbCache: LruCache<String, Bitmap>
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: PhotoItem, isSelected: Boolean, onClick: () -> Unit) {
            val cached = thumbCache.get(item.localPath)
            if (cached != null && !cached.isRecycled) {
                binding.ivThumb.setImageBitmap(cached)
            } else {
                val decoded = decodeTinyThumb(item.localPath)
                if (decoded != null) {
                    thumbCache.put(item.localPath, decoded)
                }
                binding.ivThumb.setImageBitmap(decoded)
            }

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

        private fun decodeTinyThumb(path: String): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > 180) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            return BitmapFactory.decodeFile(path, opts)
        }
    }
}
