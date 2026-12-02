package com.example.scanme

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.sqrt

class FaceEmbeddingHelper(context: Context) {

    private val interpreter: Interpreter

    companion object {
        private const val MODEL_NAME = "mobile_face_net.tflite"
        private const val INPUT_SIZE = 112
        private const val EMBEDDING_DIM = 192
    }

    init {
        val assetFd = context.assets.openFd(MODEL_NAME)
        val fileInputStream = FileInputStream(assetFd.fileDescriptor)
        val fileChannel = fileInputStream.channel
        val modelBuffer = fileChannel.map(
            FileChannel.MapMode.READ_ONLY,
            assetFd.startOffset,
            assetFd.declaredLength
        )
        val options = Interpreter.Options().apply {
            setNumThreads(4)
        }
        interpreter = Interpreter(modelBuffer, options)
    }

    private val inputBuffer = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3 * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
    private val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
    private val output = Array(1) { FloatArray(EMBEDDING_DIM) }

    @Synchronized
    fun extractEmbedding(faceBitmap: Bitmap): FloatArray {
        val scaled = if (faceBitmap.width == INPUT_SIZE && faceBitmap.height == INPUT_SIZE) {
            faceBitmap
        } else {
            Bitmap.createScaledBitmap(faceBitmap, INPUT_SIZE, INPUT_SIZE, true)
        }
        inputBuffer.clear()
        scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        if (scaled != faceBitmap) {
            scaled.recycle()
        }

        for (pixel in pixels) {
            val r = ((pixel shr 16) and 0xFF) - 127.5f
            val g = ((pixel shr 8) and 0xFF) - 127.5f
            val b = (pixel and 0xFF) - 127.5f

            inputBuffer.putFloat(r / 128.0f)
            inputBuffer.putFloat(g / 128.0f)
            inputBuffer.putFloat(b / 128.0f)
        }

        inputBuffer.rewind()
        interpreter.run(inputBuffer, output)
        return normalize(output[0])
    }

    private fun normalize(vector: FloatArray): FloatArray {
        var sumSquares = 0f
        for (v in vector) {
            sumSquares += v * v
        }
        val norm = sqrt(sumSquares.toDouble()).toFloat()
        if (norm == 0f) return vector.copyOf()
        val normalized = FloatArray(vector.size)
        for (i in vector.indices) {
            normalized[i] = vector[i] / norm
        }
        return normalized
    }

    fun calculateCosineSimilarity(vec1: FloatArray, vec2: FloatArray): Float {
        var dot = 0f
        for (i in vec1.indices) {
            dot += vec1[i] * vec2[i]
        }
        return dot
    }

    @Synchronized
    fun close() {
        interpreter.close()
    }
}
