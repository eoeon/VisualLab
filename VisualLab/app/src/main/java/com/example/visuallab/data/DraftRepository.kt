package com.example.visuallab.data

import android.net.Uri
import androidx.room.withTransaction
import com.example.visuallab.data.db.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

data class DraftSlot(val id: String = UUID.randomUUID().toString(), val uri: Uri)
data class LocalDraft(
    val id: String = UUID.randomUUID().toString(), val title: String = "",
    val goal: String = "도달", val revision: Long = 0,
    val slots: List<DraftSlot> = emptyList(), val updatedAt: Long = 0
)
enum class DraftIssue { INPUT, ACCESS, CONFLICT }
class DraftException(val issue: DraftIssue) : IllegalStateException(issue.name)

class DraftRepository(
    private val database: LabDatabase,
    private val grants: PhotoGrants,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val dao = database.drafts()
    private val lock = Mutex()
    val savedCount = dao.observeCount()
    val library = dao.observeLibrary()

    suspend fun open(id: String): LocalDraft? = database.withTransaction { read(id) }

    private suspend fun read(id: String): LocalDraft? {
        val row = dao.draft(id) ?: return null
        return LocalDraft(row.draftId, row.title, row.goal, row.revision,
            dao.items(id).map { DraftSlot(it.itemId, Uri.parse(it.uri)) }, row.updatedAt)
    }

    suspend fun missing(draft: LocalDraft, allowTransient: Set<String> = emptySet()): Set<String> = withContext(Dispatchers.IO) {
        val held = grants.held()
        val access = draft.slots.map { it.uri }.distinct().associateWith(grants::readable)
        draft.slots.filter { access[it.uri] != true ||
            draft.revision != 0L && it.id !in allowTransient && it.uri !in held
        }.mapTo(mutableSetOf()) { it.id }
    }

    suspend fun renewAccess(slot: DraftSlot) = lock.withLock {
        withContext(Dispatchers.IO) {
            val uri = slot.uri
            if (dao.photo(uri.toString()) == null || !grants.readable(uri)) throw DraftException(DraftIssue.ACCESS)
            try {
                if (uri !in grants.held()) grants.take(uri)
            } catch (_: SecurityException) {
                throw DraftException(DraftIssue.ACCESS)
            }
        }
    }

    suspend fun save(draft: LocalDraft, keep: Set<Uri> = emptySet()): LocalDraft {
        val title = draft.title.trim()
        if (title.length !in 1..80 || draft.goal !in GOALS || draft.slots.size !in 2..12 ||
            draft.slots.map { it.id }.toSet().size != draft.slots.size) throw DraftException(DraftIssue.INPUT)
        return change(draft.slots.mapTo(mutableSetOf()) { it.uri }, keep) {
            val old = checked(draft.id, draft.revision)
            val time = clock()
            val updatedAt = maxOf(time, old?.updatedAt ?: time)
            val row = DraftEntity(draft.id, draft.goal, title, draft.revision + 1,
                old?.createdAt ?: time, updatedAt)
            if (old == null) dao.insertDraft(row) else dao.updateDraft(row)
            dao.clearItems(draft.id)
            dao.insertItems(draft.slots.mapIndexed { index, slot ->
                DraftItemEntity(slot.id, draft.id, photoId(slot.uri, time), index)
            })
            draft.copy(title = title, revision = row.revision, updatedAt = updatedAt)
        }
    }

    suspend fun reconnect(draft: LocalDraft, slotId: String, uri: Uri,
                          keep: Set<Uri> = emptySet()): LocalDraft = change(setOf(uri), keep) {
        val row = checked(draft.id, draft.revision) ?: throw DraftException(DraftIssue.CONFLICT)
        val now = clock()
        if (dao.relink(row.draftId, slotId, photoId(uri, now)) != 1) throw DraftException(DraftIssue.CONFLICT)
        dao.updateDraft(row.copy(revision = row.revision + 1, updatedAt = maxOf(now, row.updatedAt)))
        checkNotNull(read(draft.id))
    }

    suspend fun delete(id: String, revision: Long, keep: Set<Uri> = emptySet()) = change(emptySet(), keep) {
        if (checked(id, revision) == null) throw DraftException(DraftIssue.CONFLICT)
        dao.deleteDraft(id)
    }

    suspend fun reconcile() = lock.withLock {
        withContext(Dispatchers.IO) { releaseUnused(grants.held(), emptySet()) }
    }

    private suspend fun checked(id: String, revision: Long): DraftEntity? =
        dao.draft(id).also {
            if ((it?.revision ?: 0L) != revision) throw DraftException(DraftIssue.CONFLICT)
        }

    private suspend fun photoId(uri: Uri, now: Long): String {
        dao.photo(uri.toString())?.let { return it.photoId }
        val photo = LocalPhotoEntity(UUID.randomUUID().toString(), uri.toString(), "PERSISTED", now)
        dao.insertPhoto(photo)
        return photo.photoId
    }

    private suspend fun <T> change(required: Set<Uri>, keep: Set<Uri>, operation: suspend () -> T): T =
        lock.withLock {
            withContext(Dispatchers.IO) {
                val held = grants.held()
                try {
                    for (uri in required) {
                        if (uri.scheme != ContentResolverScheme || !grants.readable(uri)) {
                            throw DraftException(DraftIssue.ACCESS)
                        }
                        if (uri !in held) try {
                            grants.take(uri)
                        } catch (_: SecurityException) {
                            throw DraftException(DraftIssue.ACCESS)
                        }
                    }
                    database.withTransaction {
                        operation().also { dao.prune() }
                    }
                } finally {
                    // Also release newly acquired, unreferenced rights after rollback or cancellation.
                    withContext(NonCancellable) { releaseUnused(grants.held(), keep) }
                }
            }
        }

    private suspend fun releaseUnused(candidates: Set<Uri>, keep: Set<Uri>) {
        val stored = dao.photoUris().mapTo(mutableSetOf(), Uri::parse)
        (candidates - stored - keep).forEach {
            try {
                grants.release(it)
            } catch (_: SecurityException) {
                // A provider can already have revoked the right. Reconcile again at next start.
            }
        }
    }

    companion object {
        private const val ContentResolverScheme = "content"
        val GOALS = listOf("도달", "저장", "공유", "프로필 방문", "팔로우")
    }
}
