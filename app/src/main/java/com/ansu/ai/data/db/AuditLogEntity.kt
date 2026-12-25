package com.ansu.ai.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "audit_logs",
    indices = [
        Index(value = ["timestampMs"]),
        Index(value = ["requestId"])
    ]
)
data class AuditLogEntity(
    @PrimaryKey val id: String,
    val requestId: String,
    val toolName: String,
    val argsJson: String,
    val riskLevel: String,
    val approvalOutcome: String,
    val success: Boolean,
    val outputSummary: String,
    val timestampMs: Long
)
