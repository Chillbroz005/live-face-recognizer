package com.example.scanme

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * ForegroundService that runs folder indexing in the background.
 * Keeps indexing alive even when the user switches apps or locks the screen.
 * Sends a local broadcast when done so MainActivity can refresh its UI.
 */
class FolderIndexingService : Service() {

    data class IndexPreview(val folder: String, val faces: List<ReferenceFaceEntity>)

    companion object {
        private val livePreview = MutableStateFlow<IndexPreview?>(null)
        val indexPreview = livePreview.asStateFlow()

        const val ACTION_START    = "com.example.scanme.ACTION_INDEX_START"
        const val ACTION_PROGRESS = "com.example.scanme.ACTION_INDEX_PROGRESS"
        const val ACTION_DONE     = "com.example.scanme.ACTION_INDEX_DONE"
        const val ACTION_CANCEL   = "com.example.scanme.ACTION_INDEX_CANCEL"

        const val EXTRA_FAILED = "indexing_failed"
        const val EXTRA_FOLDER_URI     = "folder_uri"
        const val EXTRA_INDEXED_COUNT  = "indexed_count"
        const val EXTRA_PEOPLE_COUNT   = "people_count"
        const val EXTRA_CURRENT        = "current"
        const val EXTRA_TOTAL          = "total"
        const val EXTRA_FILENAME       = "filename"

        @Volatile var isRunning: Boolean = false
        @Volatile var lastProgressCurrent: Int = 0
        @Volatile var lastProgressTotal: Int = 0
        @Volatile var lastProgressFileName: String = ""

        private const val CHANNEL_ID   = "indexing_channel"
        private const val NOTIF_ID     = 9201

        fun startIndexing(context: Context, folderUri: Uri) {
            val intent = Intent(context, FolderIndexingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_FOLDER_URI, folderUri.toString())
            }
            context.startForegroundService(intent)
        }

        fun stopIndexing(context: Context) {
            context.stopService(Intent(context, FolderIndexingService::class.java))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var notificationManager: NotificationManager
    private var indexingJob: Job? = null
    private var pendingRequest: IndexRequest? = null
    private var latestStartId = 0

    private data class IndexRequest(val folderUri: Uri)

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val uriStr = intent.getStringExtra(EXTRA_FOLDER_URI) ?: run {
                    stopSelf(); return START_NOT_STICKY
                }
                latestStartId = startId
                val request = IndexRequest(Uri.parse(uriStr))
                if (indexingJob?.isActive == true) {
                    pendingRequest = request
                    return START_NOT_STICKY
                }
                val notif = buildNotification("Preparing to index...", 0, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIF_ID, notif)
                }
                runIndexing(request)
            }
            ACTION_CANCEL -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun runIndexing(initialRequest: IndexRequest) {
        isRunning = true
        indexingJob = serviceScope.launch {
            var request: IndexRequest? = initialRequest
            while (request != null) {
                val current = request
                lastProgressCurrent = 0
                lastProgressTotal = 0
                lastProgressFileName = ""
                livePreview.value = IndexPreview(current.folderUri.toString(), emptyList())
                val result = index(current)
                request = pendingRequest
                pendingRequest = null
                if (request == null) {
                    isRunning = false
                    livePreview.value = null
                    if (result.failed) showErrorNotification()
                    else showDoneNotification(result.people, result.count)
                    sendBroadcast(Intent(ACTION_DONE).apply {
                        putExtra(EXTRA_FOLDER_URI, current.folderUri.toString())
                        putExtra(EXTRA_INDEXED_COUNT, result.count)
                        putExtra(EXTRA_PEOPLE_COUNT, result.people)
                        putExtra(EXTRA_FAILED, result.failed)
                        setPackage(packageName)
                    })
                }
            }
            indexingJob = null
            stopSelfResult(latestStartId)
        }
    }

    private data class IndexResult(val count: Int, val people: Int, val failed: Boolean = false)

    private suspend fun index(request: IndexRequest): IndexResult {
        val folderUri = request.folderUri
        val indexer = try {
            withContext(Dispatchers.IO) { ReferenceFolderIndexer(applicationContext) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("IndexingService", "Couldn't open the indexer", e)
            return IndexResult(0, 0, failed = true)
        }
        return try {
            val count = indexer.indexFolder(folderUri) { progress ->
                lastProgressCurrent = progress.current
                lastProgressTotal = progress.total
                lastProgressFileName = progress.name
                livePreview.value = IndexPreview(folderUri.toString(), progress.previewFaces)

                updateNotification(
                    "Indexing ${progress.current}/${progress.total}",
                    progress.current,
                    progress.total
                )

                // Broadcast live progress to MainActivity for in-app real-time count
                val progIntent = Intent(ACTION_PROGRESS).apply {
                    putExtra(EXTRA_CURRENT, progress.current)
                    putExtra(EXTRA_TOTAL, progress.total)
                    putExtra(EXTRA_FILENAME, progress.name)
                    setPackage(packageName)
                }
                sendBroadcast(progIntent)
            }

            val db = FaceDatabase.getInstance(applicationContext)
            val faces = db.faceDao().getReferenceFacesForFolder(folderUri.toString())
            IndexResult(count, faces.map { it.personName }.distinct().size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("IndexingService", "Indexing failed", e)
            IndexResult(0, 0, failed = true)
        } finally {
            indexer.closeEnrollmentResources()
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Folder Indexing",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows progress while indexing reference photos"
            setSound(null, null)
            enableVibration(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String, progress: Int, max: Int) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("ScanMe — Indexing Photos")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setProgress(max, progress, max == 0)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    private fun updateNotification(text: String, progress: Int, max: Int) {
        notificationManager.notify(NOTIF_ID, buildNotification(text, progress, max))
    }

    private fun showDoneNotification(people: Int, photos: Int) {
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Indexing Complete")
            .setContentText("Found $people people across $photos photos")
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
        notificationManager.notify(NOTIF_ID + 1, notif)
    }

    private fun showErrorNotification() {
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Indexing Failed")
            .setContentText("An error occurred while indexing. Please try again.")
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIF_ID + 2, notif)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        serviceScope.cancel()
        livePreview.value = null
        isRunning = false
        super.onDestroy()
    }
}
