package com.example.scanme

import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.scanme.databinding.ItemDetectionBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DetectionAdapter(
    private val onItemClick: ((DetectionRecordEntity) -> Unit)? = null
) : ListAdapter<DetectionRecordEntity, DetectionAdapter.DetectionViewHolder>(DiffCallback) {

    private val timeFormat = SimpleDateFormat("MMM dd, yyyy · hh:mm:ss a", Locale.getDefault())

    object DiffCallback : DiffUtil.ItemCallback<DetectionRecordEntity>() {
        override fun areItemsTheSame(
            oldItem: DetectionRecordEntity,
            newItem: DetectionRecordEntity
        ): Boolean = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: DetectionRecordEntity,
            newItem: DetectionRecordEntity
        ): Boolean = oldItem == newItem
    }

    inner class DetectionViewHolder(private val binding: ItemDetectionBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: DetectionRecordEntity) {
            binding.tvPersonName.text = item.personName
            binding.tvDetectionTime.text = timeFormat.format(Date(item.timestamp))

            val percent = (item.confidence * 100).toInt()
            binding.tvConfidenceBadge.text = "$percent% Match"

            Glide.with(binding.ivFolderPhoto.context)
                .load(Uri.parse(item.photoUriString))
                .centerCrop()
                .placeholder(R.drawable.badge_background)
                .into(binding.ivFolderPhoto)

            binding.root.setOnClickListener {
                onItemClick?.invoke(item)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DetectionViewHolder {
        val binding = ItemDetectionBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return DetectionViewHolder(binding)
    }

    override fun onBindViewHolder(holder: DetectionViewHolder, position: Int) {
        holder.bind(getItem(position))
    }
}
