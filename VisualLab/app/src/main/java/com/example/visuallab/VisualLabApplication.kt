package com.example.visuallab

import android.app.Application
import com.example.visuallab.data.InsightRepository
import kotlinx.coroutines.*
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.visuallab.data.DraftRepository
import com.example.visuallab.data.PhotoRepository
import com.example.visuallab.data.PickerGrants
import com.example.visuallab.data.db.LabDatabase

class VisualLabApplication : Application() {
    val photos by lazy { PhotoRepository(contentResolver) }
    val insights by lazy { InsightRepository(CoroutineScope(SupervisorJob() + Dispatchers.Default)) }
    val drafts by lazy {
        val db = Room.databaseBuilder(this, LabDatabase::class.java, "visual-lab.db")
            .addMigrations(DRAFT_NAME_MIGRATION).build()
        DraftRepository(db, PickerGrants(contentResolver))
    }
}

internal val DRAFT_NAME_MIGRATION = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE DraftEntity ADD COLUMN title TEXT NOT NULL DEFAULT '새 작업'")
    }
}
