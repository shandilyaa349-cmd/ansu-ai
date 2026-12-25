package com.ansu.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkflowMacroDao {
    @Query("SELECT * FROM workflow_macros ORDER BY useCount DESC, updatedAtMs DESC")
    fun observeAll(): Flow<List<WorkflowMacroEntity>>

    @Query("SELECT * FROM workflow_macros ORDER BY useCount DESC, updatedAtMs DESC")
    suspend fun getAll(): List<WorkflowMacroEntity>

    @Query("SELECT * FROM workflow_macros WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): WorkflowMacroEntity?

    @Query(
        "SELECT * FROM workflow_macros " +
            "WHERE name LIKE '%' || :query || '%' COLLATE NOCASE " +
            "OR triggerPhrase LIKE '%' || :query || '%' COLLATE NOCASE " +
            "ORDER BY useCount DESC, updatedAtMs DESC " +
            "LIMIT :limit"
    )
    suspend fun search(query: String, limit: Int): List<WorkflowMacroEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: WorkflowMacroEntity)

    @Query("DELETE FROM workflow_macros WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query(
        "UPDATE workflow_macros " +
            "SET useCount = useCount + 1, updatedAtMs = :updatedAtMs " +
            "WHERE id = :id"
    )
    suspend fun incrementUseCount(id: String, updatedAtMs: Long)

    @Query("DELETE FROM workflow_macros")
    suspend fun clearAll()
}
