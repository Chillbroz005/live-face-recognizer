package com.example.scanme

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.scanme.databinding.ItemPersonGroupBinding

class PersonGroupAdapter(
    private val onPersonClick: (PersonGroup) -> Unit,
    private val onPersonDelete: (PersonGroup) -> Unit,
    private val onSelectionChanged: () -> Unit
) : ListAdapter<PersonGroup, PersonGroupAdapter.PersonViewHolder>(DiffCallback) {

    var isMergeMode: Boolean = false
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    var isDeleteMode: Boolean = false
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    val isSelectionActive: Boolean
        get() = isMergeMode || isDeleteMode

    object DiffCallback : DiffUtil.ItemCallback<PersonGroup>() {
        override fun areItemsTheSame(oldItem: PersonGroup, newItem: PersonGroup): Boolean =
            oldItem.personName == newItem.personName

        override fun areContentsTheSame(oldItem: PersonGroup, newItem: PersonGroup): Boolean =
            oldItem.personName == newItem.personName &&
                    oldItem.photoCount == newItem.photoCount &&
                    oldItem.isSelected == newItem.isSelected &&
                    oldItem.primaryPhotoUri == newItem.primaryPhotoUri
    }

    inner class PersonViewHolder(private val binding: ItemPersonGroupBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: PersonGroup) {
            binding.tvPersonGroupName.text = item.personName
            val countText = if (item.photoCount == 1) "1 Photo" else "${item.photoCount} Photos"
            binding.tvPhotoCountBadge.text = countText
            binding.tvPersonSubtitle.text = "Tap to view $countText"

            Glide.with(binding.ivPersonThumbnail.context)
                .load(Uri.parse(item.primaryPhotoUri))
                .centerCrop()
                .placeholder(R.drawable.badge_background)
                .into(binding.ivPersonThumbnail)

            if (isSelectionActive) {
                binding.cbSelectPerson.visibility = View.VISIBLE
                binding.cbSelectPerson.setOnCheckedChangeListener(null)
                binding.cbSelectPerson.isChecked = item.isSelected
                binding.btnDeleteGroup.visibility = View.GONE

                binding.cbSelectPerson.setOnCheckedChangeListener { _, isChecked ->
                    item.isSelected = isChecked
                    item.selectedAt = if (isChecked) System.currentTimeMillis() else 0L
                    onSelectionChanged()
                }

                binding.root.setOnClickListener {
                    val newState = !item.isSelected
                    item.isSelected = newState
                    item.selectedAt = if (newState) System.currentTimeMillis() else 0L
                    binding.cbSelectPerson.setOnCheckedChangeListener(null)
                    binding.cbSelectPerson.isChecked = newState
                    binding.cbSelectPerson.setOnCheckedChangeListener { _, isChecked ->
                        item.isSelected = isChecked
                        item.selectedAt = if (isChecked) System.currentTimeMillis() else 0L
                        onSelectionChanged()
                    }
                    onSelectionChanged()
                }
            } else {
                binding.cbSelectPerson.setOnCheckedChangeListener(null)
                binding.cbSelectPerson.visibility = View.GONE
                binding.btnDeleteGroup.visibility = View.VISIBLE

                binding.btnDeleteGroup.setOnClickListener {
                    onPersonDelete(item)
                }

                binding.root.setOnClickListener {
                    onPersonClick(item)
                }
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PersonViewHolder {
        val binding = ItemPersonGroupBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return PersonViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PersonViewHolder, position: Int) {
        holder.bind(getItem(position))
    }
}
