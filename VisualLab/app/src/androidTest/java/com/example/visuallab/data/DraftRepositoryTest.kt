package com.example.visuallab.data

import android.net.Uri
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.visuallab.DRAFT_NAME_MIGRATION
import com.example.visuallab.data.db.LabDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DraftRepositoryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val a = Uri.parse("content://draft-tests/a")
    private val b = Uri.parse("content://draft-tests/b")
    private val c = Uri.parse("content://draft-tests/c")

    private class Grants(vararg uris: Uri) : PhotoGrants {
        val available = uris.toMutableSet()
        val denied = mutableSetOf<Uri>()
        private val persisted = mutableSetOf<Uri>()
        override fun held() = persisted.toSet()
        override fun take(uri: Uri) {
            if (uri in denied) throw SecurityException()
            persisted += uri
        }
        override fun release(uri: Uri) { persisted -= uri }
        override fun readable(uri: Uri) = uri in available
    }

    private fun initial() = LocalDraft(title = "현장 작업", goal = "저장",
        slots = listOf(DraftSlot(uri = a), DraftSlot(uri = a), DraftSlot(uri = b)))

    @Test fun duplicateItemsCoverAndUpdatesSurviveDatabaseReopen() = runBlocking {
        val name = "draft-reopen-${UUID.randomUUID()}.db"
        val grants = Grants(a, b)
        try {
            val original = initial()
            val saved = Room.databaseBuilder(context, LabDatabase::class.java, name).build().using { db ->
                DraftRepository(db, grants) { 100 }.save(original)
            }
            Room.databaseBuilder(context, LabDatabase::class.java, name).build().using { db ->
                val repo = DraftRepository(db, grants) { 101 }
                val opened = repo.open(saved.id)!!
                assertEquals(saved, opened)
                assertEquals(3, opened.slots.map { it.id }.distinct().size)
                assertEquals(2, db.drafts().photoUris().size)
                val edited = repo.save(opened.copy(title = "수정", goal = "공유", slots = opened.slots.reversed()))
                assertEquals(2, edited.revision)
                val summary = repo.library.first().single()
                assertEquals(b.toString(), summary.coverUri)
                assertEquals(3, summary.photoCount)
                assertEquals(101, summary.updatedAt)
                assertEquals("공유", summary.goal)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun rejectsStaleAndUnreadableChangesAndReleasesAcquiredGrants() = runBlocking {
        val grants = Grants(a, b, c)
        Room.inMemoryDatabaseBuilder(context, LabDatabase::class.java).build().using { db ->
            val repo = DraftRepository(db, grants)
            val saved = repo.save(initial())
            grants.denied += c
            val invalid = saved.copy(slots = listOf(DraftSlot(uri = a), DraftSlot(uri = c)))
            fails(DraftIssue.ACCESS) { repo.save(invalid) }
            grants.denied.clear()
            fails(DraftIssue.CONFLICT) { repo.save(invalid.copy(revision = 9)) }
            assertEquals(saved, repo.open(saved.id))
            assertEquals(setOf(a, b), grants.held())
        }
    }

    @Test fun restoresMissingSlotAndOnlyReleasesRightsForUnreferencedPhotos() = runBlocking {
        val grants = Grants(a, b, c)
        Room.inMemoryDatabaseBuilder(context, LabDatabase::class.java).build().using { db ->
            val repo = DraftRepository(db, grants)
            val first = repo.save(initial())
            val second = repo.save(initial())
            grants.available -= a
            grants.release(a)
            assertEquals(first.slots.take(2).map { it.id }.toSet(), repo.missing(first))
            val revised = repo.reconnect(first, first.slots.first().id, c)
            assertEquals(listOf(c, a, b), revised.slots.map { it.uri })
            assertEquals(first.slots.first().id, revised.slots.first().id)
            assertEquals(setOf(first.slots[1].id), repo.missing(revised))
            assertEquals(second, repo.open(second.id))
            repo.delete(revised.id, revised.revision)
            assertEquals(setOf(b), grants.held())
            repo.delete(second.id, second.revision)
            assertTrue(grants.held().isEmpty())
            assertTrue(repo.library.first().isEmpty())
        }
    }

    @Test fun sameUriCanBeReauthorizedAndFailedWriteRollsBackOriginalOrder() = runBlocking {
        val grants = Grants(a, b, c)
        Room.inMemoryDatabaseBuilder(context, LabDatabase::class.java).build().using { db ->
            val repo = DraftRepository(db, grants)
            val saved = repo.save(initial())
            grants.release(a)
            assertEquals(2, repo.missing(saved).size)
            repo.renewAccess(saved.slots.first())
            assertTrue(repo.missing(saved).isEmpty())
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER block_write BEFORE INSERT ON DraftItemEntity BEGIN SELECT RAISE(ABORT,'test'); END")
            try {
                repo.save(saved.copy(slots = saved.slots.reversed() + DraftSlot(uri = c)))
                fail("Write should be rejected")
            } catch (_: android.database.sqlite.SQLiteException) {
                assertEquals(saved, repo.open(saved.id))
                assertEquals(setOf(a, b), grants.held())
            }
        }
    }

    @Test fun migrationPreservesVersionOneDataAndAddsDefaultTitle() = runBlocking {
        val name = "draft-migration-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        val spec = instrumentation.context.assets.open("com.example.visuallab.data.db.LabDatabase/1.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                val entities = spec.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val table = entity.getString("tableName")
                    old.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                    val indexes = entity.getJSONArray("indices")
                    for (j in 0 until indexes.length()) old.execSQL(
                        indexes.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
                old.execSQL("INSERT INTO DraftEntity VALUES ('legacy','도달',1,42,43)")
                old.execSQL("INSERT INTO LocalPhotoEntity VALUES ('photo','content://draft-tests/old','PERSISTED',42)")
                old.execSQL("INSERT INTO DraftItemEntity VALUES ('slot','legacy','photo',0)")
                old.version = 1
            }
            Room.databaseBuilder(context, LabDatabase::class.java, name)
                .addMigrations(DRAFT_NAME_MIGRATION).build().using { db ->
                    val legacy = DraftRepository(db, Grants()).open("legacy")!!
                    assertEquals("새 작업", legacy.title)
                    assertEquals(1, legacy.revision)
                    assertEquals("slot", legacy.slots.single().id)
                }
        } finally { context.deleteDatabase(name) }
    }

    private inline fun <T> LabDatabase.using(action: (LabDatabase) -> T): T =
        try { action(this) } finally { close() }

    private suspend fun fails(issue: DraftIssue, action: suspend () -> Unit) {
        try {
            action()
            fail("Expected $issue")
        } catch (e: DraftException) {
            assertEquals(issue, e.issue)
        }
    }
}
