package com.ansu.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories ORDER BY pinned DESC, updatedAtMs DESC")
    fun observeAll(): Flow<List<MemoryItemEntity>>

    @Query("SELECT * FROM memories ORDER BY pinned DESC, updatedAtMs DESC")
    suspend fun getAll(): List<MemoryItemEntity>

    @Query("SELECT * FROM memories WHERE pinned = 1 ORDER BY updatedAtMs DESC")
    fun observePinned(): Flow<List<MemoryItemEntity>>

    @Query("SELECT * FROM memories WHERE pinned = 1 ORDER BY updatedAtMs DESC")
    suspend fun getPinned(): List<MemoryItemEntity>

    @Query(
        "SELECT * FROM memories " +
            "WHERE category = :category " +
            "ORDER BY pinned DESC, updatedAtMs DESC"
    )
    fun observeByCategory(category: String): Flow<List<MemoryItemEntity>>

    @Query("SELECT * FROM memories WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): MemoryItemEntity?

    @Query(
        "SELECT * FROM memories " +
            "WHERE content LIKE '%' || :query || '%' COLLATE NOCASE " +
            "OR category LIKE '%' || :query || '%' COLLATE NOCASE " +
            "OR tagsJson LIKE '%' || :query || '%' COLLATE NOCASE " +
            "ORDER BY pinned DESC, updatedAtMs DESC " +
            "LIMIT :limit"
    )
    suspend fun search(query: String, limit: Int): List<MemoryItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MemoryItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<MemoryItemEntity>)

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE memories SET pinned = :pinned, updatedAtMs = :updatedAtMs WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean, updatedAtMs: Long)

    @Query("DELETE FROM memories")
    suspend fun clearAll()
}
