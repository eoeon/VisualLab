package com.example.visuallab.analysis

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun exactLikes(text: String): Long? {
    val value = text.trim()
    if (!Regex("(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)").matches(value)) return null
    return value.replace(",", "").toLongOrNull()
}

internal data class SlideCandidate(val text: String, val likes: Long?, val thumbnail: Bitmap,
                                   val suggestedSlot: Int?)
internal data class CaptureText(val text: String, val box: Rect)

internal class SlideCapture(val bitmap: Bitmap, private val lines: List<CaptureText>) {
    // Instagram places the figures in a horizontal band over equal-width photos.
    fun candidates(references: Map<Int, Bitmap>, selectedY: Float? = null): List<SlideCandidate> {
        val width = bitmap.width
        val card = width * .23f
        val heading = lines.firstOrNull { line ->
            val text = line.text.lowercase()
            (text.contains("좋아요") && text.contains("슬라이드")) ||
                ("like" in text && "slide" in text) ||
                ("화면에 표시된" in text && "기준" in text) ||
                ("displayed" in text && ("photo" in text || "video" in text))
        }
        val numeric = lines.filter {
            (exactLikes(it.text) != null || Regex("[0-9][0-9,.]*\\s*[kKmM만천]").matches(it.text.trim())) &&
                it.box.height() < card * .36 && it.box.width() < card * .65 &&
                if (selectedY != null) abs(it.box.exactCenterY() - selectedY * bitmap.height) < card * .24
                else heading != null && it.box.centerY() - heading.box.bottom in
                    (card * .58).toInt()..(card * 2.03).toInt()
        }
        val row = numeric.map { seed ->
            numeric.filter { abs(seed.box.centerY() - it.box.centerY()) < card * .11 }
                .sortedBy { it.box.centerX() }
                .fold(mutableListOf<CaptureText>()) { list, word ->
                    if (list.isEmpty() || word.box.centerX() - list.last().box.centerX() > card * .27) list.add(word)
                    list
                }
        }.maxByOrNull { it.size }.orEmpty()
        if (selectedY == null && row.size < 2) return emptyList()
        return row.map { word ->
            val x = (word.box.exactCenterX() - card * .46).roundToInt().coerceAtLeast(0)
            val right = (word.box.exactCenterX() + card * .46).roundToInt().coerceAtMost(width)
            val bottom = (word.box.top - card * .055).roundToInt().coerceIn(1, bitmap.height)
            val top = (bottom - card * .96).roundToInt().coerceIn(0, bottom - 1)
            val thumb = Bitmap.createBitmap(bitmap, x, top, right - x, bottom - top)
            SlideCandidate(word.text, exactLikes(word.text), thumb, matchThumbnail(thumb, references))
        }
    }
}

internal suspend fun readSlideCapture(resolver: ContentResolver, uri: Uri, latin: Boolean): SlideCapture {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val bitmap = withContext(Dispatchers.IO) { decodeCapture { resolver.openInputStream(uri)!! } }
    return recognizeCapture(bitmap, latin)
}

private suspend fun <T> Task<T>.result(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener {
        if (!continuation.isActive) return@addOnCompleteListener
        if (it.isSuccessful) continuation.resume(it.result)
        else continuation.resumeWithException(it.exception ?: IllegalStateException("OCR unavailable"))
    }
}

internal fun decodeCapture(open: () -> java.io.InputStream): Bitmap {
    val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { android.graphics.BitmapFactory.decodeStream(it, null, options) }
    require(options.outWidth > 0 && options.outHeight > 0 &&
        options.outWidth.toLong() * options.outHeight <= 50_000_000)
    options.inJustDecodeBounds = false
    options.inSampleSize = if (maxOf(options.outWidth, options.outHeight) > 3000) 2 else 1
    val bitmap = open().use { android.graphics.BitmapFactory.decodeStream(it, null, options) }
        ?: throw IllegalArgumentException("Unreadable image")
    val orientation = open().use {
        androidx.exifinterface.media.ExifInterface(it).getAttributeInt(
            androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, 1)
    }
    val oriented = ImageDecoder.orient(bitmap, orientation)
    if (oriented !== bitmap) bitmap.recycle()
    return oriented
}

internal suspend fun recognizeCapture(bitmap: Bitmap, latin: Boolean): SlideCapture {
    val client = if (latin) TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        else TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    try {
        val recognized = client.process(InputImage.fromBitmap(bitmap, 0)).result()
        val boxes = recognized.textBlocks.flatMap { it.lines }.flatMap { line ->
            val box = line.boundingBox
            val whole = if (box != null) listOf(CaptureText(line.text, box)) else emptyList()
            if (line.elements.size <= 1 || exactLikes(line.text) != null ||
                Regex("[0-9][0-9,.]*\\s*[kKmM만천]").matches(line.text.trim())) whole
            else whole + line.elements.mapNotNull { element ->
                element.boundingBox?.let { CaptureText(element.text, it) }
            }
        }
        return SlideCapture(bitmap, boxes)
    } finally {
        client.close()
    }
}

// Compare a thumbnail above its count badge with plausible center crops of each
// source photo. A small gap between the best two scores means manual matching.
internal fun matchThumbnail(thumb: Bitmap, sources: Map<Int, Bitmap>): Int? {
    fun pixels(image: Bitmap, x: Float, y: Float, w: Float, h: Float): IntArray =
        IntArray(144) { i ->
            image.getPixel((x + (i % 12 + .5f) * w / 12).toInt().coerceIn(0, image.width - 1),
                (y + (i / 12 + .5f) * h / 12).toInt().coerceIn(0, image.height - 1))
        }
    val target = pixels(thumb, thumb.width * .08f, thumb.height * .08f,
        thumb.width * .84f, thumb.height * .84f)
    val scores = sources.map { (slot, image) ->
        var best = Double.POSITIVE_INFINITY
        for (aspect in listOf(.70f, .76f, .83f, .90f)) {
            val width = minOf(image.width.toFloat(), image.height * aspect)
            val height = width / aspect
            for (scale in listOf(.85f, .93f, 1f)) for (offset in listOf(.02f, .09f, .16f, .23f)) {
                val x = (image.width - width * scale) / 2
                val y = (image.height - height) / 2 + height * offset
                val other = pixels(image, x + width * scale * .08f, y, width * scale * .84f, height * .66f)
                val difference = other.indices.sumOf { i ->
                    val a = target[i]; val b = other[i]
                    listOf(0, 8, 16).sumOf { channel -> abs((a shr channel and 255) - (b shr channel and 255)) }
                }.toDouble() / (other.size * 3)
                best = minOf(best, difference)
            }
        }
        slot to best
    }.sortedBy { it.second }
    val best = scores.firstOrNull() ?: return null
    return best.first.takeIf { best.second < 48 && (scores.getOrNull(1)?.second ?: 255.0) - best.second >= 3 }
}
