package com.example.visuallab.analysis

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.*

data class PhotoFingerprint(val sha256: String, val rgbHistogram: List<Double>, val dHash: Long)
data class PhotoSimilarity(val sameFile: Boolean, val colorIntersection: Double, val hammingDistance: Int)

object Similarity {
    fun compare(left: PhotoFingerprint, right: PhotoFingerprint) = PhotoSimilarity(
        sameFile = left.sha256 == right.sha256,
        colorIntersection = left.rgbHistogram.zip(right.rgbHistogram) { a, b -> minOf(a, b) }
            .sum().coerceIn(0.0, 1.0),
        hammingDistance = java.lang.Long.bitCount(left.dHash xor right.dHash)
    )

    /** Python PoC rule on the G3 Android-normalized pixels: L, bilinear 9×8, strict >. */
    fun dHash(bitmap: Bitmap): Long {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val gray = pixels.map {
            (0.299 * Color.red(it) + 0.587 * Color.green(it) + 0.114 * Color.blue(it)).roundToInt()
        }
        val horizontal = IntArray(9 * height) { i ->
            sample(width, 9, i % 9) { x -> gray[(i / 9) * width + x] }
        }
        val small = IntArray(9 * 8) { i -> sample(height, 8, i / 9) { y -> horizontal[y * 9 + i % 9] } }
        var bits = 0L
        for (y in 0 until 8) for (x in 0 until 8) {
            val index = y * 9 + x
            if (small[index] > small[index + 1]) bits = bits or (1L shl (y * 8 + x))
        }
        return bits
    }

    private inline fun sample(source: Int, target: Int, index: Int, at: (Int) -> Int): Int {
        val scale = source.toDouble() / target
        val radius = maxOf(1.0, scale)
        val center = (index + .5) * scale - .5
        val start = floor(center - radius).toInt().coerceAtLeast(0)
        val end = ceil(center + radius).toInt().coerceAtMost(source - 1)
        var total = 0.0
        var weight = 0.0
        for (i in start..end) {
            val w = (1.0 - abs(i - center) / radius).coerceAtLeast(0.0)
            total += w * at(i)
            weight += w
        }
        return (total / weight).roundToInt()
    }
}
