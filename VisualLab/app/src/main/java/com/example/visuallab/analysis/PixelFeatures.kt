package com.example.visuallab.analysis

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.*

data class PaletteColor(val argb: Int, val share: Double)
data class PixelResult(
    val luminance: Double,
    val saturation: Double,
    val contrast: Double,
    val entropy: Double,
    val edgeDensity: Double?,
    val rgbHistogram: List<Double>,
    val luminanceHistogram: List<Double>,
    val palette: List<PaletteColor>
)

object PixelFeatures {
    private val linear = DoubleArray(256) { channel ->
        val value = channel / 255.0
        if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
    }

    // Linear sRGB Y, HSV saturation, population sigma and the G3 4x4x4 RGB bins.
    fun measure(bitmap: Bitmap): PixelResult {
        val width = bitmap.width
        val height = bitmap.height
        require(width in 1..128 && height in 1..128)
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val lum = DoubleArray(pixels.size)
        val bins = IntArray(64)
        val yBins = IntArray(32)
        val colors = Array(64) { IntArray(3) }
        var saturation = 0.0
        var edges = 0
        pixels.forEachIndexed { index, color ->
            if (Color.alpha(color) != 255) throw PhotoException(PhotoFailure.FORMAT)
            val r = Color.red(color)
            val g = Color.green(color)
            val b = Color.blue(color)
            val y = 0.2126 * linear[r] + 0.7152 * linear[g] + 0.0722 * linear[b]
            lum[index] = y
            val hi = maxOf(r, g, b)
            if (hi > 0) saturation += (hi - minOf(r, g, b)).toDouble() / hi
            val bin = (r / 64) * 16 + (g / 64) * 4 + b / 64
            bins[bin]++
            colors[bin][0] += r
            colors[bin][1] += g
            colors[bin][2] += b
            yBins[(y * yBins.size).toInt().coerceAtMost(yBins.lastIndex)]++
            if (index % width > 0 && abs(y - lum[index - 1]) >= 0.1) edges++
            if (index >= width && abs(y - lum[index - width]) >= 0.1) edges++
        }
        val average = lum.average()
        val sigma = sqrt(lum.sumOf { (it - average).pow(2) } / pixels.size)
        val shares = bins.map { it.toDouble() / pixels.size }
        val entropy = shares.sumOf { if (it == 0.0) 0.0 else -it * log2(it) }
        val neighbors = (width - 1) * height + (height - 1) * width
        val palette = bins.indices.filter { bins[it] > 0 }
            .sortedWith(compareByDescending<Int> { bins[it] }.thenBy { it }).take(5).map { bin ->
                val (r, g, b) = colors[bin].map { (it.toDouble() / bins[bin]).roundToInt() }
                PaletteColor(Color.rgb(r, g, b), shares[bin])
            }
        return PixelResult(average, saturation / pixels.size, sigma, entropy,
            if (neighbors == 0) null else edges.toDouble() / neighbors, shares,
            yBins.map { it.toDouble() / pixels.size }, palette)
    }
}
