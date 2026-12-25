package com.ansu.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatMessageDao {
    @Query(
        "SELECT * FROM chat_messages " +
            "WHERE sessionId = :sessionId " +
            "ORDER BY timestampMs ASC, id ASC"
    )
    fun observeBySession(sessionId: String): Flow<List<ChatMessageEntity>>

    @Query(
        "SELECT * FROM chat_messages " +
            "WHERE sessionId = :sessionId " +
            "ORDER BY timestampMs DESC, id DESC " +
            "LIMIT :limit"
    )
    suspend fun getRecentBySession(sessionId: String, limit: Int): List<ChatMessageEntity>

    @Query(
        "SELECT sessionId FROM chat_messages " +
            "GROUP BY sessionId " +
            "ORDER BY MAX(timestampMs) DESC"
    )
    fun observeSessionIds(): Flow<List<String>>

    @Query(
        "SELECT sessionId FROM chat_messages " +
            "GROUP BY sessionId " +
            "ORDER BY MAX(timestampMs) DESC"
    )
    suspend fun getSessionIds(): List<String>

    @Query(
        "SELECT * FROM chat_messages " +
            "WHERE content LIKE '%' || :query || '%' COLLATE NOCASE " +
            "ORDER BY timestampMs DESC " +
            "LIMIT :limit"
    )
    suspend fun search(query: String, limit: Int): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ChatMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ChatMessageEntity>)

    @Query("DELETE FROM chat_messages WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM chat_messages WHERE sessionId = :sessionId")
    suspend fun clearSession(sessionId: String)

    @Query("DELETE FROM chat_messages")
    suspend fun clearAll()
}
