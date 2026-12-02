package com.example.scanme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.exifinterface.media.ExifInterface
import androidx.room.withTransaction
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.sqrt

data class IndexProgress(
    val current: Int,
    val total: Int,
    val name: String,
    val previewFaces: List<ReferenceFaceEntity>
)

data class DetectedFaceCrop(
    val thumbnailBitmap: Bitmap,
    val alignedEmbeddingBitmap: Bitmap
) {
    fun recycle() {
        try { thumbnailBitmap.recycle() } catch (_: Throwable) {}
        if (alignedEmbeddingBitmap != thumbnailBitmap) {
            try { alignedEmbeddingBitmap.recycle() } catch (_: Throwable) {}
        }
    }
}

private data class RawDetectedFace(
    val documentFile: DocumentFile,
    val originalUri: String,
    val faceThumbnailUri: String,
    val embedding: FloatArray,
    val embeddingCsv: String,
    val meaningfulName: String?
)

class ReferenceFolderIndexer(private val context: Context) {

    // Accurate detector capable of detecting multiple small and large faces in single photos
    private val detector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setMinFaceSize(0.04f)
            .build()
    )

    private val embeddingHelper = FaceEmbeddingHelper(context)
    private val db = FaceDatabase.getInstance(context)

    companion object {
        // High-precision match threshold (raised to 0.72 to separate similar people in same lighting)
        private const val GRAPH_LINK_THRESHOLD = 0.72f
        // Centroid similarity threshold to merge split clusters of the same subject
        private const val CENTROID_MERGE_THRESHOLD = 0.72f
        // Minimum cross-cluster average similarity required to merge two clusters
        private const val CLUSTER_AVERAGE_SIM_MIN = 0.70f
        // Outlier guard: absolute minimum pairwise similarity between any cross-cluster pair
        private const val CLUSTER_MIN_PAIR_SIM = 0.56f
        // Minimum Laplacian variance threshold: faces below this are blurry / out-of-focus
        private const val MIN_LAPLACIAN_BLUR_SCORE = 60.0

        /**
         * Computes the variance of the 2D Laplacian operator over the grayscale face bitmap.
         * High variance (> 100) indicates sharp, clear edges and facial features.
         * Low variance (< 60) indicates motion blur, out-of-focus capture, or extreme low clarity.
         */
        fun computeLaplacianVariance(bitmap: Bitmap): Double {
            val width = bitmap.width
            val height = bitmap.height
            if (width < 3 || height < 3) return 0.0

            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

            val gray = IntArray(width * height)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                gray[i] = (299 * r + 587 * g + 114 * b) / 1000
            }

            var sum = 0.0
            var sumSq = 0.0
            var count = 0

            for (y in 1 until height - 1) {
                val row = y * width
                val rowPrev = (y - 1) * width
                val rowNext = (y + 1) * width
                for (x in 1 until width - 1) {
                    val lap = gray[rowPrev + x] + gray[rowNext + x] +
                              gray[row + (x - 1)] + gray[row + (x + 1)] -
                              4 * gray[row + x]
                    sum += lap
                    sumSq += lap.toDouble() * lap.toDouble()
                    count++
                }
            }

            if (count == 0) return 0.0
            val mean = sum / count
            return (sumSq / count) - (mean * mean)
        }

        /**
         * Crops an undistorted, square upright face centered on the bounding box with 30% margin.
         * Zero artificial roll rotation is applied so the face is always perfectly natural and upright.
         */
        fun cropSquareFace(source: Bitmap, box: Rect, rollAngle: Float = 0f): Bitmap? {
            val centerX = box.centerX()
            val centerY = box.centerY()
            val faceDim = maxOf(box.width(), box.height())
            val cropSize = (faceDim * 1.30f).toInt()
            if (cropSize < 24) return null

            val half = cropSize / 2
            val srcLeft = centerX - half
            val srcTop = centerY - half

            val clampLeft = maxOf(0, srcLeft)
            val clampTop = maxOf(0, srcTop)
            val clampRight = minOf(source.width, srcLeft + cropSize)
            val clampBottom = minOf(source.height, srcTop + cropSize)

            val validW = clampRight - clampLeft
            val validH = clampBottom - clampTop
            if (validW <= 20 || validH <= 20) return null

            // Direct fast crop if fully within image bounds
            if (clampLeft == srcLeft && clampTop == srcTop && clampRight == srcLeft + cropSize && clampBottom == srcTop + cropSize) {
                return try {
                    Bitmap.createBitmap(source, clampLeft, clampTop, cropSize, cropSize)
                } catch (e: Throwable) {
                    android.util.Log.e("ScanMe", "cropSquareFace direct createBitmap failed", e)
                    null
                }
            }

            // Edge face: maintain strict 1:1 square aspect ratio by drawing onto square canvas
            return try {
                val squareBmp = Bitmap.createBitmap(cropSize, cropSize, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(squareBmp)
                val srcRect = Rect(clampLeft, clampTop, clampRight, clampBottom)
                val dstLeft = clampLeft - srcLeft
                val dstTop = clampTop - srcTop
                val dstRect = Rect(dstLeft, dstTop, dstLeft + validW, dstTop + validH)
                canvas.drawBitmap(source, srcRect, dstRect, null)
                squareBmp
            } catch (e: Throwable) {
                android.util.Log.e("ScanMe", "cropSquareFace edge canvas createBitmap failed", e)
                null
            }
        }

        /**
         * Aligns face using left and right eye landmarks to the canonical MobileFaceNet 112x112 coordinates.
         * Enforces strict left-to-right eye ordering so dx is always positive and angle is within (-90, 90),
         * preventing any 180-degree upside down inversion.
         */
        fun alignFaceCanonical(source: Bitmap, face: Face): Bitmap? {
            val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
            val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position

            if (leftEye != null && rightEye != null) {
                // Ensure eyeLeft is on viewer's left (smaller X) and eyeRight is on viewer's right (larger X)
                val eyeLeft = if (leftEye.x <= rightEye.x) leftEye else rightEye
                val eyeRight = if (leftEye.x <= rightEye.x) rightEye else leftEye

                val dx = eyeRight.x - eyeLeft.x
                val dy = eyeRight.y - eyeLeft.y
                val dist = kotlin.math.sqrt(dx * dx + dy * dy)
                if (dist > 10f) {
                    val angle = kotlin.math.atan2(dy.toDouble(), dx.toDouble()).toFloat() * 180f / Math.PI.toFloat()
                    val scale = 35.2377f / dist
                    val srcCenterX = (eyeLeft.x + eyeRight.x) / 2f
                    val srcCenterY = (eyeLeft.y + eyeRight.y) / 2f

                    val matrix = Matrix().apply {
                        postTranslate(-srcCenterX, -srcCenterY)
                        postRotate(-angle)
                        postScale(scale, scale)
                        postTranslate(55.9132f, 51.59885f)
                    }

                    return try {
                        val aligned = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(aligned)
                        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                        canvas.drawBitmap(source, matrix, paint)
                        aligned
                    } catch (_: Throwable) {
                        null
                    }
                }
            }

            // Fallback to square face crop scaled to 112x112
            val squareCrop = cropSquareFace(source, face.boundingBox, 0f) ?: return null
            return try {
                Bitmap.createScaledBitmap(squareCrop, 112, 112, true).also {
                    if (it != squareCrop) squareCrop.recycle()
                }
            } catch (_: Throwable) {
                squareCrop
            }
        }
    }

    suspend fun indexFolder(
        folderUri: Uri,
        onProgress: (IndexProgress) -> Unit = {}
    ): Int = withContext(Dispatchers.IO) {
        val folderManager = FolderManager(context)
        val imageFiles = folderManager.listImagesInFolder(folderUri)
        val total = imageFiles.size

        val folderUriString = folderUri.toString()
        val rawFaces = mutableListOf<RawDetectedFace>()
        val previewFaces = mutableListOf<ReferenceFaceEntity>()
        val previewRepresentatives = mutableMapOf<String, FloatArray>()
        val previewDuplicates = ReferenceFaceDuplicates()
        var nextPreviewPerson = 1
        var previewSnapshot = emptyList<ReferenceFaceEntity>()

        // 1. Process all photos: extract all genuine upright faces, save thumbnail, extract embedding
        for ((index, file) in imageFiles.withIndex()) {
            val fileName = file.name ?: "Photo"
            val meaningfulName = extractMeaningfulName(fileName)

            val faceCrops = extractFaceCropsFromUri(file.uri)
            for (crop in faceCrops) {
                try {
                    val embedding = embeddingHelper.extractEmbedding(crop.alignedEmbeddingBitmap)
                    val csv = embedding.joinToString(",")
                    val thumbUri = saveCroppedFaceThumbnail(crop.thumbnailBitmap)

                    rawFaces.add(
                        RawDetectedFace(
                            documentFile = file,
                            originalUri = file.uri.toString(),
                            faceThumbnailUri = thumbUri,
                            embedding = embedding,
                            embeddingCsv = csv,
                            meaningfulName = meaningfulName
                        )
                    )
                    var name: String? = null
                    var best = GRAPH_LINK_THRESHOLD
                    for ((candidate, reference) in previewRepresentatives) {
                        val similarity = embeddingHelper.calculateCosineSimilarity(embedding, reference)
                        if (similarity >= best) {
                            best = similarity
                            name = candidate
                        }
                    }
                    val previewName = name ?: meaningfulName ?: "Person ${nextPreviewPerson++}"
                    previewRepresentatives.putIfAbsent(previewName, embedding)
                    if (previewDuplicates.addIfDistinct(previewName, embedding)) {
                        previewFaces.add(
                            ReferenceFaceEntity(
                                id = rawFaces.size.toLong(),
                                personName = previewName,
                                photoUriString = thumbUri,
                                folderUriString = folderUriString,
                                embeddingCsv = "",
                                originalPhotoUriString = file.uri.toString()
                            )
                        )
                    }
                } catch (_: Exception) {
                } finally {
                    crop.recycle()
                }
            }
            if (previewSnapshot.size != previewFaces.size) previewSnapshot = previewFaces.toList()
            val progress = IndexProgress(index + 1, total, fileName, previewSnapshot)
            withContext(Dispatchers.Main) { onProgress(progress) }
        }

        val numFaces = rawFaces.size
        if (numFaces == 0) {
            db.faceDao().deleteReferenceFacesForFolder(folderUriString)
            return@withContext 0
        }

        // 2. Connected-Graph Clustering (Union-Find) with average-linkage guard
        val parent = IntArray(numFaces) { it }
        val rank = IntArray(numFaces) { 0 }
        fun find(i: Int): Int {
            var root = i
            while (root != parent[root]) root = parent[root]
            var curr = i
            while (curr != root) { val next = parent[curr]; parent[curr] = root; curr = next }
            return root
        }
        fun union(i: Int, j: Int) {
            val rootI = find(i); val rootJ = find(j)
            if (rootI == rootJ) return
            if (rank[rootI] < rank[rootJ]) parent[rootI] = rootJ
            else if (rank[rootI] > rank[rootJ]) parent[rootJ] = rootI
            else { parent[rootJ] = rootI; rank[rootI]++ }
        }

        // Build pairwise similarity matrix once (avoid recomputing)
        val simMatrix = Array(numFaces) { i ->
            FloatArray(numFaces) { j ->
                if (i == j) 1f
                else if (j < i) 0f  // fill lower triangle later
                else embeddingHelper.calculateCosineSimilarity(rawFaces[i].embedding, rawFaces[j].embedding)
            }
        }
        // Mirror upper triangle to lower
        for (i in 0 until numFaces) {
            for (j in 0 until i) {
                simMatrix[i][j] = simMatrix[j][i]
            }
        }

        // Helper: compute pure cross-cluster average similarity between members of A and B
        fun crossClusterSim(membersA: List<Int>, membersB: List<Int>): Float {
            if (membersA.isEmpty() || membersB.isEmpty()) return 0f
            var sum = 0f
            var count = 0
            for (a in membersA) {
                for (b in membersB) {
                    sum += simMatrix[a][b]
                    count++
                }
            }
            return if (count == 0) 0f else sum / count
        }

        // Helper: compute absolute minimum pairwise similarity between members of A and B (outlier guard)
        fun minCrossClusterSim(membersA: List<Int>, membersB: List<Int>): Float {
            if (membersA.isEmpty() || membersB.isEmpty()) return 0f
            var minVal = 1f
            for (a in membersA) {
                for (b in membersB) {
                    val s = simMatrix[a][b]
                    if (s < minVal) minVal = s
                }
            }
            return minVal
        }

        // Gather all candidate pairs with high confidence, sorted in descending order of similarity
        data class FacePair(val i: Int, val j: Int, val sim: Float)
        val candidatePairs = mutableListOf<FacePair>()
        for (i in 0 until numFaces) {
            for (j in i + 1 until numFaces) {
                val s = simMatrix[i][j]
                if (s >= GRAPH_LINK_THRESHOLD) {
                    candidatePairs.add(FacePair(i, j, s))
                }
            }
        }
        candidatePairs.sortByDescending { it.sim }

        // Pass 1: Agglomerative Hierarchical Clustering from highest similarity down to threshold
        val clusterMembersById = mutableMapOf<Int, MutableList<Int>>()
        for (i in 0 until numFaces) clusterMembersById[i] = mutableListOf(i)

        for (pair in candidatePairs) {
            val rootI = find(pair.i)
            val rootJ = find(pair.j)
            if (rootI != rootJ) {
                val membersI = clusterMembersById[rootI] ?: mutableListOf(pair.i)
                val membersJ = clusterMembersById[rootJ] ?: mutableListOf(pair.j)

                val avgSim = crossClusterSim(membersI, membersJ)
                val minSim = minCrossClusterSim(membersI, membersJ)

                // Only merge if cross-cluster average is high AND minimum similarity is not an outlier
                if (avgSim >= CLUSTER_AVERAGE_SIM_MIN && minSim >= CLUSTER_MIN_PAIR_SIM) {
                    union(rootI, rootJ)
                    val newRoot = find(rootI)
                    val merged = (clusterMembersById[rootI] ?: mutableListOf()).toMutableList()
                    merged.addAll(clusterMembersById[rootJ] ?: mutableListOf())
                    clusterMembersById.remove(rootI)
                    clusterMembersById.remove(rootJ)
                    clusterMembersById[newRoot] = merged
                }
            }
        }

        // Pass 2: Centroid Refinement — merge any split clusters of the same subject
        val initialClusterMap = mutableMapOf<Int, MutableList<Int>>()
        for (i in 0 until numFaces) initialClusterMap.getOrPut(find(i)) { mutableListOf() }.add(i)

        val clusterRoots = initialClusterMap.keys.toList()
        val centroids = mutableMapOf<Int, FloatArray>()
        for (root in clusterRoots) {
            val members = initialClusterMap[root] ?: continue
            val sum = FloatArray(192)
            for (idx in members) { val emb = rawFaces[idx].embedding; for (d in 0 until 192) sum[d] += emb[d] }
            var normSq = 0f; for (v in sum) normSq += v * v
            val norm = sqrt(normSq.toDouble()).toFloat()
            if (norm > 0f) for (d in 0 until 192) sum[d] /= norm
            centroids[root] = sum
        }

        for (a in 0 until clusterRoots.size) {
            for (b in a + 1 until clusterRoots.size) {
                val rootA = clusterRoots[a]; val rootB = clusterRoots[b]
                if (find(rootA) != find(rootB)) {
                    val cA = centroids[rootA]; val cB = centroids[rootB]
                    if (cA != null && cB != null) {
                        val sim = embeddingHelper.calculateCosineSimilarity(cA, cB)
                        if (sim >= CENTROID_MERGE_THRESHOLD) {
                            val membersA = clusterMembersById[find(rootA)] ?: continue
                            val membersB = clusterMembersById[find(rootB)] ?: continue
                            val avgSim = crossClusterSim(membersA, membersB)
                            val minSim = minCrossClusterSim(membersA, membersB)
                            if (avgSim >= CLUSTER_AVERAGE_SIM_MIN && minSim >= CLUSTER_MIN_PAIR_SIM) {
                                union(rootA, rootB)
                                val newRoot = find(rootA)
                                val merged = (clusterMembersById[find(rootA)] ?: mutableListOf()).toMutableList()
                                merged.addAll(clusterMembersById[find(rootB)] ?: mutableListOf())
                                clusterMembersById[newRoot] = merged
                            }
                        }
                    }
                }
            }
        }

        // 3. Final Grouping & Naming
        val finalGroups = mutableMapOf<Int, MutableList<RawDetectedFace>>()
        for (i in 0 until numFaces) {
            val root = find(i)
            finalGroups.getOrPut(root) { mutableListOf() }.add(rawFaces[i])
        }

        // Sort clusters by count descending (largest person groups first)
        val sortedClusters = finalGroups.values.sortedByDescending { it.size }
        var personNumber = 1
        val finalized = mutableListOf<ReferenceFaceEntity>()
        val unusedThumbnails = mutableListOf<String>()
        val duplicates = ReferenceFaceDuplicates()

        for (cluster in sortedClusters) {
            val namedMember = cluster.firstOrNull { it.meaningfulName != null }
            val personName = namedMember?.meaningfulName ?: "Person ${personNumber++}"

            for (item in cluster) {
                if (!duplicates.addIfDistinct(personName, item.embedding)) {
                    unusedThumbnails.add(item.faceThumbnailUri)
                    continue
                }
                val entity = ReferenceFaceEntity(
                    personName = personName,
                    photoUriString = item.faceThumbnailUri,
                    folderUriString = folderUriString,
                    embeddingCsv = item.embeddingCsv,
                    originalPhotoUriString = item.originalUri
                )
                finalized.add(entity)
            }
        }

        db.withTransaction {
            val dao = db.faceDao()
            dao.deleteReferenceFacesForFolder(folderUriString)
            if (finalized.isNotEmpty()) dao.insertReferenceFaces(finalized)
        }
        for (thumbnail in unusedThumbnails) {
            Uri.parse(thumbnail).path?.let { File(it).delete() }
        }
        finalized.size
    }

    suspend fun enrollSingleFaceCrop(
        personName: String,
        faceCrop: DetectedFaceCrop,
        folderUri: String = "enrolled",
        originalUri: String = ""
    ): ReferenceFaceEntity = withContext(Dispatchers.IO) {
        val entity = prepareFaceEnrollment(personName, faceCrop, folderUri, originalUri)
        db.faceDao().insertReferenceFace(entity)
        entity
    }

    fun prepareFaceEnrollment(
        personName: String,
        faceCrop: DetectedFaceCrop,
        folderUri: String = "enrolled",
        originalUri: String = "",
        thumbnailDirectory: String = "face_thumbnails"
    ): ReferenceFaceEntity {
        val embedding = embeddingHelper.extractEmbedding(faceCrop.alignedEmbeddingBitmap)
        return ReferenceFaceEntity(
            personName = personName,
            photoUriString = saveCroppedFaceThumbnail(faceCrop.thumbnailBitmap, thumbnailDirectory),
            folderUriString = folderUri,
            embeddingCsv = embedding.joinToString(","),
            originalPhotoUriString = originalUri
        )
    }

    fun closeEnrollmentResources() {
        detector.close()
        embeddingHelper.close()
    }

    suspend fun enrollSingleFace(
        personName: String,
        faceBitmap: Bitmap,
        folderUri: String = "enrolled",
        originalUri: String = ""
    ): ReferenceFaceEntity = withContext(Dispatchers.IO) {
        val thumbUri = saveCroppedFaceThumbnail(faceBitmap)
        val embedding = embeddingHelper.extractEmbedding(faceBitmap)
        val csv = embedding.joinToString(",")

        val entity = ReferenceFaceEntity(
            personName = personName,
            photoUriString = thumbUri,
            folderUriString = folderUri,
            embeddingCsv = csv,
            originalPhotoUriString = originalUri
        )
        db.faceDao().insertReferenceFace(entity)
        entity
    }

    private fun saveCroppedFaceThumbnail(faceBitmap: Bitmap, directory: String = "face_thumbnails"): String {
        val cropsDir = File(context.filesDir, directory)
        if (!cropsDir.exists()) {
            cropsDir.mkdirs()
        }
        val file = File(cropsDir, "face_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.jpg")
        FileOutputStream(file).use { out ->
            faceBitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        return Uri.fromFile(file).toString()
    }

    private fun extractMeaningfulName(fileName: String): String? {
        val dotIndex = fileName.lastIndexOf('.')
        val raw = if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
        val upper = raw.uppercase()

        // Reject known camera/system filename patterns
        if (upper.startsWith("IMG_") || upper.startsWith("IMG") ||
            upper.startsWith("PXL_") || upper.startsWith("PXL") ||
            upper.startsWith("DSC_") || upper.startsWith("DSC") ||
            upper.startsWith("DCIM") || upper.startsWith("PHOTO") ||
            upper.startsWith("PIC") || upper.startsWith("SCREENSHOT") ||
            upper.startsWith("VID") || upper.startsWith("MOV") ||
            upper.startsWith("MVIMG") ||
            upper.matches(Regex("^[\\d_\\-\\s]+$"))
        ) {
            return null
        }

        val cleaned = raw.replace(Regex("[_\\-\\d]+$"), "").trim()
            .replace('_', ' ')
            .replaceFirstChar { it.uppercase() }

        if (cleaned.length < 2 || cleaned.matches(Regex("^[\\d_\\-\\s]+$"))) return null

        // Reject base64-like / random token strings:
        // 1. Contains more than 2 digits mixed in (not a name)
        val digitCount = cleaned.count { it.isDigit() }
        if (digitCount > 2) return null

        // 2. Must have at least 2 vowels (real words/names have vowels)
        val vowelCount = cleaned.count { it.lowercaseChar() in "aeiou" }
        if (vowelCount < 2) return null

        // 3. Reject strings that look like base64 — defined as:
        //    more than 10 chars with no space AND ratio of uppercase > 40%
        val noSpaces = cleaned.replace(" ", "")
        if (noSpaces.length > 10) {
            val upperRatio = noSpaces.count { it.isUpperCase() }.toFloat() / noSpaces.length
            if (upperRatio > 0.4f) return null
        }

        // 4. Reject if it contains any special base64 chars (+, /, =)
        if (cleaned.any { it == '+' || it == '/' || it == '=' }) return null

        return cleaned
    }

    fun extractFaceCropsFromUri(uri: Uri): List<DetectedFaceCrop> {
        val original = decodeOrientedBitmapFromUri(uri, 1600, 1600) ?: return emptyList()
        return try {
            extractFaceCrops(original)
        } finally {
            original.recycle()
        }
    }

    fun extractFaceCrops(original: Bitmap, requireSingleFace: Boolean = false): List<DetectedFaceCrop> {
        return try {
            val inputImage = InputImage.fromBitmap(original, 0)
            val task = detector.process(inputImage)
            val faces = Tasks.await(task)
            if (faces.isEmpty() || (requireSingleFace && faces.size != 1)) return emptyList()

            // Capture all clear faces in single/group photo with width and height >= 48 pixels,
            // and filter out extreme pose angles (> 40 deg yaw) that produce bad embeddings
            val validFaces = faces.filter { face ->
                val box = face.boundingBox
                val minSize = box.width() >= 48 && box.height() >= 48
                val yaw = kotlin.math.abs(face.headEulerAngleY)
                val pitch = kotlin.math.abs(face.headEulerAngleX)
                // Skip profiles and very tilted-down/up heads
                minSize && yaw <= 42f && pitch <= 38f
            }

            val resultList = mutableListOf<DetectedFaceCrop>()
            for (face in validFaces) {
                val thumb = cropSquareFace(original, face.boundingBox, 0f) ?: continue

                // Laplacian Blur Detection (LBD): skip low-clarity / blurry faces to prevent noisy embeddings
                val blurScore = computeLaplacianVariance(thumb)
                if (blurScore < MIN_LAPLACIAN_BLUR_SCORE) {
                    thumb.recycle()
                    continue
                }

                val aligned = alignFaceCanonical(original, face) ?: Bitmap.createScaledBitmap(thumb, 112, 112, true)
                resultList.add(DetectedFaceCrop(thumb, aligned))
            }
            resultList
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun extractFacesFromUri(uri: Uri): List<Bitmap> {
        return extractFaceCropsFromUri(uri).map { it.thumbnailBitmap }
    }

    fun extractFaceFromUri(uri: Uri): Bitmap? {
        return extractFacesFromUri(uri).firstOrNull()
    }

    private fun decodeOrientedBitmapFromUri(uri: Uri, reqWidth: Int, reqHeight: Int): Bitmap? {
        val resolver = context.contentResolver
        val decoded = try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }

            var inSampleSize = 1
            if (options.outHeight > reqHeight || options.outWidth > reqWidth) {
                val halfH = options.outHeight / 2
                val halfW = options.outWidth / 2
                while ((halfH / inSampleSize) >= reqHeight && (halfW / inSampleSize) >= reqWidth) {
                    inSampleSize *= 2
                }
            }

            options.inJustDecodeBounds = false
            options.inSampleSize = inSampleSize
            options.inPreferredConfig = Bitmap.Config.ARGB_8888

            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }
        } catch (_: Exception) {
            null
        } ?: return null

        return try {
            val orientation = resolver.openInputStream(uri)?.use { exifStream ->
                val exif = ExifInterface(exifStream)
                exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL

            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                else -> {}
            }

            if (!matrix.isIdentity) {
                val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                decoded.recycle()
                rotated
            } else {
                decoded
            }
        } catch (_: Exception) {
            decoded
        }
    }
}
