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

            if (isMergeMode) {
                binding.cbSelectPerson.visibility = View.VISIBLE
                binding.cbSelectPerson.isChecked = item.isSelected
                binding.btnDeleteGroup.visibility = View.GONE

                binding.cbSelectPerson.setOnCheckedChangeListener { _, isChecked ->
                    item.isSelected = isChecked
                    onSelectionChanged()
                }

                binding.root.setOnClickListener {
                    item.isSelected = !item.isSelected
                    binding.cbSelectPerson.isChecked = item.isSelected
                    onSelectionChanged()
                }
            } else {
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
