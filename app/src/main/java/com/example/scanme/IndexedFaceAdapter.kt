package com.example.scanme

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.scanme.databinding.ItemIndexedFaceBinding

class IndexedFaceAdapter(
    private val onFaceClick: (ReferenceFaceEntity) -> Unit,
    private val onFaceDelete: ((ReferenceFaceEntity) -> Unit)? = null
) : ListAdapter<ReferenceFaceEntity, IndexedFaceAdapter.FaceViewHolder>(DiffCallback) {

    object DiffCallback : DiffUtil.ItemCallback<ReferenceFaceEntity>() {
        override fun areItemsTheSame(oldItem: ReferenceFaceEntity, newItem: ReferenceFaceEntity): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: ReferenceFaceEntity, newItem: ReferenceFaceEntity): Boolean =
            oldItem == newItem
    }

    inner class FaceViewHolder(private val binding: ItemIndexedFaceBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ReferenceFaceEntity, position: Int) {
            binding.tvFacePersonName.text = "Photo ${position + 1}"

            Glide.with(binding.ivFaceThumbnail.context)
                .load(Uri.parse(item.photoUriString))
                .centerCrop()
                .placeholder(R.drawable.badge_background)
                .into(binding.ivFaceThumbnail)

            binding.root.setOnClickListener {
                onFaceClick(item)
            }

            if (onFaceDelete != null) {
                binding.btnDeleteFaceItem.visibility = View.VISIBLE
                binding.btnDeleteFaceItem.setOnClickListener {
                    onFaceDelete.invoke(item)
                }
            } else {
                binding.btnDeleteFaceItem.visibility = View.GONE
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FaceViewHolder {
        val binding = ItemIndexedFaceBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return FaceViewHolder(binding)
    }

    override fun onBindViewHolder(holder: FaceViewHolder, position: Int) {
        holder.bind(getItem(position), position)
    }
}
