package com.ansu.ai.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ChatMessageEntity::class,
        MemoryItemEntity::class,
        AuditLogEntity::class,
        WorkflowMacroEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AnsuDatabase : RoomDatabase() {
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun memoryDao(): MemoryDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun workflowMacroDao(): WorkflowMacroDao

    companion object {
        const val DATABASE_NAME: String = "ansu_ai.db"

        @Volatile
        private var instance: AnsuDatabase? = null

        fun getInstance(context: Context): AnsuDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AnsuDatabase::class.java,
                    DATABASE_NAME
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
        }
    }
}
