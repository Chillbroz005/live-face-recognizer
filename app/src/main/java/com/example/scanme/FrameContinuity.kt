package com.example.scanme

import java.nio.ByteBuffer

// Require almost the whole frame to be near black so normal low-light scenes still reach the matcher.
internal fun isNearBlackFrame(luma: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): Boolean {
    if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0) return false
    val grid = 12
    val start = luma.position()
    val maxBrightSamples = grid * grid / 20
    var brightSamples = 0
    for (row in 0 until grid) {
        val y = (2 * row + 1) * height / (2 * grid)
        for (column in 0 until grid) {
            val x = (2 * column + 1) * width / (2 * grid)
            val index = start + y * rowStride + x * pixelStride
            if (index >= luma.limit()) return false
            if ((luma.get(index).toInt() and 0xff) > 32 && ++brightSamples > maxBrightSamples) return false
        }
    }
    return true
}

internal inline fun bestContinuation(candidates: List<Int>, overlap: (Int) -> Float): Int? {
    var best: Int? = null
    var highest = 0f
    var second = 0f
    for (index in candidates) {
        val score = overlap(index)
        if (score > highest) {
            second = highest
            highest = score
            best = index
        } else if (score > second) {
            second = score
        }
    }
    return best?.takeIf { highest > 0.15f && highest - second >= 0.05f }
}
