package com.ansu.ai.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class AssistantState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    ACTING,
    AWAITING_APPROVAL,
    PAUSED,
    ERROR
}

@Serializable
enum class RiskLevel {
    LOW,
    MEDIUM,
    HIGH,
    BLOCKED
}

@Serializable
enum class AutonomyMode {
    ASK_ALWAYS,
    BALANCED,
    AUTONOMOUS_SAFE
}

@Serializable
enum class ProviderType(
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val requiresApiKey: Boolean
) {
    LOCAL_OFFLINE(
        displayName = "Offline Assistant",
        defaultBaseUrl = "",
        defaultModel = "ansu-local-router",
        requiresApiKey = false
    ),
    GEMINI(
        displayName = "Google Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModel = "gemini-2.0-flash",
        requiresApiKey = true
    ),
    GROQ(
        displayName = "Groq",
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        defaultModel = "llama-3.3-70b-versatile",
        requiresApiKey = true
    ),
    OPENROUTER(
        displayName = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "google/gemini-2.0-flash-exp:free",
        requiresApiKey = true
    ),
    OPENAI_COMPATIBLE(
        displayName = "OpenAI-Compatible",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
        requiresApiKey = true
    ),
    OLLAMA(
        displayName = "Ollama (Local/LAN)",
        defaultBaseUrl = "http://127.0.0.1:11434",
        defaultModel = "llama3.2",
        requiresApiKey = false
    )
}

@Serializable
enum class AssistantLanguage(
    val displayName: String,
    val speechLocale: String,
    val ttsLocale: String
) {
    AUTO_HINGLISH("Auto (EN / HI / Hinglish)", "en-IN", "en-IN"),
    ENGLISH_IN("English (India)", "en-IN", "en-IN"),
    HINDI_IN("हिन्दी (Hindi)", "hi-IN", "hi-IN"),
    ENGLISH_US("English (US)", "en-US", "en-US")
}

@Serializable
data class AiSettings(
    val provider: ProviderType = ProviderType.LOCAL_OFFLINE,
    val apiKey: String = "",
    val baseUrl: String = ProviderType.LOCAL_OFFLINE.defaultBaseUrl,
    val model: String = ProviderType.LOCAL_OFFLINE.defaultModel,
    val voiceEnabled: Boolean = true,
    val autoListen: Boolean = false,
    val speechRate: Float = 1.0f,
    val autonomyMode: AutonomyMode = AutonomyMode.BALANCED,
    val autoMemory: Boolean = true,
    val maxSteps: Int = 12,
    val systemPersona: String = DEFAULT_SYSTEM_PERSONA,
    val actionSpeed: Float = 1.0f,
    val continuousScreenWatch: Boolean = true,
    val screenWatchIntervalMs: Long = 1200L,
    val annotationTextColor: String = "#E6FBFF",
    val annotationBgColor: String = "#E60F1420",
    val annotationAccentColor: String = "#00E5FF",
    val language: AssistantLanguage = AssistantLanguage.AUTO_HINGLISH,
    val manualTakeoverAutoPause: Boolean = true
) {
    companion object {
        const val DEFAULT_SYSTEM_PERSONA =
            "You are Ansu, a fast, helpful, safety-aware Android AI assistant. " +
                "You can inspect the screen, operate apps, browse the web, build code projects, " +
                "remember user preferences, and answer clearly and concisely. Always verify risky actions before executing."
    }
}

@Serializable
data class UiNodeInfo(
    val index: Int,
    val text: String = "",
    val contentDescription: String = "",
    val resourceId: String = "",
    val className: String = "",
    val packageName: String = "",
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val isClickable: Boolean = false,
    val isScrollable: Boolean = false,
    val isEditable: Boolean = false,
    val isChecked: Boolean = false,
    val isPassword: Boolean = false,
    val isSensitive: Boolean = false
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

@Serializable
data class ScreenSnapshot(
    val packageName: String = "",
    val activityName: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val timestampMs: Long = System.currentTimeMillis(),
    val nodes: List<UiNodeInfo> = emptyList(),
    val screenshotBase64: String? = null,
    val summary: String = ""
)

@Serializable
enum class AnnotationKind {
    CIRCLE,
    RECT,
    ARROW,
    LABEL,
    RIPPLE,
    CURSOR
}

@Serializable
data class OverlayAnnotation(
    val id: String,
    val kind: AnnotationKind,
    val x: Float,
    val y: Float,
    val width: Float = 0f,
    val height: Float = 0f,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val label: String = "",
    val colorHex: String = "#22D3EE",
    val durationMs: Long = 2200L
)

@Serializable
enum class AgentRole {
    ORCHESTRATOR,
    SCREEN,
    BROWSER,
    CODER,
    MEMORY,
    PHONE,
    FILES,
    DOCS,
    SAFETY
}

@Serializable
data class ToolDefinition(
    val name: String,
    val description: String,
    val agentRole: AgentRole,
    val riskLevel: RiskLevel,
    val parametersJsonSchema: String
)

@Serializable
data class ToolCallRequest(
    val callId: String,
    val requestId: String,
    val toolName: String,
    val argsJson: String = "{}"
)

@Serializable
data class ToolExecutionResult(
    val callId: String,
    val toolName: String,
    val success: Boolean,
    val output: String = "",
    val error: String? = null,
    val artifacts: Map<String, String> = emptyMap()
)

@Serializable
data class ApprovalRequest(
    val callId: String,
    val requestId: String,
    val toolName: String,
    val argsJson: String,
    val riskLevel: RiskLevel,
    val title: String,
    val explanation: String,
    val packageName: String = ""
)

@Serializable
enum class StepStatus {
    PENDING,
    RUNNING,
    DONE,
    FAILED,
    SKIPPED,
    AWAITING_APPROVAL
}

@Serializable
data class AgentStep(
    val id: String,
    val requestId: String,
    val role: AgentRole,
    val title: String,
    val detail: String = "",
    val status: StepStatus = StepStatus.PENDING,
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
enum class MessageRole {
    USER,
    ASSISTANT,
    TOOL,
    SYSTEM
}

@Serializable
data class ChatMessage(
    val id: String,
    val sessionId: String = "default",
    val role: MessageRole,
    val content: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val toolName: String? = null,
    val metadataJson: String? = null
)

@Serializable
data class MemoryItem(
    val id: String,
    val category: String = "general",
    val content: String,
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class AuditLogEntry(
    val id: String,
    val requestId: String,
    val toolName: String,
    val argsJson: String,
    val riskLevel: RiskLevel,
    val approvalOutcome: String,
    val success: Boolean,
    val outputSummary: String,
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
data class WorkflowMacro(
    val id: String,
    val name: String,
    val triggerPhrase: String,
    val stepsJson: String,
    val useCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class CodeProject(
    val id: String,
    val name: String,
    val templateType: String,
    val description: String = "",
    val entryFile: String = "index.html",
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class CodeFile(
    val projectId: String,
    val path: String,
    val content: String,
    val language: String = "plaintext",
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class BrowserElement(
    val index: Int,
    val tag: String,
    val type: String = "",
    val text: String = "",
    val href: String = "",
    val placeholder: String = "",
    val selector: String = ""
)

@Serializable
data class BrowserState(
    val url: String = "",
    val title: String = "",
    val isLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val elements: List<BrowserElement> = emptyList(),
    val pageText: String = "",
    val consoleLogs: List<String> = emptyList(),
    val error: String? = null
)

@Serializable
data class PermissionStatus(
    val accessibilityEnabled: Boolean = false,
    val overlayGranted: Boolean = false,
    val microphoneGranted: Boolean = false,
    val notificationsGranted: Boolean = false,
    val batteryOptimizationIgnored: Boolean = false,
    val screenCaptureReady: Boolean = false,
    val mediaProjectionActive: Boolean = false
)

@Serializable
data class WorkspaceFileInfo(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val modifiedMs: Long
)

@Serializable
data class CreatedDocumentInfo(
    val path: String,
    val name: String,
    val format: String,
    val sizeBytes: Long,
    val modifiedMs: Long
)

@Serializable
data class ResearchResult(
    val title: String,
    val url: String,
    val snippet: String
)

@Serializable
enum class MainTab {
    ASSISTANT,
    BROWSER,
    STUDIO,
    MEMORY,
    SETUP,
    SETTINGS
}

sealed interface AgentEvent {
    data class StateChanged(val state: AssistantState, val message: String? = null) : AgentEvent
    data class PartialTranscript(val text: String) : AgentEvent
    data class FinalTranscript(val text: String) : AgentEvent
    data class AssistantToken(val requestId: String, val token: String) : AgentEvent
    data class StepUpdated(val step: AgentStep) : AgentEvent
    data class ApprovalRequired(val request: ApprovalRequest) : AgentEvent
    data class AnnotationRequested(val annotations: List<OverlayAnnotation>) : AgentEvent
    data class AnnotationStyleChanged(
        val textColor: String? = null,
        val bgColor: String? = null,
        val accentColor: String? = null
    ) : AgentEvent
    data object AnnotationCleared : AgentEvent
    data class NavigateTab(val tab: MainTab) : AgentEvent
    data class ErrorEvent(val message: String, val requestId: String? = null) : AgentEvent
    data class Completed(val requestId: String, val responseText: String) : AgentEvent
}
