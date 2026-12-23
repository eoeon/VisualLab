package com.example.visuallab

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import com.example.visuallab.data.db.LabDatabase
import com.example.visuallab.ui.library.LibraryViewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.visuallab.analysis.*
import com.example.visuallab.data.*
import com.example.visuallab.data.source.*
import com.example.visuallab.domain.*
import com.example.visuallab.ui.discover.*
import com.example.visuallab.ui.select.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class WorkspaceIntegrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private fun image(color: Int): File {
        val file = File.createTempFile("b9-test-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }

    @Test fun cancelledBatchCannotOverwriteNewSelectionAndFailedSlotRetriesInPlace() = runBlocking {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val photos = PhotoRepository(resolver, FaceEngine {
            entered.countDown()
            resume.await(5, TimeUnit.SECONDS)
            it.recycle()
            FaceResult.NoFaces
        })
        val model = PhotoSelectionViewModel(photos)
        val files = listOf(image(Color.BLACK), image(Color.WHITE), image(Color.RED),
            File.createTempFile("b9-corrupt-", ".png", context.cacheDir))
        val uris = files.map(Uri::fromFile)
        try {
            withContext(Dispatchers.Main) { model.select(listOf(uris[0])) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            withContext(Dispatchers.Main) {
                model.select(listOf(uris[1], uris[3]))
                model.select(emptyList())
            }
            resume.countDown()
            val initial = withTimeout(8000) { model.state.first { it.photos.last().state is PhotoState.Failed } }
            assertEquals(1.0, (initial.photos[0].state as PhotoState.Ready).result.pixels.luminance, 1e-7)
            withContext(Dispatchers.Main) {
                model.cover(uris[1])
                assertFalse(model.confirm("저장"))
                model.replaceFailed(1, uris[2])
            }
            val fixed = withTimeout(8000) { model.state.first { s -> s.photos.all { it.state is PhotoState.Ready } } }
            assertEquals(listOf(uris[1], uris[2]), fixed.photos.map { it.uri })
            assertSame(initial.photos[0], fixed.photos[0])
            withContext(Dispatchers.Main) {
                model.include(uris[2])
                assertTrue(model.confirm("저장"))
                model.syncEditedOrder(listOf(uris[2], uris[1]))
                assertEquals(uris[2], model.state.value.choice.cover)
            }
            assertTrue(files[2].delete())
            withContext(Dispatchers.Main) { model.recheckAccess() }
            val revoked = withTimeout(3000) { model.state.first { it.committed == null } }
            assertEquals(PhotoState.Failed(PhotoFailure.ACCESS), revoked.photos[1].state)
            assertNull(revoked.ordered())
        } finally {
            resume.countDown()
            files.forEach { it.delete() }
            model.viewModelScope.cancel()
        }
    }

    @Test fun localCarouselUsesNativeFeaturesAndRejectsStaleOrEmptyChanges() = runBlocking {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val files = assets.list("")!!.filter { it.matches(Regex("0[6789]_.*[.]png")) }.sorted()
        assertEquals(4, files.size)
        val repository = PhotoRepository(resolver)
        val seed = files.associate { name ->
            Uri.parse("content://test/$name") to repository.analyze { assets.open(name) }
        }
        val uris = seed.keys.toList()
        val db = Room.inMemoryDatabaseBuilder(context, LabDatabase::class.java).build()
        val grants = object : PhotoGrants {
            override fun held() = emptySet<Uri>()
            override fun take(uri: Uri) = Unit
            override fun release(uri: Uri) = Unit
            override fun readable(uri: Uri) = uri in seed
        }
        val model = LibraryViewModel(DraftRepository(db, grants), repository)
        fun current() = model.editor.value!!
        try {
            withContext(Dispatchers.Main) {
                model.start(uris, "저장", {}, seed)
                model.title("B9")
                val slots = current().draft.slots
                assertEquals(1, current().report.pairs.count { it.comparison.sameFile })
                model.move(slots[0].id, 4)
                assertEquals(slots, current().draft.slots)
                model.remove(slots[3].id)
                val before = current().report
                assertEquals(3, before.pairs.size)
                assertEquals(.667203, before.summary!!.averageColor, .000001)
                assertEquals(-.081488, before.neighbors.last()!!.luminanceDelta, .000002)
                model.move(slots[2].id, 1)
                val after = current().report
                assertSame(before.summary, after.summary)
                assertEquals(.081488, after.neighbors.last()!!.luminanceDelta, .000002)
                assertEquals(before.neighbors.last()!!.colorChange, after.neighbors.last()!!.colorChange, 0.0)
                model.replace(slots[2].id, uris[0])
                assertNotEquals(after.summary, current().report.summary)
                model.undo()
                assertEquals(after, current().report)
                model.remove(slots[0].id)
                assertEquals(slots[2].id, current().draft.slots.first().id)
                model.remove(slots[1].id)
                assertFalse(current().canSave)
                assertTrue(current().report.neighbors.isEmpty())
                model.remove(slots[2].id)
                assertTrue(current().draft.slots.isEmpty())
                assertFalse(current().canSave)
            }
        } finally {
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
        }
    }

    @Test fun accountReplacementExpiryAndDeletionReleaseOnlySessionState() = runBlocking {
        val now = Instant.now()
        var clock = now
        val insights = InsightRepository(this) { clock }
        val model = DiscoverViewModel(insights) { PhotoRepository(resolver) }
        fun bundle(): SnapshotV1 {
            val account = UUID.randomUUID()
            val parents = List(2) { Parent(UUID.randomUUID(), account, MediaType.IMAGE, ProductType.FEED,
                now.minusSeconds(604800), null, Flag.NO, Flag.NO, Flag.NO, ImageMatch.UNCONFIRMED, emptyList()) }
            return SnapshotV1(1, UUID.randomUUID(), account, Transport.SNAPSHOT, Source.DEMO, null, now,
                now.plusSeconds(60), parents, emptyList())
        }
        suspend fun load(b: SnapshotV1) {
            insights.apply(b, Transport.SNAPSHOT, replace = true)
            withTimeout(3000) { model.state.first { it.snapshot == b } }
            assertTrue(model.state.value.references.isEmpty())
            assertTrue(model.state.value.photos.isEmpty())
            assertEquals(DisplayUnit.COUNT, model.state.value.unit)
            b.parents.forEach {
                model.toggleReference(b.bundleKey, it.parentKey)
                model.attach(b.bundleKey, it.parentKey, 0, Uri.parse("content://test/cover"))
                model.confirm(b.bundleKey, it.parentKey)
            }
            model.chooseReference(b.bundleKey, b.parents.first().parentKey)
            model.unit(DisplayUnit.PER_THOUSAND)
            model.filter(CohortFilter(targetHours = 24))
            assertEquals(2, model.state.value.references.size)
            assertEquals(b.parents.first().parentKey, model.state.value.selectedReference)
        }
        try {
            val first = bundle()
            load(first)
            load(bundle())
            model.toggleReference(first.bundleKey, first.parents.first().parentKey)
            assertEquals(2, model.state.value.references.size)
            insights.discard()
            val cleared = withTimeout(3000) { model.state.first { it.cleared } }
            assertEquals(DiscoverSession(cleared = true), cleared)
            load(bundle())
            clock = now.plusSeconds(61)
            model.expireIfNeeded()
            val expired = withTimeout(3000) { model.state.first { it.expired } }
            assertEquals(DiscoverSession(expired = true), expired)
        } finally {
            insights.discard()
            model.viewModelScope.cancel()
        }
    }

    @Test fun albumSummaryAndMixedVideoPositionsPreserveParentBoundaries() {
        val p = UUID.randomUUID()
        val album = Parent(p, UUID.randomUUID(), MediaType.CAROUSEL_ALBUM, ProductType.FEED, Instant.now(),
            null, Flag.UNKNOWN, Flag.UNKNOWN, Flag.UNKNOWN, ImageMatch.CONFIRMED,
            List(3) { i -> Child(UUID.randomUUID(), p, if (i == 1) MediaType.VIDEO else MediaType.IMAGE,
                2-i, i, UUID.randomUUID()) })
        assertEquals(3, album.photoSlotCount())
        assertTrue(album.isPhotoPosition(0))
        assertFalse(album.isPhotoPosition(1))
        assertTrue(album.isPhotoPosition(2))
        val photos = listOf(.2, .4, .6).map { SequencePhoto("v1", PhotoFingerprint("a", listOf(1.0), 0), it, 0.0) }
        val summary = summarizeAlbum(photos)!!
        assertEquals(-.3, summary.coverDelta, 1e-7)
        assertEquals(1.0, summary.averageColor, 1e-7)
        assertNull(summarizeAlbum(photos + photos.first().copy(version = "v2")))
    }
}
