package com.example.visuallab.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(indices = [Index("updatedAt")])
data class DraftEntity(
    @PrimaryKey val draftId: String,
    val goal: String,
    @ColumnInfo(defaultValue = "'새 작업'") val title: String,
    val revision: Long,
    val createdAt: Long,
    val updatedAt: Long
)

data class StoredDraftItem(val itemId: String, val uri: String, val position: Int)
data class DraftSummary(
    val draftId: String, val title: String, val goal: String, val revision: Long,
    val updatedAt: Long, val photoCount: Int, val coverUri: String?
)

@Entity(indices = [Index("uri", unique = true)])
data class LocalPhotoEntity(
    @PrimaryKey val photoId: String,
    val uri: String,
    val grantState: String,
    val addedAt: Long
)

@Entity(
    foreignKeys = [
        ForeignKey(DraftEntity::class, ["draftId"], ["draftId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(LocalPhotoEntity::class, ["photoId"], ["photoId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [Index("draftId", "position", unique = true), Index("photoId")]
)
data class DraftItemEntity(
    @PrimaryKey val itemId: String,
    val draftId: String,
    val photoId: String,
    val position: Int
)

@Dao
interface DraftDao {
    @Query("SELECT COUNT(*) FROM DraftEntity")
    fun observeCount(): Flow<Int>

    @Query("""
        SELECT d.draftId, d.title, d.goal, d.revision, d.updatedAt,
        (SELECT COUNT(*) FROM DraftItemEntity WHERE draftId = d.draftId) AS photoCount,
        (SELECT p.uri FROM DraftItemEntity i JOIN LocalPhotoEntity p ON i.photoId = p.photoId
            WHERE i.draftId = d.draftId AND i.position = 0) AS coverUri
        FROM DraftEntity d ORDER BY d.updatedAt DESC, d.draftId
    """)
    fun observeLibrary(): Flow<List<DraftSummary>>

    @Query("SELECT * FROM DraftEntity WHERE draftId = :id")
    suspend fun draft(id: String): DraftEntity?

    @Query("""
        SELECT i.itemId, p.uri, i.position FROM DraftItemEntity i
        JOIN LocalPhotoEntity p ON i.photoId = p.photoId
        WHERE i.draftId = :id ORDER BY i.position
    """)
    suspend fun items(id: String): List<StoredDraftItem>

    @Query("SELECT * FROM LocalPhotoEntity WHERE uri = :uri")
    suspend fun photo(uri: String): LocalPhotoEntity?

    @Insert suspend fun insertDraft(draft: DraftEntity)
    @Insert suspend fun insertPhoto(photo: LocalPhotoEntity)
    @Insert suspend fun insertItems(items: List<DraftItemEntity>)
    @Update suspend fun updateDraft(draft: DraftEntity)

    @Query("DELETE FROM DraftItemEntity WHERE draftId = :id")
    suspend fun clearItems(id: String)

    @Query("DELETE FROM DraftEntity WHERE draftId = :id")
    suspend fun deleteDraft(id: String)

    @Query("UPDATE DraftItemEntity SET photoId = :photoId WHERE draftId = :draftId AND itemId = :itemId")
    suspend fun relink(draftId: String, itemId: String, photoId: String): Int

    @Query("SELECT uri FROM LocalPhotoEntity")
    suspend fun photoUris(): List<String>

    @Query("DELETE FROM LocalPhotoEntity WHERE photoId NOT IN (SELECT photoId FROM DraftItemEntity)")
    suspend fun prune()
}

@Database(
    entities = [DraftEntity::class, LocalPhotoEntity::class, DraftItemEntity::class],
    version = 2,
    exportSchema = true
)
abstract class LabDatabase : RoomDatabase() {
    abstract fun drafts(): DraftDao
}
