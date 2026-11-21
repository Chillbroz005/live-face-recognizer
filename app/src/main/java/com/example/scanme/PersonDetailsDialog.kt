package com.example.scanme

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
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

        adapter = IndexedFaceAdapter(
            onFaceClick = { selectedFace ->
                PhotoZoomDialog(
                    context,
                    personGroup.personName,
                    selectedFace.photoUriString
                ).show()
            },
            onFaceDelete = { faceToDelete ->
                confirmDeleteSinglePhoto(faceToDelete)
            }
        )

        binding.rvPersonPhotos.layoutManager = GridLayoutManager(context, 2)
        binding.rvPersonPhotos.adapter = adapter
        adapter.submitList(personGroup.entities.toList())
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
