package com.example.scanme

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import com.example.scanme.databinding.DialogPersonDetailsBinding

class PersonDetailsDialog(
    context: Context,
    private val personGroup: PersonGroup,
    private val onPersonRenamed: (oldName: String, newName: String) -> Unit,
    private val onPersonDeleted: (personName: String) -> Unit,
    private val onAddPhotosRequested: (personName: String) -> Unit,
    private val onSinglePhotoDeleted: (photoId: Long, personName: String) -> Unit,
    private val onSinglePhotoMoved: ((photoId: Long, newPersonName: String) -> Unit)? = null
) : Dialog(context) {

    private lateinit var binding: DialogPersonDetailsBinding
    private lateinit var adapter: IndexedFaceAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        binding = DialogPersonDetailsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        window?.setBackgroundDrawable(ColorDrawable(Color.parseColor("#0F172A")))

        binding.btnClosePersonDetails.setOnClickListener {
            dismiss()
        }

        binding.tvDetailsPersonName.text = personGroup.personName
        updatePhotoCountText()

        val waHelper = WhatsAppAlertHelper(context)
        val alertSwitch = android.widget.Switch(context).apply {
            text = "WhatsApp Alerts"
            setTextColor(Color.WHITE)
            isChecked = waHelper.isPersonAlertEnabled(personGroup.personName)
            setPadding(16, 8, 16, 8)
            setOnCheckedChangeListener { _, isChecked ->
                waHelper.setPersonAlertEnabled(personGroup.personName, isChecked)
            }
        }
        (binding.tvDetailsPersonName.parent as? ViewGroup)?.addView(alertSwitch)

        binding.btnSocialSearch.setOnClickListener {
            val facesToSearch = if (adapter.selectedIds.isNotEmpty()) {
                personGroup.entities.filter { adapter.selectedIds.contains(it.id) }
            } else {
                personGroup.entities
            }
            SocialSearchDialog(context, personGroup.personName, facesToSearch).show()
        }

        binding.btnToggleSelectMode.setOnClickListener {
            val next = !adapter.isSelectionMode
            adapter.isSelectionMode = next
            binding.layoutPersonSelectionBar.visibility = if (next) View.VISIBLE else View.GONE
            binding.btnToggleSelectMode.text = if (next) "Done" else "Select"
            if (next) {
                adapter.selectedIds.clear()
                updateSelectionBar()
            }
        }

        binding.btnAddPhotosToPerson.setOnClickListener {
            onAddPhotosRequested(personGroup.personName)
            dismiss()
        }

        binding.btnRenamePerson.setOnClickListener {
            showRenameDialog()
        }

        binding.btnDeletePersonInDetails.setOnClickListener {
            AlertDialog.Builder(context)
                .setTitle("Delete Person")
                .setMessage("Remove '${personGroup.personName}' and all ${personGroup.photoCount} photos?")
                .setPositiveButton("Delete") { _, _ ->
                    onPersonDeleted(personGroup.personName)
                    dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        binding.cbSelectAllPersonPhotos.setOnClickListener {
            val checked = binding.cbSelectAllPersonPhotos.isChecked
            if (checked) {
                adapter.selectedIds.addAll(personGroup.entities.map { it.id })
            } else {
                adapter.selectedIds.clear()
            }
            adapter.notifyDataSetChanged()
            updateSelectionBar()
        }

        binding.btnSearchSelectedFaces.setOnClickListener {
            val facesToSearch = if (adapter.selectedIds.isNotEmpty()) {
                personGroup.entities.filter { adapter.selectedIds.contains(it.id) }
            } else {
                personGroup.entities
            }
            SocialSearchDialog(context, personGroup.personName, facesToSearch).show()
        }

        binding.btnDeleteSelectedPhotos.setOnClickListener {
            val selected = personGroup.entities.filter { adapter.selectedIds.contains(it.id) }
            if (selected.isEmpty()) return@setOnClickListener

            AlertDialog.Builder(context)
                .setTitle("Delete ${selected.size} Reference Photo(s)?")
                .setMessage("Permanently remove ${selected.size} photo(s) of '${personGroup.personName}'?")
                .setPositiveButton("Delete") { _, _ ->
                    for (photo in selected) {
                        personGroup.entities.removeAll { it.id == photo.id }
                        onSinglePhotoDeleted(photo.id, personGroup.personName)
                    }
                    adapter.selectedIds.clear()
                    personGroup.photoCount = personGroup.entities.size
                    updatePhotoCountText()

                    if (personGroup.entities.isEmpty()) {
                        onPersonDeleted(personGroup.personName)
                        dismiss()
                    } else {
                        adapter.submitList(personGroup.entities.toList())
                        updateSelectionBar()
                        Toast.makeText(context, "Deleted ${selected.size} photo(s)", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        adapter = IndexedFaceAdapter(
            onFaceClick = { selectedFace ->
                AlertDialog.Builder(context)
                    .setTitle(personGroup.personName)
                    .setItems(arrayOf("View Full Photo", "Set as Main Pic")) { _, which ->
                        if (which == 0) {
                            PhotoZoomDialog(
                                context,
                                personGroup.personName,
                                selectedFace.photoUriString
                            ).show()
                        } else {
                            personGroup.primaryPhotoUri = selectedFace.photoUriString
                            context.getSharedPreferences("scan_me_prefs", Context.MODE_PRIVATE)
                                .edit()
                                .putString("pref_main_pic_${personGroup.personName}", selectedFace.photoUriString)
                                .apply()
                            Toast.makeText(context, "Main profile photo updated!", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .show()
            },
            onFaceDelete = { faceToDelete ->
                confirmDeleteSinglePhoto(faceToDelete)
            }
        ).apply {
            onSelectionChanged = {
                updateSelectionBar()
            }
        }

        binding.rvPersonPhotos.layoutManager = GridLayoutManager(context, 2)
        binding.rvPersonPhotos.adapter = adapter
        adapter.submitList(personGroup.entities.toList())
    }

    private fun updateSelectionBar() {
        val count = adapter.selectedIds.size
        val total = personGroup.entities.size
        binding.tvPersonSelectionCount.text = "$count of $total selected"
        binding.btnSearchSelectedFaces.text = if (count > 0) "Search ($count)" else "Search (All)"
        binding.btnDeleteSelectedPhotos.text = if (count > 0) "Delete ($count)" else "Delete"
        binding.btnDeleteSelectedPhotos.isEnabled = count > 0
        binding.cbSelectAllPersonPhotos.isChecked = (count == total && total > 0)
    }

    private fun updatePhotoCountText() {
        val count = personGroup.photoCount
        binding.tvDetailsPhotoCount.text = if (count == 1) "1 Reference Photo" else "$count Reference Photos"
    }

    private fun confirmDeleteSinglePhoto(face: ReferenceFaceEntity) {
        val options = arrayOf("Move to New Person", "Delete Photo")
        AlertDialog.Builder(context)
            .setTitle("Manage Reference Photo")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showMovePhotoDialog(face)
                    1 -> executeDeletePhoto(face)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showMovePhotoDialog(face: ReferenceFaceEntity) {
        val input = EditText(context).apply {
            hint = "Enter new person name"
        }
        val container = FrameLayout(context).apply {
            val pad = (16 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(input)
        }

        AlertDialog.Builder(context)
            .setTitle("Move to New Person")
            .setMessage("Separate this photo into their own person group:")
            .setView(container)
            .setPositiveButton("Move") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty() && newName != personGroup.personName) {
                    personGroup.entities.removeAll { it.id == face.id }
                    personGroup.photoCount = personGroup.entities.size
                    updatePhotoCountText()

                    if (personGroup.entities.isEmpty()) {
                        onPersonDeleted(personGroup.personName)
                        dismiss()
                    } else {
                        adapter.submitList(personGroup.entities.toList())
                    }
                    onSinglePhotoMoved?.invoke(face.id, newName)
                    Toast.makeText(context, "Moved to '$newName'", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun executeDeletePhoto(face: ReferenceFaceEntity) {
        personGroup.entities.removeAll { it.id == face.id }
        personGroup.photoCount = personGroup.entities.size
        updatePhotoCountText()

        if (personGroup.entities.isEmpty()) {
            onPersonDeleted(personGroup.personName)
            dismiss()
        } else {
            adapter.submitList(personGroup.entities.toList())
            onSinglePhotoDeleted(face.id, personGroup.personName)
            Toast.makeText(context, "Deleted photo", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showRenameDialog() {
        val input = EditText(context).apply {
            setText(personGroup.personName)
            selectAll()
        }
        val container = FrameLayout(context).apply {
            val pad = (16 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(input)
        }

        AlertDialog.Builder(context)
            .setTitle("Rename Person")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotBlank() && newName != personGroup.personName) {
                    val oldName = personGroup.personName
                    personGroup.personName = newName
                    personGroup.entities.forEach { it.personName = newName }
                    binding.tvDetailsPersonName.text = newName
                    adapter.submitList(personGroup.entities.toList())
                    onPersonRenamed(oldName, newName)
                    Toast.makeText(context, "Renamed to $newName", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
