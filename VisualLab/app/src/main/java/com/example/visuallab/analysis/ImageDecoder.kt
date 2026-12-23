package com.example.visuallab.analysis

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.IOException
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

enum class PhotoFailure { ACCESS, FORMAT, SIZE, ANALYSIS }
class PhotoException(val failure: PhotoFailure) : IOException(failure.name)

data class DecodedPhoto(val analysis: Bitmap, val preview: Bitmap, val faceInput: Bitmap?)

object ImageDecoder {
    fun decode(includeFace: Boolean = false, open: () -> InputStream): DecodedPhoto {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width < 1 || height < 1) throw PhotoException(PhotoFailure.FORMAT)
        if (width.toLong() * height > 250_000_000L) throw PhotoException(PhotoFailure.SIZE)
        if (bounds.outColorSpace?.isSrgb == false ||
            bounds.outMimeType !in setOf("image/png", "image/jpeg", "image/webp", "image/heif", "image/heic")) {
            throw PhotoException(PhotoFailure.FORMAT)
        }
        var sample = 1
        // Keep a single decoded bitmap under roughly 15.3 MiB, before preview copies.
        while (((width + sample - 1L) / sample) * ((height + sample - 1L) / sample) > 4_000_000 ||
            max(width, height) / sample > 4096) sample *= 2
        val orientation = open().use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val decoded = open().use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw PhotoException(PhotoFailure.FORMAT)
        try {
            return DecodedPhoto(normalize(decoded, 128, orientation), normalize(decoded, 480, orientation),
                if (includeFace) normalize(decoded, 960, orientation) else null)
        } finally {
            decoded.recycle()
        }
    }

    private fun normalize(source: Bitmap, limit: Int, orientation: Int): Bitmap {
        val scaled = scale(source, limit)
        val oriented = orient(scaled, orientation)
        return try {
            if (oriented === source) source.copy(Bitmap.Config.ARGB_8888, false) else oriented
        } finally {
            if (scaled !== source && scaled !== oriented) scaled.recycle()
        }
    }

    private fun scale(source: Bitmap, limit: Int): Bitmap {
        val factor = minOf(1.0, limit.toDouble() / max(source.width, source.height))
        return Bitmap.createScaledBitmap(source, (source.width * factor).roundToInt().coerceAtLeast(1),
            (source.height * factor).roundToInt().coerceAtLeast(1), true)
    }

    // Apply the EXIF transform once. Scaling uses uniform aspect ratio and the G3 bilinear filter.
    internal fun orient(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            2 -> matrix.setScale(-1f, 1f)
            3 -> matrix.setRotate(180f)
            4 -> matrix.setScale(1f, -1f)
            5 -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            6 -> matrix.setRotate(90f)
            7 -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            8 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)
    }
}
