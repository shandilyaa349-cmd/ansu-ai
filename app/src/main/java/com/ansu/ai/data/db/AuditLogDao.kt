package com.ansu.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AuditLogDao {
    @Query("SELECT * FROM audit_logs ORDER BY timestampMs DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs WHERE requestId = :requestId ORDER BY timestampMs ASC, id ASC")
    fun observeByRequest(requestId: String): Flow<List<AuditLogEntity>>

    @Query(
        "SELECT * FROM audit_logs " +
            "WHERE toolName LIKE '%' || :query || '%' COLLATE NOCASE " +
            "OR outputSummary LIKE '%' || :query || '%' COLLATE NOCASE " +
            "OR approvalOutcome LIKE '%' || :query || '%' COLLATE NOCASE " +
            "ORDER BY timestampMs DESC " +
            "LIMIT :limit"
    )
    suspend fun search(query: String, limit: Int): List<AuditLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: AuditLogEntity)

    @Query("DELETE FROM audit_logs WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM audit_logs")
    suspend fun clearAll()
}
