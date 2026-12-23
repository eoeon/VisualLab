package com.example.visuallab.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import com.example.visuallab.analysis.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.FileNotFoundException
import java.io.InputStream
import java.security.MessageDigest

data class AnalyzedPhoto(
    val fingerprint: PhotoFingerprint, val pixels: PixelResult, val preview: Bitmap, val faces: FaceResult,
    val analysisVersion: String = ANDROID_ANALYSIS_VERSION
)

const val ANDROID_ANALYSIS_VERSION = "srgb-128-dhash-960-face-v1"

class PhotoRepository(
    private val resolver: ContentResolver,
    private val faceEngine: FaceEngine = FaceAnalyzer()
) {
    private val decoderLock = Mutex()
    private val cacheLock = Any()
    private var closed = false
    private val cache = object : LruCache<String, AnalyzedPhoto>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: AnalyzedPhoto) = value.preview.allocationByteCount + 4096
    }

    suspend fun analyze(uri: Uri): AnalyzedPhoto = analyze { open(uri) }

    internal fun closeSession() = synchronized(cacheLock) {
        closed = true
        cache.evictAll()
    }

    internal suspend fun analyze(open: () -> InputStream): AnalyzedPhoto = analyzeWithPolicy(true, open)

    internal suspend fun analyzeWithPolicy(allowFace: Boolean, open: () -> InputStream): AnalyzedPhoto = decoderLock.withLock {
        // Decode and consume temporary bitmaps inside one structured block, including on cancellation.
        withContext(Dispatchers.IO) {
            val sha = digest(open)
            val key = "$ANDROID_ANALYSIS_VERSION:$allowFace:$sha"
            synchronized(cacheLock) {
                if (closed) throw CancellationException("Photo session ended")
                cache.get(key)
            }?.let { return@withContext it }
            val decoded = try {
                ImageDecoder.decode(includeFace = allowFace, open = open)
            } catch (e: PhotoException) {
                throw e
            } catch (e: java.io.IOException) {
                if (e is FileNotFoundException) throw e
                throw PhotoException(PhotoFailure.FORMAT)
            }
            val input = decoded.faceInput
            var handedToEngine = false
            try {
                val (result, hash) = withContext(Dispatchers.Default) {
                    PixelFeatures.measure(decoded.analysis) to Similarity.dHash(decoded.analysis)
                }
                ensureActive()
                handedToEngine = true
                val faces = if (input == null) FaceResult.Withheld else faceEngine.detect(input)
                ensureActive()
                AnalyzedPhoto(PhotoFingerprint(sha, result.rgbHistogram, hash), result, decoded.preview, faces)
                    .also {
                        synchronized(cacheLock) {
                            if (!closed && faces != FaceResult.Failed) cache.put(key, it)
                        }
                    }
            } finally {
                decoded.analysis.recycle()
                if (!handedToEngine) input?.recycle()
            }
        }
    }

    suspend fun canRead(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            open(uri).use { it.read() }
            true
        } catch (_: FileNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: java.io.IOException) {
            false
        }
    }

    private fun open(uri: Uri): InputStream =
        resolver.openInputStream(uri) ?: throw PhotoException(PhotoFailure.ACCESS)

    private suspend fun digest(open: () -> InputStream): String {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var bytes = 0L
        open().use { stream ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = stream.read(buffer)
                if (count < 0) break
                bytes += count
                if (bytes > 128L * 1024 * 1024) throw PhotoException(PhotoFailure.SIZE)
                sha.update(buffer, 0, count)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
