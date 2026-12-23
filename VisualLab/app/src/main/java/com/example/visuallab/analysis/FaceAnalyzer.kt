package com.example.visuallab.analysis

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class NormalizedBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
}

sealed interface FaceResult {
    data class Detected(val boxes: List<NormalizedBox>, val coverage: Double) : FaceResult
    data object NoFaces : FaceResult
    data object Failed : FaceResult
    data object Withheld : FaceResult
}

fun interface FaceEngine {
    /** Takes ownership of the orientation-corrected bitmap. Call from a background thread. */
    fun detect(bitmap: Bitmap): FaceResult
}

class FaceAnalyzer : FaceEngine {
    private val detector by lazy {
        FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .build())
    }

    override fun detect(bitmap: Bitmap): FaceResult {
        val task = try {
            detector.process(InputImage.fromBitmap(bitmap, 0))
        } catch (_: Exception) {
            bitmap.recycle()
            return FaceResult.Failed
        }
        return try {
            val faces = Tasks.await(task, 25, TimeUnit.SECONDS)
            summarize(faces.map { it.boundingBox }, bitmap.width, bitmap.height)
        } catch (_: Exception) {
            FaceResult.Failed
        } finally {
            // A timed-out ML task can still read its input.
            if (task.isComplete) bitmap.recycle() else task.addOnCompleteListener { bitmap.recycle() }
        }
    }

    companion object {
        internal fun summarize(boxes: List<Rect>, width: Int, height: Int): FaceResult {
            val clipped = boxes.map { Rect(it) }.filter { it.intersect(0, 0, width, height) }
            if (clipped.isEmpty()) return FaceResult.NoFaces
            val union = Region()
            clipped.forEach { union.op(it, Region.Op.UNION) }
            val iterator = RegionIterator(union)
            val tile = Rect()
            var area = 0L
            while (iterator.next(tile)) area += tile.width().toLong() * tile.height()
            val normalized = clipped.map {
                NormalizedBox(it.left.toFloat() / width, it.top.toFloat() / height,
                    it.right.toFloat() / width, it.bottom.toFloat() / height)
            }.sortedWith(compareBy({ it.centerX }, { it.centerY }))
            return FaceResult.Detected(normalized, area.toDouble() / (width.toLong() * height))
        }
    }
}

/** Maps normalized upright coordinates into the fit or centered crop used by the preview. */
fun NormalizedBox.project(
    imageWidth: Int, imageHeight: Int, viewWidth: Float, viewHeight: Float, crop: Boolean,
    biasX: Float = 0f, biasY: Float = 0f
): NormalizedBox {
    val widthScale = viewWidth / imageWidth
    val heightScale = viewHeight / imageHeight
    val scale = if (crop) maxOf(widthScale, heightScale) else minOf(widthScale, heightScale)
    val width = imageWidth * scale
    val height = imageHeight * scale
    val dx = ((viewWidth - width) / 2 * (1 + biasX)).roundToInt()
    val dy = ((viewHeight - height) / 2 * (1 + biasY)).roundToInt()
    return NormalizedBox(dx + left * width, dy + top * height, dx + right * width, dy + bottom * height)
}
