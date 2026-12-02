package com.example.scanme

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class BackupResult(
    val success: Boolean,
    val fileName: String = "",
    val locationDescription: String = "",
    val peopleCount: Int = 0,
    val photosCount: Int = 0,
    val errorMessage: String? = null
)

data class RestoreResult(
    val success: Boolean,
    val peopleCount: Int = 0,
    val photosCount: Int = 0,
    val detectionsCount: Int = 0,
    val errorMessage: String? = null
)

class BackupManager(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("scan_me_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "BackupManager"
        private const val KEY_BACKUP_FOLDER_URI = "backup_folder_uri"
        private const val KEY_BACKUP_FOLDER_NAME = "backup_folder_name"
    }

    fun getBackupFolderUri(): Uri? {
        val str = prefs.getString(KEY_BACKUP_FOLDER_URI, null) ?: return null
        return Uri.parse(str)
    }

    fun getBackupFolderDisplayName(): String {
        val customName = prefs.getString(KEY_BACKUP_FOLDER_NAME, null)
        return if (!customName.isNullOrBlank()) {
            customName
        } else {
            "Default (Downloads/ScanMe_Backups)"
        }
    }

    fun setBackupFolderUri(uri: Uri) {
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
        }

        val docFile = DocumentFile.fromTreeUri(context, uri)
        val displayName = docFile?.name ?: uri.lastPathSegment ?: "Custom Folder"

        prefs.edit()
            .putString(KEY_BACKUP_FOLDER_URI, uri.toString())
            .putString(KEY_BACKUP_FOLDER_NAME, displayName)
            .apply()
    }

    fun resetToDefaultFolder() {
        prefs.edit()
            .remove(KEY_BACKUP_FOLDER_URI)
            .remove(KEY_BACKUP_FOLDER_NAME)
            .apply()
    }

    suspend fun createBackup(
        faces: List<ReferenceFaceEntity>,
        detections: List<DetectionRecordEntity> = emptyList()
    ): BackupResult = withContext(Dispatchers.IO) {
        if (faces.isEmpty()) {
            return@withContext BackupResult(
                success = false,
                errorMessage = "No indexed reference faces to backup."
            )
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "ScanMe_Backup_$timestamp.zip"

        var outStream: OutputStream? = null
        var locationDesc = ""

        try {
            val customUri = getBackupFolderUri()
            if (customUri != null) {
                val docDir = DocumentFile.fromTreeUri(context, customUri)
                if (docDir != null && docDir.canWrite()) {
                    val createdFile = docDir.createFile("application/zip", fileName)
                    if (createdFile != null) {
                        outStream = context.contentResolver.openOutputStream(createdFile.uri)
                        locationDesc = "${getBackupFolderDisplayName()}/$fileName"
                    }
                }
            }

            // Fallback to default Download directory via MediaStore or direct public File
            if (outStream == null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val contentValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ScanMe_Backups")
                    }
                    val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                    if (uri != null) {
                        outStream = context.contentResolver.openOutputStream(uri)
                        locationDesc = "Downloads/ScanMe_Backups/$fileName"
                    }
                }
            }

            // Secondary fallback to public ExternalStorage directory or App ExternalFiles
            if (outStream == null) {
                val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val backupDir = File(publicDownloads, "ScanMe_Backups")
                if (!backupDir.exists()) backupDir.mkdirs()

                val targetFile = File(backupDir, fileName)
                try {
                    outStream = FileOutputStream(targetFile)
                    locationDesc = targetFile.absolutePath
                } catch (_: Exception) {
                    val fallbackDir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "ScanMe_Backups")
                    if (!fallbackDir.exists()) fallbackDir.mkdirs()
                    val f = File(fallbackDir, fileName)
                    outStream = FileOutputStream(f)
                    locationDesc = f.absolutePath
                }
            }

            if (outStream == null) {
                return@withContext BackupResult(
                    success = false,
                    errorMessage = "Could not open output stream in chosen backup location."
                )
            }

            val zipOut = ZipOutputStream(BufferedOutputStream(outStream))

            // Build manifest JSON
            val manifestJson = JSONObject()
            manifestJson.put("app", "ScanMe")
            manifestJson.put("version", 1)
            manifestJson.put("exportedAt", System.currentTimeMillis())

            val facesArray = JSONArray()
            var thumbCounter = 1

            for (face in faces) {
                val faceObj = JSONObject()
                faceObj.put("personName", face.personName)
                faceObj.put("embeddingCsv", face.embeddingCsv)
                faceObj.put("folderUriString", face.folderUriString)
                faceObj.put("originalPhotoUriString", face.originalPhotoUriString)
                faceObj.put("createdAt", face.createdAt)

                // Write thumbnail into ZIP
                val thumbFileName = "thumb_${thumbCounter++}.jpg"
                val written = writeThumbnailToZip(zipOut, face.photoUriString, "thumbnails/$thumbFileName")
                if (written) {
                    faceObj.put("thumbnailFileName", thumbFileName)
                } else {
                    faceObj.put("thumbnailFileName", "")
                }

                facesArray.put(faceObj)
            }
            manifestJson.put("faces", facesArray)

            val detectionsArray = JSONArray()
            for (det in detections) {
                val detObj = JSONObject()
                detObj.put("personName", det.personName)
                detObj.put("confidence", det.confidence.toDouble())
                detObj.put("timestamp", det.timestamp)
                detectionsArray.put(detObj)
            }
            manifestJson.put("detections", detectionsArray)

            // Write manifest.json to ZIP
            val manifestBytes = manifestJson.toString(2).toByteArray(Charsets.UTF_8)
            zipOut.putNextEntry(ZipEntry("manifest.json"))
            zipOut.write(manifestBytes)
            zipOut.closeEntry()

            zipOut.flush()
            zipOut.close()

            val distinctPeople = faces.map { it.personName }.distinct().size

            BackupResult(
                success = true,
                fileName = fileName,
                locationDescription = locationDesc,
                peopleCount = distinctPeople,
                photosCount = faces.size
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Backup creation failed", e)
            BackupResult(
                success = false,
                errorMessage = e.message ?: "Unknown error creating backup"
            )
        }
    }

    private fun writeThumbnailToZip(zipOut: ZipOutputStream, photoUriString: String, entryPath: String): Boolean {
        if (photoUriString.isBlank()) return false
        var inputStream: InputStream? = null
        try {
            val uri = Uri.parse(photoUriString)
            inputStream = if (uri.scheme == "file") {
                val file = File(uri.path ?: return false)
                if (file.exists() && file.canRead()) FileInputStream(file) else null
            } else {
                context.contentResolver.openInputStream(uri)
            }

            if (inputStream == null) return false

            zipOut.putNextEntry(ZipEntry(entryPath))
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                zipOut.write(buffer, 0, bytesRead)
            }
            zipOut.closeEntry()
            return true
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to write thumbnail to zip: $photoUriString", e)
            return false
        } finally {
            try { inputStream?.close() } catch (_: Exception) {}
        }
    }

    suspend fun restoreFromBackup(
        zipUri: Uri,
        db: FaceDatabase
    ): RestoreResult = withContext(Dispatchers.IO) {
        var zipInput: ZipInputStream? = null
        var restoreDir: File? = null
        var committed = false
        val usedThumbnailUris = mutableSetOf<String>()
        try {
            val rawStream = context.contentResolver.openInputStream(zipUri)
                ?: return@withContext RestoreResult(success = false, errorMessage = "Cannot open selected backup file.")

            zipInput = ZipInputStream(BufferedInputStream(rawStream))

            val extractedThumbnails = mutableMapOf<String, String>() // relativeName -> localFilePath
            val thumbsDir = File(context.filesDir, "face_thumbnails/restore_${UUID.randomUUID()}").apply {
                check(mkdirs()) { "Cannot create restore thumbnail directory." }
            }
            restoreDir = thumbsDir

            var manifestString: String? = null

            var entry: ZipEntry?
            while (zipInput.nextEntry.also { entry = it } != null) {
                val name = entry!!.name
                if (name == "manifest.json") {
                    val baos = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var count: Int
                    while (zipInput.read(buffer).also { count = it } != -1) {
                        baos.write(buffer, 0, count)
                    }
                    manifestString = baos.toString("UTF-8")
                    zipInput.closeEntry()
                } else if (name.startsWith("thumbnails/") && !entry!!.isDirectory) {
                    val fileName = name.substringAfter("thumbnails/")
                    if (fileName.isBlank() || fileName == "." || fileName == ".." ||
                        fileName != File(fileName).name
                    ) {
                        zipInput.closeEntry()
                        continue
                    }
                    val outFile = File(thumbsDir, fileName)
                    FileOutputStream(outFile).use { fos ->
                        val buffer = ByteArray(8192)
                        var count: Int
                        while (zipInput.read(buffer).also { count = it } != -1) {
                            fos.write(buffer, 0, count)
                        }
                    }
                    extractedThumbnails[fileName] = Uri.fromFile(outFile).toString()
                    zipInput.closeEntry()
                } else {
                    zipInput.closeEntry()
                }
            }

            if (manifestString == null) {
                return@withContext RestoreResult(
                    success = false,
                    errorMessage = "Invalid backup archive: manifest.json not found."
                )
            }

            val manifest = JSONObject(manifestString)
            val facesArray = manifest.optJSONArray("faces") ?: JSONArray()
            val detectionsArray = manifest.optJSONArray("detections") ?: JSONArray()

            coroutineContext.ensureActive()
            withContext(NonCancellable) {
                val result = db.withTransaction {
                    val dao = db.faceDao()
                    val existing = dao.getAllReferenceFaces()
                    val facesByPerson = existing.associateBy { it.personName }.toMutableMap()
                    val duplicates = ReferenceFaceDuplicates()
                    val sourceEmbeddings = existing.mapNotNull { face ->
                        face.originalPhotoUriString.takeIf { it.isNotBlank() }?.let { it to face.embeddingCsv }
                    }.toMutableSet()
                    val enrollmentKeys = existing.map { it.createdAt to it.embeddingCsv }.toMutableSet()
                    existing.forEach { face ->
                        ReferenceFaceDuplicates.parse(face.embeddingCsv)?.let {
                            duplicates.addIfDistinct(face.personName, it)
                        }
                    }

                    val facesToInsert = mutableListOf<ReferenceFaceEntity>()
                    for (i in 0 until facesArray.length()) {
                        val face = facesArray.getJSONObject(i)
                        val personName = face.getString("personName")
                        val csv = face.getString("embeddingCsv")
                        val originalUri = face.optString("originalPhotoUriString")
                        val createdAt = face.optLong("createdAt", 0L)
                        val sourceKey = originalUri to csv
                        val enrollmentKey = createdAt to csv
                        if ((originalUri.isNotBlank() && sourceKey in sourceEmbeddings) ||
                            (createdAt > 0 && enrollmentKey in enrollmentKeys)
                        ) continue

                        val embedding = ReferenceFaceDuplicates.parse(csv)
                        if (embedding != null && !duplicates.addIfDistinct(personName, embedding)) continue
                        val thumbnail = extractedThumbnails[face.optString("thumbnailFileName")] ?: ""
                        val restored = ReferenceFaceEntity(
                            personName = personName,
                            photoUriString = thumbnail,
                            folderUriString = face.optString("folderUriString", "enrolled"),
                            embeddingCsv = csv,
                            originalPhotoUriString = originalUri,
                            createdAt = createdAt.takeIf { it > 0 } ?: System.currentTimeMillis()
                        )
                        facesToInsert.add(restored)
                        if (thumbnail.isNotBlank()) usedThumbnailUris.add(thumbnail)
                        if (originalUri.isNotBlank()) sourceEmbeddings.add(sourceKey)
                        if (createdAt > 0) enrollmentKeys.add(enrollmentKey)
                        facesByPerson.putIfAbsent(personName, restored)
                    }
                    if (facesToInsert.isNotEmpty()) dao.insertReferenceFaces(facesToInsert)

                    val detectionKeys = dao.getAllDetectionRecords().map {
                        Triple(it.personName, it.timestamp, it.confidence)
                    }.toMutableSet()
                    val detectionsToInsert = mutableListOf<DetectionRecordEntity>()
                    for (i in 0 until detectionsArray.length()) {
                        val detection = detectionsArray.getJSONObject(i)
                        val personName = detection.getString("personName")
                        val timestamp = detection.getLong("timestamp")
                        val confidence = detection.getDouble("confidence").toFloat()
                        if (!detectionKeys.add(Triple(personName, timestamp, confidence))) continue
                        detectionsToInsert.add(
                            DetectionRecordEntity(
                                personName = personName,
                                photoUriString = facesByPerson[personName]?.photoUriString.orEmpty(),
                                confidence = confidence,
                                timestamp = timestamp
                            )
                        )
                    }
                    if (detectionsToInsert.isNotEmpty()) dao.insertDetectionRecords(detectionsToInsert)

                    RestoreResult(
                        success = true,
                        peopleCount = facesToInsert.map { it.personName }.distinct().size,
                        photosCount = facesToInsert.size,
                        detectionsCount = detectionsToInsert.size
                    )
                }
                committed = true
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Restore from backup failed", e)
            RestoreResult(
                success = false,
                errorMessage = e.message ?: "Failed to restore backup archive."
            )
        } finally {
            try { zipInput?.close() } catch (_: Exception) {}
            restoreDir?.listFiles()?.forEach { file ->
                if (!committed || Uri.fromFile(file).toString() !in usedThumbnailUris) file.delete()
            }
            restoreDir?.delete()
        }
    }
}
