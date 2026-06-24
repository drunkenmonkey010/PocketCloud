package com.example.pocketcloudappforsharing.ui

import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.pocketcloudappforsharing.databinding.ItemFileBinding

data class SharedFileItem(
    val name: String,
    val sizeBytes: Long,
    val uploader: String?,
    val timestampMs: Long,
    val previewUri: Uri?
)

class FileAdapter(
    private val onDownload: ((SharedFileItem) -> Unit)? = null,
    private val onItemClick: ((SharedFileItem) -> Unit)? = null,
    private val showDownloadButton: Boolean = true
) : ListAdapter<SharedFileItem, FileViewHolder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FileViewHolder {
        val binding = ItemFileBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return FileViewHolder(binding)
    }

    override fun onBindViewHolder(holder: FileViewHolder, position: Int) {
        val item = getItem(position)
        holder.bind(item)
        holder.binding.btnDownload.apply {
            visibility = if (showDownloadButton) android.view.View.VISIBLE else android.view.View.GONE
            setOnClickListener { onDownload?.invoke(item) }
        }
        holder.binding.root.setOnClickListener { onItemClick?.invoke(item) }
    }

    private object Diff : DiffUtil.ItemCallback<SharedFileItem>() {
        override fun areItemsTheSame(oldItem: SharedFileItem, newItem: SharedFileItem): Boolean =
            oldItem.name == newItem.name

        override fun areContentsTheSame(oldItem: SharedFileItem, newItem: SharedFileItem): Boolean =
            oldItem == newItem
    }
}

class FileViewHolder(val binding: ItemFileBinding) : RecyclerView.ViewHolder(binding.root) {
    fun bind(item: SharedFileItem) {
        binding.textName.text = item.name
        val meta = buildString {
            append(formatSize(item.sizeBytes))
            item.uploader?.let { append(" • uploaded by ").append(it) }
        }
        binding.textMeta.text = meta

        val nameLower = item.name.lowercase()
        when {
            item.previewUri != null -> loadThumb(binding.imageThumb, item.previewUri)
            nameLower.endsWith(".jpg") || nameLower.endsWith(".jpeg") || nameLower.endsWith(".png") ->
                binding.imageThumb.setImageResource(android.R.drawable.ic_menu_gallery)
            nameLower.endsWith(".mp4") || nameLower.endsWith(".mkv") ->
                binding.imageThumb.setImageResource(android.R.drawable.ic_media_play)
            nameLower.endsWith(".pdf") || nameLower.endsWith(".doc") || nameLower.endsWith(".docx") ->
                binding.imageThumb.setImageResource(android.R.drawable.ic_menu_agenda)
            else -> binding.imageThumb.setImageResource(android.R.drawable.ic_menu_save)
        }
    }

    private fun loadThumb(view: ImageView, uri: Uri) {
        Glide.with(view).load(uri).centerCrop().into(view)
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
        return String.format("%.1f %s", bytes / Math.pow(1024.0, digitGroups.toDouble()), units[digitGroups])
    }
}

