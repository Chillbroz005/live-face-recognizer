package com.example.scanme

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.documentfile.provider.DocumentFile

class FolderManager(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("scan_me_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_FOLDER_URI = "folder_uri"
        private const val KEY_FOLDER_NAME = "folder_name"
        private const val KEY_BG_SCAN_ENABLED = "bg_scan_enabled"
        private val IMAGE_MIME_TYPES = setOf(
            "image/jpeg",
            "image/png",
            "image/webp",
            "image/bmp",
            "image/heic",
            "image/heif"
        )
    }

    fun saveFolderUri(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        try {
            context.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // Already persisted or not applicable
        }

        val docFile = DocumentFile.fromTreeUri(context, uri)
        val displayName = docFile?.name ?: uri.lastPathSegment ?: "Selected Folder"

        prefs.edit()
            .putString(KEY_FOLDER_URI, uri.toString())
            .putString(KEY_FOLDER_NAME, displayName)
            .apply()
    }

    fun getFolderUri(): Uri? {
        val uriStr = prefs.getString(KEY_FOLDER_URI, null) ?: return null
        return Uri.parse(uriStr)
    }

    fun getFolderName(): String? {
        return prefs.getString(KEY_FOLDER_NAME, null)
    }

    fun isBackgroundScanEnabled(): Boolean {
        return prefs.getBoolean(KEY_BG_SCAN_ENABLED, false)
    }

    fun setBackgroundScanEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BG_SCAN_ENABLED, enabled).apply()
    }

    fun listImagesInFolder(treeUri: Uri): List<DocumentFile> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val images = mutableListOf<DocumentFile>()
        traverseImages(root, images)
        return images
    }

    private fun traverseImages(dir: DocumentFile, outList: MutableList<DocumentFile>) {
        if (!dir.canRead()) return
        val files = dir.listFiles()
        for (file in files) {
            if (file.isDirectory) {
                traverseImages(file, outList)
            } else if (file.isFile) {
                val type = file.type?.lowercase()
                val name = file.name?.lowercase() ?: ""
                val isImage = (type != null && IMAGE_MIME_TYPES.contains(type)) ||
                        name.endsWith(".jpg") || name.endsWith(".jpeg") ||
                        name.endsWith(".png") || name.endsWith(".webp") ||
                        name.endsWith(".heic") || name.endsWith(".heif")
                if (isImage) {
                    outList.add(file)
                }
            }
        }
    }
}
