package com.example.scanme

import androidx.appcompat.app.AppCompatDialog
import android.content.Context
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.View
import android.view.Window
import com.example.scanme.databinding.DialogRegisteredFacesBinding
import androidx.recyclerview.widget.GridLayoutManager

class RegisteredFacesDialog(
    context: Context,
    private val faces: List<ReferenceFaceEntity>,
    private val onIndexedRequested: () -> Unit,
    private val onMoveRequested: (Set<Long>) -> Unit
) : AppCompatDialog(context) {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val binding = DialogRegisteredFacesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window?.setLayout(MATCH_PARENT, MATCH_PARENT)
        binding.btnCloseRegistered.setOnClickListener { dismiss() }
        binding.btnIndexedView.setOnClickListener {
            dismiss()
            onIndexedRequested()
        }
        if (faces.isEmpty()) {
            binding.tvRegisteredEmpty.visibility = View.VISIBLE
            return
        }

        val adapter = IndexedFaceAdapter(onFaceClick = {}, showPersonName = true).apply {
            isSelectionMode = true
            submitList(faces)
        }
        binding.rvRegisteredFaces.layoutManager = GridLayoutManager(context, 2)
        binding.rvRegisteredFaces.adapter = adapter
        binding.btnMoveAll.visibility = View.VISIBLE
        binding.btnMoveAll.setOnClickListener { move(faces.map { it.id }.toSet()) }
        binding.btnMoveSelected.setOnClickListener { move(adapter.selectedIds.toSet()) }
        adapter.onSelectionChanged = {
            val hasSelection = adapter.selectedIds.isNotEmpty()
            binding.btnMoveSelected.visibility = if (hasSelection) View.VISIBLE else View.GONE
            binding.btnMoveAll.visibility = if (hasSelection) View.GONE else View.VISIBLE
        }
    }

    private fun move(ids: Set<Long>) {
        if (ids.isEmpty()) return
        dismiss()
        onMoveRequested(ids)
    }
}
