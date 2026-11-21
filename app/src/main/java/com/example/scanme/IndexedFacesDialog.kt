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
import com.example.scanme.databinding.DialogIndexedFacesBinding

class IndexedFacesDialog(
    context: Context,
    private val faces: List<ReferenceFaceEntity>,
    private val onPersonRenamed: (oldName: String, newName: String) -> Unit,
    private val onPersonDeleted: (personName: String) -> Unit,
    private val onPeopleMerged: (targetName: String, oldNames: List<String>) -> Unit,
    private val onAddPersonRequested: () -> Unit,
    private val onAddPhotosToPerson: (personName: String) -> Unit,
    private val onSinglePhotoDeleted: (photoId: Long, personName: String) -> Unit,
    private val onChangeFolder: () -> Unit,
    private val onSinglePhotoMoved: ((photoId: Long, newPersonName: String) -> Unit)? = null,
    private val onDeleteAllRequested: (() -> Unit)? = null
) : Dialog(context) {

    private lateinit var binding: DialogIndexedFacesBinding
    private lateinit var adapter: PersonGroupAdapter
    private val personGroups = mutableListOf<PersonGroup>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        binding = DialogIndexedFacesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        window?.setBackgroundDrawable(ColorDrawable(Color.parseColor("#0F172A")))

        setupUI()
    }

    private fun setupUI() {
        binding.btnCloseIndexed.setOnClickListener {
            dismiss()
        }

        binding.btnChangeFolderInDialog.setOnClickListener {
            dismiss()
            onChangeFolder()
        }

        binding.btnSelectFolderEmpty.setOnClickListener {
            dismiss()
            onChangeFolder()
        }

        binding.btnAddPersonInDialog.setOnClickListener {
            dismiss()
            onAddPersonRequested()
        }

        binding.btnDeleteAllInDialog.setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(context)
                .setTitle("Delete All Reference Faces?")
                .setMessage("This will permanently remove all enrolled people and reference photos from the database.\n\nThis action cannot be undone.")
                .setPositiveButton("Delete All") { _, _ ->
                    onDeleteAllRequested?.invoke()
                    dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        buildPersonGroups()

        adapter = PersonGroupAdapter(
            onPersonClick = { selectedGroup ->
                PersonDetailsDialog(
                    context = context,
                    personGroup = selectedGroup,
                    onPersonRenamed = { oldName, newName ->
                        onPersonRenamed(oldName, newName)
                        selectedGroup.personName = newName
                        adapter.notifyDataSetChanged()
                    },
                    onPersonDeleted = { name ->
                        onPersonDeleted(name)
                        personGroups.removeAll { it.personName == name }
                        adapter.notifyDataSetChanged()
                        updateCountHeader()
                    },
                    onAddPhotosRequested = { name ->
                        dismiss()
                        onAddPhotosToPerson(name)
                    },
                    onSinglePhotoDeleted = { id, name ->
                        onSinglePhotoDeleted(id, name)
                        adapter.notifyDataSetChanged()
                        updateCountHeader()
                    },
                    onSinglePhotoMoved = { id, newName ->
                        onSinglePhotoMoved?.invoke(id, newName)
                        dismiss()
                    }
                ).show()
            },
            onPersonDelete = { selectedGroup ->
                confirmDeletePerson(selectedGroup)
            },
            onSelectionChanged = {
                updateMergeBarState()
            }
        )

        binding.rvIndexedFaces.layoutManager = GridLayoutManager(context, 2)
        binding.rvIndexedFaces.adapter = adapter
        adapter.submitList(personGroups.toList())

        // Merge mode toggle
        binding.btnMergeInDialog.setOnClickListener {
            val nextState = !adapter.isMergeMode
            adapter.isMergeMode = nextState
            binding.layoutMergeBar.visibility = if (nextState) View.VISIBLE else View.GONE
            updateMergeButtonState(nextState)
            if (nextState) {
                updateMergeBarState()
            } else {
                clearSelections()
            }
        }

        binding.btnCancelMerge.setOnClickListener {
            adapter.isMergeMode = false
            binding.layoutMergeBar.visibility = View.GONE
            updateMergeButtonState(false)
            clearSelections()
        }

        binding.btnConfirmMerge.setOnClickListener {
            showConfirmMergeDialog()
        }

        updateCountHeader()
    }

    private fun buildPersonGroups() {
        personGroups.clear()
        val groupedMap = faces.groupBy { it.personName }
        for ((name, list) in groupedMap) {
            personGroups.add(
                PersonGroup(
                    personName = name,
                    primaryPhotoUri = list.first().photoUriString,
                    photoCount = list.size,
                    entities = list.toMutableList()
                )
            )
        }
        personGroups.sortByDescending { it.photoCount }
    }

    private fun updateCountHeader() {
        val peopleCount = personGroups.size
        val totalPhotos = personGroups.sumOf { it.photoCount }
        binding.tvIndexedCount.text = "$peopleCount people ($totalPhotos photos)"

        if (personGroups.isEmpty()) {
            binding.layoutEmptyIndexed.visibility = View.VISIBLE
            binding.rvIndexedFaces.visibility = View.GONE
            binding.btnMergeInDialog.visibility = View.GONE
        } else {
            binding.layoutEmptyIndexed.visibility = View.GONE
            binding.rvIndexedFaces.visibility = View.VISIBLE
            binding.btnMergeInDialog.visibility = View.VISIBLE
        }
    }

    private fun updateMergeBarState() {
        val selected = personGroups.filter { it.isSelected }
        val count = selected.size
        binding.tvMergeCount.text = if (count == 0) {
            "Select 2 or more people to merge"
        } else {
            "Selected $count people to merge"
        }
        binding.btnConfirmMerge.isEnabled = (count >= 2)
    }

    private fun updateMergeButtonState(isActive: Boolean) {
        if (isActive) {
            binding.btnMergeInDialog.setColorFilter(Color.parseColor("#38BDF8"))
        } else {
            binding.btnMergeInDialog.setColorFilter(Color.WHITE)
        }
    }

    private fun clearSelections() {
        personGroups.forEach { it.isSelected = false }
        adapter.notifyDataSetChanged()
    }

    private fun confirmDeletePerson(group: PersonGroup) {
        AlertDialog.Builder(context)
            .setTitle("Delete Person")
            .setMessage("Remove '${group.personName}' and all ${group.photoCount} reference photos from matching?")
            .setPositiveButton("Delete") { _, _ ->
                onPersonDeleted(group.personName)
                personGroups.removeAll { it.personName == group.personName }
                adapter.submitList(personGroups.toList())
                updateCountHeader()
                Toast.makeText(context, "Deleted ${group.personName}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showConfirmMergeDialog() {
        val selected = personGroups.filter { it.isSelected }
        if (selected.size < 2) return

        val defaultName = selected.first().personName
        val input = EditText(context).apply {
            setText(defaultName)
            selectAll()
        }
        val container = FrameLayout(context).apply {
            val pad = (16 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(input)
        }

        AlertDialog.Builder(context)
            .setTitle("Merge ${selected.size} People")
            .setMessage("Combine all selected reference photos into one person. Enter person name:")
            .setView(container)
            .setPositiveButton("Merge") { _, _ ->
                val targetName = input.text.toString().trim().ifBlank { defaultName }
                val oldNames = selected.map { it.personName }
                onPeopleMerged(targetName, oldNames)

                // Update in memory
                val targetGroup = selected.first()
                targetGroup.personName = targetName
                for (other in selected.drop(1)) {
                    for (e in other.entities) {
                        e.personName = targetName
                    }
                    targetGroup.entities.addAll(other.entities)
                    personGroups.remove(other)
                }
                targetGroup.entities.forEach { it.personName = targetName }
                targetGroup.photoCount = targetGroup.entities.size

                adapter.isMergeMode = false
                binding.layoutMergeBar.visibility = View.GONE
                updateMergeButtonState(false)
                clearSelections()
                adapter.submitList(personGroups.toList())
                updateCountHeader()

                Toast.makeText(context, "Merged into $targetName (${targetGroup.photoCount} photos)", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
