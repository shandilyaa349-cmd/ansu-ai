package com.ansu.ai.data.repository

import com.ansu.ai.core.model.AuditLogEntry
import com.ansu.ai.core.model.ChatMessage
import com.ansu.ai.core.model.MemoryItem
import com.ansu.ai.core.model.MemoryRepository
import com.ansu.ai.core.model.MessageRole
import com.ansu.ai.core.model.RiskLevel
import com.ansu.ai.core.model.WorkflowMacro
import com.ansu.ai.data.db.AnsuDatabase
import com.ansu.ai.data.db.AuditLogEntity
import com.ansu.ai.data.db.ChatMessageEntity
import com.ansu.ai.data.db.MemoryItemEntity
import com.ansu.ai.data.db.WorkflowMacroEntity
import com.ansu.ai.data.memory.MemoryExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Room-backed implementation of [MemoryRepository] covering chat sessions/messages,
 * semantic memories with offline relevance search, tool audit logs, and workflow macros.
 */
class MemoryRepositoryImpl(
    private val database: AnsuDatabase
) : MemoryRepository {

    private val chatMessageDao = database.chatMessageDao()
    private val memoryDao = database.memoryDao()
    private val auditLogDao = database.auditLogDao()
    private val workflowMacroDao = database.workflowMacroDao()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val tagsSerializer = ListSerializer(String.serializer())
    private val auditInsertCounter = AtomicInteger(0)

    // --- Chat sessions & messages ---

    override fun observeMessages(sessionId: String): Flow<List<ChatMessage>> {
        return chatMessageDao.observeBySession(sessionId).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override suspend fun getRecentMessages(sessionId: String, limit: Int): List<ChatMessage> {
        if (limit <= 0) return emptyList()
        // DAO returns newest-first for LIMIT; reverse so callers receive chronological order.
        return chatMessageDao.getRecentBySession(sessionId, limit)
            .asReversed()
            .map { it.toDomain() }
    }

    override suspend fun addMessage(message: ChatMessage) {
        val normalized = if (message.id.isBlank()) {
            message.copy(id = UUID.randomUUID().toString())
        } else {
            message
        }
        chatMessageDao.upsert(normalized.toEntity())
    }

    override suspend fun clearSession(sessionId: String) {
        chatMessageDao.clearSession(sessionId)
    }

    fun observeSessionIds(): Flow<List<String>> = chatMessageDao.observeSessionIds()

    suspend fun getSessionIds(): List<String> = chatMessageDao.getSessionIds()

    suspend fun searchMessages(query: String, limit: Int = 30): List<ChatMessage> {
        if (limit <= 0 || query.isBlank()) return emptyList()
        return chatMessageDao.search(query.trim(), limit).map { it.toDomain() }
    }

    suspend fun clearAllMessages() {
        chatMessageDao.clearAll()
    }

    // --- Semantic memories ---

    override fun observeMemories(): Flow<List<MemoryItem>> {
        return memoryDao.observeAll().map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override suspend fun searchMemories(query: String, limit: Int): List<MemoryItem> {
        if (limit <= 0) return emptyList()
        val safeLimit = limit.coerceAtMost(MAX_SEARCH_RESULTS)
        val trimmedQuery = query.trim()
        val all = memoryDao.getAll().map { it.toDomain() }
        if (trimmedQuery.isEmpty()) {
            return all.take(safeLimit)
        }
        return MemoryExtractor.rankRelevant(
            query = trimmedQuery,
            items = all,
            limit = safeLimit,
            requireMatch = true
        )
    }

    override suspend fun saveMemory(item: MemoryItem): MemoryItem {
        val now = System.currentTimeMillis()
        val normalized = item.copy(
            id = item.id.ifBlank { UUID.randomUUID().toString() },
            category = item.category.trim().lowercase(Locale.ROOT).ifBlank { "general" },
            content = item.content.trim(),
            tags = item.tags.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.distinct(),
            createdAtMs = if (item.createdAtMs > 0L) item.createdAtMs else now,
            updatedAtMs = if (item.updatedAtMs > 0L) item.updatedAtMs else now
        )
        memoryDao.upsert(normalized.toEntity())
        return normalized
    }

    override suspend fun deleteMemory(id: String) {
        memoryDao.deleteById(id)
    }

    override suspend fun setMemoryPinned(id: String, pinned: Boolean) {
        memoryDao.setPinned(
            id = id,
            pinned = pinned,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    fun observePinnedMemories(): Flow<List<MemoryItem>> {
        return memoryDao.observePinned().map { entities ->
            entities.map { it.toDomain() }
        }
    }

    fun observeMemoriesByCategory(category: String): Flow<List<MemoryItem>> {
        return memoryDao.observeByCategory(category.trim().lowercase(Locale.ROOT)).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    suspend fun getAllMemories(): List<MemoryItem> {
        return memoryDao.getAll().map { it.toDomain() }
    }

    suspend fun getPinnedMemories(): List<MemoryItem> {
        return memoryDao.getPinned().map { it.toDomain() }
    }

    suspend fun searchMemoriesLike(query: String, limit: Int = 10): List<MemoryItem> {
        if (limit <= 0 || query.isBlank()) return emptyList()
        return memoryDao.search(query.trim(), limit).map { it.toDomain() }
    }

    suspend fun clearAllMemories() {
        memoryDao.clearAll()
    }

    /**
     * Runs [MemoryExtractor.extract] on [userText] and persists any non-duplicate items.
     */
    suspend fun extractAndSaveMemories(
        userText: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<MemoryItem> {
        val candidates = MemoryExtractor.extract(userText, nowMs)
        if (candidates.isEmpty()) return emptyList()

        val existingKeys = memoryDao.getAll()
            .map { it.content.trim().lowercase(Locale.ROOT) }
            .toMutableSet()

        val saved = mutableListOf<MemoryItem>()
        for (candidate in candidates) {
            val key = candidate.content.trim().lowercase(Locale.ROOT)
            if (existingKeys.add(key)) {
                saved += saveMemory(candidate)
            }
        }
        return saved
    }

    // --- Audit logs ---

    override fun observeAuditLogs(limit: Int): Flow<List<AuditLogEntry>> {
        return auditLogDao.observeRecent(limit.coerceAtLeast(0)).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override suspend fun logAudit(entry: AuditLogEntry) {
        val normalized = if (entry.id.isBlank()) {
            entry.copy(id = UUID.randomUUID().toString())
        } else {
            entry
        }
        auditLogDao.insert(normalized.toEntity())
        val count = auditInsertCounter.incrementAndGet()
        if (count == 1 || count % PRUNE_INTERVAL == 0) {
            try {
                pruneOldAuditLogs(DEFAULT_AUDIT_RETENTION)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                safeLogW("Auto-prune of audit logs failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Retains only the newest [keepMax] audit log entries so SQLite storage remains bounded.
     */
    suspend fun pruneOldAuditLogs(keepMax: Int = DEFAULT_AUDIT_RETENTION) {
        val safeKeep = keepMax.coerceAtLeast(0)
        withContext(Dispatchers.IO) {
            if (safeKeep == 0) {
                auditLogDao.clearAll()
            } else {
                try {
                    database.runInTransaction {
                        database.openHelper.writableDatabase.execSQL(
                            "DELETE FROM audit_logs WHERE id NOT IN (" +
                                "SELECT id FROM audit_logs ORDER BY timestampMs DESC, id DESC LIMIT ?)",
                            arrayOf<Any>(safeKeep)
                        )
                    }
                    database.invalidationTracker.refreshVersionsAsync()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    safeLogW("pruneOldAuditLogs failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun safeLogW(message: String) {
        runCatching { android.util.Log.w(TAG, message) }
    }

    suspend fun searchAuditLogs(query: String, limit: Int = 100): List<AuditLogEntry> {
        if (limit <= 0 || query.isBlank()) return emptyList()
        return auditLogDao.search(query.trim(), limit).map { it.toDomain() }
    }

    suspend fun clearAuditLogs() {
        auditLogDao.clearAll()
    }

    // --- Workflow macros ---

    override fun observeMacros(): Flow<List<WorkflowMacro>> {
        return workflowMacroDao.observeAll().map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override suspend fun saveMacro(macro: WorkflowMacro) {
        val normalized = macro.copy(
            id = macro.id.ifBlank { UUID.randomUUID().toString() },
            name = macro.name.trim(),
            triggerPhrase = macro.triggerPhrase.trim(),
            updatedAtMs = if (macro.updatedAtMs > 0L) macro.updatedAtMs else System.currentTimeMillis()
        )
        workflowMacroDao.upsert(normalized.toEntity())
    }

    override suspend fun deleteMacro(id: String) {
        workflowMacroDao.deleteById(id)
    }

    override suspend fun incrementMacroUse(id: String) {
        workflowMacroDao.incrementUseCount(
            id = id,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    suspend fun searchMacros(query: String, limit: Int = 20): List<WorkflowMacro> {
        if (limit <= 0 || query.isBlank()) return emptyList()
        return workflowMacroDao.search(query.trim(), limit).map { it.toDomain() }
    }

    suspend fun clearAllMacros() {
        workflowMacroDao.clearAll()
    }

    /**
     * Clears all persisted chat messages, memories, audit logs, and workflow macros.
     */
    suspend fun resetAll() {
        chatMessageDao.clearAll()
        memoryDao.clearAll()
        auditLogDao.clearAll()
        workflowMacroDao.clearAll()
    }

    // --- Entity <-> Domain mappers ---

    private fun ChatMessageEntity.toDomain(): ChatMessage = ChatMessage(
        id = id,
        sessionId = sessionId,
        role = MessageRole.entries.firstOrNull { it.name == role } ?: MessageRole.USER,
        content = content,
        timestampMs = timestampMs,
        toolName = toolName,
        metadataJson = metadataJson
    )

    private fun ChatMessage.toEntity(): ChatMessageEntity = ChatMessageEntity(
        id = id,
        sessionId = sessionId,
        role = role.name,
        content = content,
        timestampMs = timestampMs,
        toolName = toolName,
        metadataJson = metadataJson
    )

    private fun MemoryItemEntity.toDomain(): MemoryItem = MemoryItem(
        id = id,
        category = category,
        content = content,
        tags = decodeTags(tagsJson),
        pinned = pinned,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs
    )

    private fun MemoryItem.toEntity(): MemoryItemEntity = MemoryItemEntity(
        id = id,
        category = category,
        content = content,
        tagsJson = encodeTags(tags),
        pinned = pinned,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs
    )

    private fun AuditLogEntity.toDomain(): AuditLogEntry = AuditLogEntry(
        id = id,
        requestId = requestId,
        toolName = toolName,
        argsJson = argsJson,
        riskLevel = RiskLevel.entries.firstOrNull { it.name == riskLevel } ?: RiskLevel.MEDIUM,
        approvalOutcome = approvalOutcome,
        success = success,
        outputSummary = outputSummary,
        timestampMs = timestampMs
    )

    private fun AuditLogEntry.toEntity(): AuditLogEntity = AuditLogEntity(
        id = id,
        requestId = requestId,
        toolName = toolName,
        argsJson = argsJson,
        riskLevel = riskLevel.name,
        approvalOutcome = approvalOutcome,
        success = success,
        outputSummary = outputSummary,
        timestampMs = timestampMs
    )

    private fun WorkflowMacroEntity.toDomain(): WorkflowMacro = WorkflowMacro(
        id = id,
        name = name,
        triggerPhrase = triggerPhrase,
        stepsJson = stepsJson,
        useCount = useCount,
        updatedAtMs = updatedAtMs
    )

    private fun WorkflowMacro.toEntity(): WorkflowMacroEntity = WorkflowMacroEntity(
        id = id,
        name = name,
        triggerPhrase = triggerPhrase,
        stepsJson = stepsJson,
        useCount = useCount,
        updatedAtMs = updatedAtMs
    )

    private fun encodeTags(tags: List<String>): String {
        return json.encodeToString(tagsSerializer, tags)
    }

    private fun decodeTags(tagsJson: String): List<String> {
        if (tagsJson.isBlank()) return emptyList()
        return runCatching { json.decodeFromString(tagsSerializer, tagsJson) }
            .getOrDefault(emptyList())
    }

    companion object {
        private const val TAG = "MemoryRepositoryImpl"
        const val DEFAULT_AUDIT_RETENTION = 500
        private const val PRUNE_INTERVAL = 50
        private const val MAX_SEARCH_RESULTS = 100
    }
}
