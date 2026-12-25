package com.ansu.ai.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "memories",
    indices = [
        Index(value = ["category"]),
        Index(value = ["pinned"]),
        Index(value = ["updatedAtMs"])
    ]
)
data class MemoryItemEntity(
    @PrimaryKey val id: String,
    val category: String,
    val content: String,
    val tagsJson: String,
    val pinned: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long
)
