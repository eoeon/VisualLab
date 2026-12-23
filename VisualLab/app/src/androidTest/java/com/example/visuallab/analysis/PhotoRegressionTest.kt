package com.example.visuallab.analysis

import android.graphics.*
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.visuallab.data.PhotoRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class PhotoRegressionTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val assets = context.assets
    private val expected = """
01 0.290662 0.393630 0.143243 3.425943 0.159686
02 0.305058 0.573105 0.165191 3.638466 0.189978
03 0.294641 0.513894 0.153781 3.382113 0.108145
04 0.311942 0.432452 0.241481 4.231298 0.284947
05 0.209221 0.558618 0.180528 3.192414 0.128197
06 0.189807 0.183558 0.223021 2.533279 0.064485
07 0.163135 0.154731 0.177463 2.588587 0.161695
08 0.081647 0.097067 0.172508 0.969189 0.017039
09 0.189807 0.183558 0.223021 2.533279 0.064485
10 0.360519 0.187175 0.179775 2.431301 0.090642
11 0.290662 0.393630 0.143243 3.425943 0.159686
12 0.209221 0.558618 0.180528 3.192414 0.128197
    """.trim().lines().associate { line ->
        val values = line.trim().split(" ")
        values.first() to values.drop(1).map(String::toDouble)
    }

    @Test fun productDecoderAndMetricsMatchPriorNativeResultsForAllTwelvePhotos() = runBlocking {
        val files = assets.list("")!!.filter { it.matches(Regex("[0-9]{2}_.*[.]png")) }.sorted()
        assertEquals(12, files.size)
        val repository = PhotoRepository(context.contentResolver)
        val results = files.map { name ->
            val photo = repository.analyze { assets.open(name) }
            val pixels = photo.pixels
            val actual = listOf(pixels.luminance, pixels.saturation, pixels.contrast,
                pixels.entropy, pixels.edgeDensity!!)
            actual.zip(expected.getValue(name.take(2))).forEachIndexed { index, (computed, baseline) ->
                assertTrue("$name metric $index: $computed vs $baseline", abs(computed - baseline) < 0.000001)
            }
            assertEquals(1.0, pixels.rgbHistogram.sum(), 1e-12)
            assertEquals(1.0, pixels.luminanceHistogram.sum(), 1e-12)
            assertTrue(maxOf(photo.preview.width, photo.preview.height) <= 480)
            photo
        }
        assertSame(results[5], results[8])
        assertSame(results[0], results[10])
        assertSame(results[4], results[11])
        val s = results.subList(5, 8).map { it.pixels.rgbHistogram }
        val overlap = listOf(0 to 1, 0 to 2, 1 to 2).map { (i,j) ->
            s[i].zip(s[j]).sumOf { (a,b) -> minOf(a,b) }
        }.average()
        assertEquals(.667203, overlap, 0.000001)
    }

    @Test fun jpegExifOrientationAndDownsamplingAreApplied() {
        val source = Bitmap.createBitmap(4200, 1800, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.RED)
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File.createTempFile("b2-orientation", ".jpg", cache)
        try {
            file.outputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            source.recycle()
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, "6")
                saveAttributes()
            }
            val photo = ImageDecoder.decode { file.inputStream() }
            assertEquals(128, photo.analysis.height)
            assertEquals(55, photo.analysis.width)
            assertEquals(480, photo.preview.height)
            assertEquals(206, photo.preview.width)
            assertEquals(.2126, PixelFeatures.measure(photo.analysis).luminance, .004)
        } finally {
            file.delete()
        }
    }

    @Test fun removedSourceCannotReuseCachedPhoto() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("b2-inaccessible", ".png", target.cacheDir)
        try {
            val name = assets.list("")!!.first { it.startsWith("01_") }
            assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
            val uri = android.net.Uri.fromFile(file)
            val repository = PhotoRepository(target.contentResolver)
            repository.analyze(uri)
            assertTrue(file.delete())
            assertFalse(repository.canRead(uri))
            try {
                repository.analyze(uri)
                fail("Read was accepted after source removal")
            } catch (_: java.io.FileNotFoundException) {
                // The source must be readable before looking up cached pixels.
            }
        } finally {
            file.delete()
        }
    }

    @Test fun corruptInputAndSinglePixelHaveExplicitOutcomes() {
        try {
            ImageDecoder.decode { byteArrayOf(1, 2, 3).inputStream() }
            fail("Corrupt input was accepted")
        } catch (e: PhotoException) {
            assertEquals(PhotoFailure.FORMAT, e.failure)
        }
        val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        pixel.eraseColor(Color.WHITE)
        assertNull(PixelFeatures.measure(pixel).edgeDensity)
        pixel.recycle()
    }
}
