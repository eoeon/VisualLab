package com.example.visuallab

import androidx.test.platform.app.InstrumentationRegistry
import com.example.visuallab.analysis.Similarity
import com.example.visuallab.analysis.decodeCapture
import com.example.visuallab.analysis.exactLikes
import com.example.visuallab.analysis.recognizeCapture
import com.example.visuallab.domain.ReviewedSlide
import com.example.visuallab.domain.SlideObservation
import com.example.visuallab.domain.confirm
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.cancel
import androidx.lifecycle.viewModelScope
import android.net.Uri
import com.example.visuallab.data.InsightRepository
import com.example.visuallab.data.PhotoRepository
import com.example.visuallab.data.source.*
import com.example.visuallab.ui.discover.DiscoverViewModel
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.Instant

class SlideOcrTest {
    @Test fun validationAndObservationIsolation() {
        assertEquals(0L, exactLikes("0"))
        assertEquals(1234L, exactLikes("1,234"))
        for (token in listOf("", "1,2", "1.2K", "1.2만", "9,", "-3", "9223372036854775808")) {
            assertNull(exactLikes(token))
        }
        val time = Instant.EPOCH
        val row = ReviewedSlide(4, "1", 1, time)
        val group = SlideObservation(time).confirm(0, row, false)!!
        assertSame(group, group.confirm(0, row, false))
        assertNull(group.confirm(0, row.copy(value = 6), false))
        assertEquals(6L, group.confirm(0, row.copy(value = 6), true)!!.total(1))
        assertNull(group.total(2))
        val second = SlideObservation(time.plusSeconds(60)).confirm(0, row.copy(value = 7), false)!!
        assertEquals(4L, group.total(1))
        assertEquals(7L, second.total(1))
    }

    @Test fun parentLinkCorrectionAndReferenceAreSessionBound() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val now = Instant.now()
        val account = UUID.randomUUID()
        val parentId = UUID.randomUUID()
        val photos = List(2) { Uri.parse("content://test/photo/$it") }
        val parent = Parent(parentId, account, MediaType.CAROUSEL_ALBUM, ProductType.FEED,
            now.minusSeconds(7000), null, Flag.UNKNOWN, Flag.UNKNOWN, Flag.UNKNOWN,
            ImageMatch.UNCONFIRMED, List(2) {
                Child(UUID.randomUUID(), parentId, MediaType.IMAGE, it, null, null)
            })
        val bundle = SnapshotV1(1, UUID.randomUUID(), account, Transport.SNAPSHOT, Source.API, "v27.0",
            now, now.plusSeconds(100), listOf(parent), emptyList())
        val repository = InsightRepository(this)
        val model = DiscoverViewModel(repository) { PhotoRepository(context.contentResolver) }
        try {
            repository.apply(bundle, Transport.SNAPSHOT)
            withTimeout(3000) { model.state.first { it.snapshot == bundle } }
            withContext(Dispatchers.Main) {
                photos.forEachIndexed { position, photo -> model.attach(bundle.bundleKey, parentId, position, photo) }
                model.confirm(bundle.bundleKey, parentId)
                val binding = model.state.value.photos.getValue(parentId)
                assertTrue(binding.confirmed)
                fun review(time: Instant, position: Int, count: Long, replace: Boolean = false) =
                    model.confirmSlide(bundle.bundleKey, parentId, binding, time, position, count, null, replace)
                assertTrue(review(now, 1, 8))
                assertTrue(review(now, 1, 8))
                assertFalse(review(now, 1, 9))
                assertTrue(review(now, 1, 9, true))
                assertTrue(review(now, 0, 0))
                assertTrue(review(now.minusSeconds(1), 1, 3))
                val observations = model.state.value.slideObservations.getValue(parentId)
                assertEquals(9L, observations.getValue(now).total(2))
                assertNull(observations.getValue(now.minusSeconds(1)).total(2))
                assertEquals(bundle.observations, model.state.value.snapshot!!.observations)
                model.useSlideReference(bundle.bundleKey, parentId, 1)
                assertEquals(1, model.state.value.referenceSlides[parentId])
                model.attach(bundle.bundleKey, parentId, 1, Uri.parse("content://test/replacement"))
                assertFalse(review(now, 1, 9))
                assertTrue(model.state.value.slideObservations.isEmpty())
                assertTrue(model.state.value.referenceSlides.isEmpty())
            }
            repository.discard()
            withTimeout(3000) { model.state.first { it.cleared } }
            assertTrue(model.state.value.slideObservations.isEmpty())
        } finally {
            repository.discard()
            model.viewModelScope.cancel()
        }
    }

    @Test fun englishRecognizerReadsCaptionedRow() = runBlocking<Unit> {
        val bitmap = android.graphics.Bitmap.createBitmap(800, 700, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.BLACK)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textSize = 34f
            }
            canvas.drawText("Likes earned on each slide", 20f, 70f, paint)
            listOf("0", "17", "1,234").forEachIndexed { index, label ->
                canvas.drawText(label, 70f + index * 190, 310f, paint)
            }
            val values = recognizeCapture(bitmap, true).candidates(emptyMap()).map { it.likes }
            // The model can miss an isolated zero. The review must allow manual entry.
            assertTrue(values == listOf(0L, 17L, 1234L) || values == listOf(17L, 1234L))
        } finally { bitmap.recycle() }
    }

    // Runtime-only files seeded via ADB. Normal regression runs carry no private inputs.
    @Test fun suppliedCaptures() = runBlocking<Unit> {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("localOcr") == "yes")
        val input = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "slide-ocr-run")
        val repository = PhotoRepository(InstrumentationRegistry.getInstrumentation().targetContext.contentResolver)
        val originals = (0 until 6).associateWith { slot ->
            repository.analyzeWithPolicy(false) { File(input, "photo-$slot").inputStream() }
        }
        val refs = originals.mapValues { it.value.preview }
        val comparisons = (0 until 2).map { index ->
            val candidate = repository.analyzeWithPolicy(false) { File(input, "candidate-$index").inputStream() }
            assertTrue(candidate.pixels.luminance in 0.0..1.0)
            Similarity.compare(originals.getValue(index).fingerprint, candidate.fingerprint)
        }
        assertTrue(comparisons.all { it.colorIntersection in 0.0..1.0 && it.hammingDistance in 0..64 })
        try {
            for (index in 0 until 4) {
                val file = File(input, "capture-$index")
                val bitmap = decodeCapture { file.inputStream() }
                try {
                    val rows = recognizeCapture(bitmap, false).candidates(refs)
                    InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                        putString("slideQa", "$index:" + rows.joinToString(",") {
                            "${it.suggestedSlot ?: "_"}=${it.likes ?: "_"}"
                        })
                    })
                    assertTrue(rows.isNotEmpty())
                } finally { bitmap.recycle() }
            }
        } finally { repository.closeSession() }
    }
}
