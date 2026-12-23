package com.example.visuallab.analysis

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.visuallab.data.PhotoRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FaceSimilarityTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val assets = context.assets
    private val names = assets.list("")!!.filter { it.matches(Regex("[0-9]{2}_.*[.]png")) }.sorted()

    @Test fun comparesAllTwelveFacesAndSixtySixPairs() = runBlocking {
        val reference = """
01 1 0.008423 0.494141,0.092708
02 1 0.008640 0.493490,0.092188
03 1 0.045282 0.482794,0.210697
04 1 0.008209 0.515625,0.116146
05 0 0.000000 
06 1 0.188666 0.533203,0.316667
07 1 0.011393 0.501302,0.097396
08 0 0.000000 
09 1 0.188666 0.533203,0.316667
10 1 0.063409 0.479818,0.243750
11 1 0.008423 0.494141,0.092708
12 0 0.000000
        """.trim().lines().map { it.trim().split(Regex("\\s+")) }
        val repository = PhotoRepository(context.contentResolver)
        val results = names.map { name -> repository.analyze { assets.open(name) } }
        assertEquals(12, results.size)
        results.zip(reference).forEach { (photo, row) ->
            val count = row[1].toInt()
            if (count == 0) {
                assertEquals("image ${row[0]}", FaceResult.NoFaces, photo.faces)
            } else {
                val result = photo.faces as FaceResult.Detected
                assertEquals(count, result.boxes.size)
                assertEquals(row[2].toDouble(), result.coverage, 0.000001)
                val center = row[3].split(',').map(String::toDouble)
                assertEquals(center[0], result.boxes.single().centerX.toDouble(), 0.000001)
                assertEquals(center[1], result.boxes.single().centerY.toDouble(), 0.000001)
            }
        }
        fun compare(left: Int, right: Int) =
            Similarity.compare(results[left - 1].fingerprint, results[right - 1].fingerprint)
        val duplicates = buildSet {
            for (i in 1..12) for (j in i + 1..12) {
                val pair = compare(i, j)
                if (pair.sameFile) add(i to j)
            }
        }
        assertEquals(setOf(1 to 11, 5 to 12, 6 to 9), duplicates)
        duplicates.forEach { (i, j) ->
            assertEquals(1.0, compare(i, j).colorIntersection, 1e-12)
            assertEquals(0, compare(i, j).hammingDistance)
        }
        // Python uses BOX for the first resize and reports 1 vs 37 for these pairs.
        // Android G3 bilinear preprocessing can shift thresholds: compare trend and bounded drift.
        assertEquals(.7775, compare(1, 2).colorIntersection, .04)
        assertEquals(.7554, compare(1, 3).colorIntersection, .04)
        assertEquals(1.0, compare(1, 2).hammingDistance.toDouble(), 6.0)
        assertEquals(37.0, compare(1, 3).hammingDistance.toDouble(), 6.0)
        for ((a, b) in listOf(1 to 2, 1 to 3, 6 to 7, 6 to 8, 7 to 8)) {
            val result = compare(a, b)
            android.util.Log.i("VisualLabB3Test", "pair $a-$b color=${result.colorIntersection} dHash=${result.hammingDistance}")
        }
    }

    @Test fun unionAndOverlayRespectOverlapFitAndCrop() {
        val result = FaceAnalyzer.summarize(listOf(Rect(0, 0, 40, 40), Rect(20, 20, 60, 60)),
            100, 100) as FaceResult.Detected
        assertEquals(.28, result.coverage, 1e-9)
        val box = NormalizedBox(.25f, .25f, .75f, .75f)
        val fit = box.project(80, 100, 200f, 200f, false)
        val crop = box.project(80, 100, 200f, 200f, true)
        assertEquals(NormalizedBox(60f, 50f, 140f, 150f), fit)
        assertEquals(NormalizedBox(50f, 37.5f, 150f, 162.5f), crop)
        val rotatedViewport = box.project(80, 100, 300f, 160f, false)
        assertEquals(NormalizedBox(118f, 40f, 182f, 120f), rotatedViewport)
    }

    @Test fun correctedRotationKeepsFaceCoordinates() {
        val name = names[5]
        val input = ImageDecoder.decode(includeFace = true) { assets.open(name) }.faceInput!!
        val side = Bitmap.createBitmap(input, 0, 0, input.width, input.height,
            Matrix().apply { setRotate(90f) }, false)
        val corrected = ImageDecoder.orient(side, 8)
        assertTrue(input.sameAs(corrected))
        side.recycle()
        val engine = FaceAnalyzer()
        assertEquals(engine.detect(input), engine.detect(corrected))
    }

    @Test fun distinctSolidColorsShareHashAndFailureDoesNotReplacePixels() = runBlocking {
        val red = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val dark = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        red.eraseColor(Color.RED)
        dark.eraseColor(Color.BLACK)
        val color = Similarity.compare(
            PhotoFingerprint("a", PixelFeatures.measure(red).rgbHistogram, Similarity.dHash(red)),
            PhotoFingerprint("b", PixelFeatures.measure(dark).rgbHistogram, Similarity.dHash(dark)))
        red.recycle()
        dark.recycle()
        assertEquals(PhotoSimilarity(false, 0.0, 0), color)
        val repository = PhotoRepository(context.contentResolver, FaceEngine {
            it.recycle()
            FaceResult.Failed
        })
        val first = repository.analyze { assets.open(names[5]) }
        assertEquals(FaceResult.Failed, first.faces)
        assertTrue(first.pixels.luminance > 0)
        assertNotSame(first, repository.analyze { assets.open(names[5]) })
        val replacement = repository.analyze { assets.open(names[0]) }
        assertNotEquals(first.fingerprint.sha256, replacement.fingerprint.sha256)
        assertEquals(FaceResult.Failed, replacement.faces)
    }
}
