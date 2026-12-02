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
    private val onFaceDelete: ((ReferenceFaceEntity) -> Unit)? = null,
    private val showPersonName: Boolean = false
) : ListAdapter<ReferenceFaceEntity, IndexedFaceAdapter.FaceViewHolder>(DiffCallback) {

    var isSelectionMode: Boolean = false
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    val selectedIds = mutableSetOf<Long>()
    var onSelectionChanged: (() -> Unit)? = null

    object DiffCallback : DiffUtil.ItemCallback<ReferenceFaceEntity>() {
        override fun areItemsTheSame(oldItem: ReferenceFaceEntity, newItem: ReferenceFaceEntity): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: ReferenceFaceEntity, newItem: ReferenceFaceEntity): Boolean =
            oldItem == newItem
    }

    inner class FaceViewHolder(private val binding: ItemIndexedFaceBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ReferenceFaceEntity, position: Int) {
            binding.tvFacePersonName.text = if (showPersonName) item.personName else "Photo ${position + 1}"

            Glide.with(binding.ivFaceThumbnail.context)
                .load(Uri.parse(item.photoUriString))
                .circleCrop()
                .placeholder(R.drawable.badge_background)
                .into(binding.ivFaceThumbnail)

            if (isSelectionMode) {
                binding.cbSelectFace.visibility = View.VISIBLE
                binding.cbSelectFace.setOnCheckedChangeListener(null)
                binding.cbSelectFace.isChecked = selectedIds.contains(item.id)
                binding.btnDeleteFaceItem.visibility = View.GONE

                binding.cbSelectFace.setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) selectedIds.add(item.id) else selectedIds.remove(item.id)
                    onSelectionChanged?.invoke()
                }

                binding.root.setOnClickListener {
                    binding.cbSelectFace.toggle()
                }
            } else {
                binding.cbSelectFace.visibility = View.GONE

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
