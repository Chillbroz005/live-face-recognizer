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

        binding.btnSettingsInDialog.setOnClickListener {
            IndexingSettingsDialog(context) {
                dismiss()
                onChangeFolder()
            }.show()
        }

        binding.btnAddPersonInDialog.setOnClickListener {
            dismiss()
            onAddPersonRequested()
        }

        // Globe icon triggers Mass Reverse Search across people
        binding.btnReverseSearchInDialog.setOnClickListener {
            if (personGroups.isEmpty()) {
                Toast.makeText(context, "No indexed faces to search", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val selected = personGroups.filter { it.isSelected }
            if (selected.isNotEmpty()) {
                val allFaces = selected.flatMap { it.entities }
                val title = if (selected.size == 1) selected.first().personName else "${selected.size} People"
                SocialSearchDialog(context, title, allFaces).show()
            } else {
                // Enter Selection Mode and select all by default for Mass Reverse Search
                adapter.isDeleteMode = true
                adapter.isMergeMode = false
                binding.layoutMergeBar.visibility = View.GONE
                updateMergeButtonState(false)
                personGroups.forEach { it.isSelected = true }
                binding.layoutDeleteSelectionBar.visibility = View.VISIBLE
                adapter.notifyDataSetChanged()
                updateDeleteBarState()
                Toast.makeText(context, "All people selected for Mass Reverse Search. Tap 'Web Search' or select specific people.", Toast.LENGTH_LONG).show()
            }
        }

        // Trash icon toggles Multi-Selection Delete mode
        binding.btnDeleteAllInDialog.setOnClickListener {
            if (personGroups.isEmpty()) return@setOnClickListener
            val nextState = !adapter.isDeleteMode
            adapter.isDeleteMode = nextState
            if (nextState) {
                adapter.isMergeMode = false
                binding.layoutMergeBar.visibility = View.GONE
                updateMergeButtonState(false)
                clearSelections()
                binding.layoutDeleteSelectionBar.visibility = View.VISIBLE
                updateDeleteBarState()
            } else {
                binding.layoutDeleteSelectionBar.visibility = View.GONE
                clearSelections()
            }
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
                if (adapter.isMergeMode) updateMergeBarState()
                if (adapter.isDeleteMode) updateDeleteBarState()
            }
        )

        val prefs = context.getSharedPreferences("scan_me_prefs", Context.MODE_PRIVATE)
        var isGridView = prefs.getBoolean("pref_indexed_grid_view", true)
        binding.rvIndexedFaces.layoutManager = if (isGridView) {
            GridLayoutManager(context, 2)
        } else {
            androidx.recyclerview.widget.LinearLayoutManager(context)
        }
        binding.rvIndexedFaces.adapter = adapter

        val btnToggleView = android.widget.Button(context).apply {
            text = if (isGridView) "List" else "Grid"
            setTextColor(Color.parseColor("#38BDF8"))
            setBackgroundColor(Color.TRANSPARENT)
            textSize = 12f
            setPadding(12, 0, 12, 0)
            setOnClickListener {
                isGridView = !isGridView
                prefs.edit().putBoolean("pref_indexed_grid_view", isGridView).apply()
                text = if (isGridView) "List" else "Grid"
                binding.rvIndexedFaces.layoutManager = if (isGridView) {
                    GridLayoutManager(context, 2)
                } else {
                    androidx.recyclerview.widget.LinearLayoutManager(context)
                }
            }
        }
        (binding.btnMergeInDialog.parent as? ViewGroup)?.addView(btnToggleView, 2)
        adapter.submitList(personGroups.toList())

        // Merge mode toggle
        binding.btnMergeInDialog.setOnClickListener {
            val nextState = !adapter.isMergeMode
            adapter.isMergeMode = nextState
            if (nextState) {
                adapter.isDeleteMode = false
                binding.layoutDeleteSelectionBar.visibility = View.GONE
            }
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

        // Delete Selection mode listeners
        binding.cbSelectAllDelete.setOnClickListener {
            val isChecked = binding.cbSelectAllDelete.isChecked
            personGroups.forEach { it.isSelected = isChecked }
            adapter.notifyDataSetChanged()
            updateDeleteBarState()
        }

        binding.btnCancelDeleteSelection.setOnClickListener {
            adapter.isDeleteMode = false
            binding.layoutDeleteSelectionBar.visibility = View.GONE
            clearSelections()
        }

        binding.btnReverseSearchSelected.setOnClickListener {
            val selected = personGroups.filter { it.isSelected }
            if (selected.isEmpty()) return@setOnClickListener
            val allFaces = selected.flatMap { it.entities }
            val title = if (selected.size == 1) selected.first().personName else "${selected.size} People"
            SocialSearchDialog(context, title, allFaces).show()
        }

        binding.btnConfirmDeleteSelected.setOnClickListener {
            val selected = personGroups.filter { it.isSelected }
            if (selected.isEmpty()) return@setOnClickListener

            val isAll = selected.size == personGroups.size
            if (isAll) {
                androidx.appcompat.app.AlertDialog.Builder(context)
                    .setTitle("Delete All Reference Faces?")
                    .setMessage("Are you sure you want to delete ALL reference faces? All ${selected.size} people and their reference photos will be permanently removed.\n\nThis action cannot be undone.")
                    .setPositiveButton("Delete All") { _, _ ->
                        onDeleteAllRequested?.invoke()
                        personGroups.clear()
                        adapter.isDeleteMode = false
                        binding.layoutDeleteSelectionBar.visibility = View.GONE
                        clearSelections()
                        adapter.submitList(personGroups.toList())
                        updateCountHeader()
                        Toast.makeText(context, "All reference faces deleted", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            } else {
                androidx.appcompat.app.AlertDialog.Builder(context)
                    .setTitle("Delete ${selected.size} Selected People?")
                    .setMessage("Remove ${selected.size} selected people and all their reference photos from the database?\n\nThis action cannot be undone.")
                    .setPositiveButton("Delete") { _, _ ->
                        for (p in selected) {
                            onPersonDeleted(p.personName)
                        }
                        personGroups.removeAll(selected)
                        adapter.isDeleteMode = false
                        binding.layoutDeleteSelectionBar.visibility = View.GONE
                        clearSelections()
                        adapter.submitList(personGroups.toList())
                        updateCountHeader()
                        Toast.makeText(context, "Deleted ${selected.size} people", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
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
        val selected = personGroups.filter { it.isSelected }.sortedBy { it.selectedAt }
        if (selected.size < 2) return

        val targetGroup = selected.first()
        val defaultName = targetGroup.personName
        val input = EditText(context).apply {
            setText(defaultName)
            selectAll()
        }
        val container = FrameLayout(context).apply {
            val pad = (16 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(input)
        }

        val otherNames = selected.drop(1).joinToString(", ") { it.personName }
        AlertDialog.Builder(context)
            .setTitle("Merge ${selected.size} People")
            .setMessage("Photos from ($otherNames) will be merged into ${targetGroup.personName}. Confirm or edit target name:")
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

    private fun updateDeleteBarState() {
        val selectedCount = personGroups.count { it.isSelected }
        val total = personGroups.size
        binding.tvDeleteSelectionCount.text = "$selectedCount of $total selected"
        binding.btnConfirmDeleteSelected.isEnabled = selectedCount > 0
        binding.btnConfirmDeleteSelected.text = if (selectedCount > 0) "Delete ($selectedCount)" else "Delete"
        binding.btnReverseSearchSelected.isEnabled = selectedCount > 0
        binding.btnReverseSearchSelected.text = if (selectedCount > 0) "Web Search ($selectedCount)" else "Web Search"
        binding.cbSelectAllDelete.isChecked = (selectedCount == total && total > 0)
    }
}
