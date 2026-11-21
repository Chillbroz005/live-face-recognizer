package com.example.scanme

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import com.example.scanme.databinding.DialogBackupRestoreBinding

class BackupRestoreDialog(
    context: Context,
    private val backupManager: BackupManager,
    private val onChangeFolder: () -> Unit,
    private val onResetDefaultFolder: () -> Unit,
    private val onStartBackup: (onComplete: (BackupResult) -> Unit) -> Unit,
    private val onStartRestore: () -> Unit
) : Dialog(context) {

    private lateinit var binding: DialogBackupRestoreBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = DialogBackupRestoreBinding.inflate(LayoutInflater.from(context))
        setContentView(binding.root)

        window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        updateLocationText()

        binding.btnCloseBackupDialog.setOnClickListener {
            dismiss()
        }

        binding.btnChangeBackupFolder.setOnClickListener {
            onChangeFolder()
        }

        binding.btnResetBackupFolder.setOnClickListener {
            onResetDefaultFolder()
            updateLocationText()
            Toast.makeText(context, "Reset to default backup location", Toast.LENGTH_SHORT).show()
        }

        binding.btnStartBackup.setOnClickListener {
            binding.btnStartBackup.isEnabled = false
            binding.pbBackupProgress.visibility = View.VISIBLE
            binding.tvBackupStatus.visibility = View.GONE

            onStartBackup { result ->
                binding.btnStartBackup.isEnabled = true
                binding.pbBackupProgress.visibility = View.GONE
                binding.tvBackupStatus.visibility = View.VISIBLE

                if (result.success) {
                    binding.tvBackupStatus.text = "✓ Backed up ${result.peopleCount} people (${result.photosCount} photos) successfully!\nSaved to: ${result.locationDescription}"
                    binding.tvBackupStatus.setTextColor(0xFF10B981.toInt())
                } else {
                    binding.tvBackupStatus.text = "✗ Backup failed: ${result.errorMessage}"
                    binding.tvBackupStatus.setTextColor(0xFFEF4444.toInt())
                }
            }
        }

        binding.btnStartRestore.setOnClickListener {
            onStartRestore()
        }
    }

    fun updateLocationText() {
        if (::binding.isInitialized) {
            binding.tvCurrentBackupLocation.text = backupManager.getBackupFolderDisplayName()
        }
    }
}
