package com.ansu.ai.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "workflow_macros",
    indices = [
        Index(value = ["triggerPhrase"]),
        Index(value = ["updatedAtMs"])
    ]
)
data class WorkflowMacroEntity(
    @PrimaryKey val id: String,
    val name: String,
    val triggerPhrase: String,
    val stepsJson: String,
    val useCount: Int,
    val updatedAtMs: Long
)
