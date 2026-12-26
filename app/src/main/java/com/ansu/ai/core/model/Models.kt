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
    SUCCESS,
    ERROR
}

@Serializable
enum class ListeningMode(
    val displayName: String,
    val description: String
) {
    PUSH_TO_TALK("Push to Talk", "Tap the mic or companion orb to speak each command"),
    CONTINUOUS_CONVERSATION("Continuous", "Keep listening automatically between replies"),
    HANDS_FREE_AFTER_REPLY("After Reply", "Resume listening automatically right after Ansu finishes speaking")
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
    val requiresApiKey: Boolean,
    val supportsVision: Boolean = false,
    val supportsTools: Boolean = false,
    val supportsStreaming: Boolean = false,
    val visionModel: String = "",
    val presetModels: List<String> = emptyList(),
    val rateLimitHint: String = ""
) {
    LOCAL_OFFLINE(
        displayName = "Offline Assistant",
        defaultBaseUrl = "",
        defaultModel = "ansu-local-router",
        requiresApiKey = false,
        supportsVision = false,
        supportsTools = false,
        supportsStreaming = false,
        visionModel = "",
        presetModels = listOf("ansu-local-router"),
        rateLimitHint = "On-device, zero network limits"
    ),
    GEMINI(
        displayName = "Google Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModel = "gemini-3.5-flash-lite",
        requiresApiKey = true,
        supportsVision = true,
        supportsTools = true,
        supportsStreaming = true,
        visionModel = "gemini-3.5-flash-lite",
        presetModels = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash"
        ),
        rateLimitHint = "Free tier: ~5–15 RPM per GCP project (varies by model)"
    ),
    GROQ(
        displayName = "Groq",
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        defaultModel = "openai/gpt-oss-120b",
        requiresApiKey = true,
        supportsVision = false,
        supportsTools = true,
        supportsStreaming = true,
        visionModel = "qwen/qwen3.8-27b",
        presetModels = listOf(
            "openai/gpt-oss-120b",
            "openai/gpt-oss-20b",
            "qwen/qwen3.8-27b"
        ),
        rateLimitHint = "Free tier (Dec 2026): 10 RPM / 100 RPD, 8K TPM"
    ),
    OPENROUTER(
        displayName = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "openrouter/free",
        requiresApiKey = true,
        supportsVision = true,
        supportsTools = true,
        supportsStreaming = true,
        visionModel = "nvidia/nemotron-3.5-super-vl:free",
        presetModels = listOf(
            "openrouter/free",
            "nvidia/nemotron-3.5-super-vl:free",
            "google/gemma-4-31b-it:free",
            "nvidia/nemotron-3-ultra-550b-a55b:free"
        ),
        rateLimitHint = "Free tier ($0): 20 RPM / 50 RPD (1,000 RPD after $10 credit)"
    ),
    NVIDIA(
        displayName = "NVIDIA NIM",
        defaultBaseUrl = "https://integrate.api.nvidia.com/v1",
        defaultModel = "thinkingmachines/inkling-2-mini",
        requiresApiKey = true,
        supportsVision = false,
        supportsTools = true,
        supportsStreaming = true,
        visionModel = "",
        presetModels = listOf(
            "thinkingmachines/inkling-2-mini",
            "nvidia/llama-3.1-nemotron-70b-instruct",
            "meta/llama-3.3-70b-instruct"
        ),
        rateLimitHint = "NVIDIA NIM OpenAI-compatible API — uses reasoning_effort: low for faster replies"
    ),
    OPENAI_COMPATIBLE(
        displayName = "OpenAI-Compatible",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
        requiresApiKey = true,
        supportsVision = true,
        supportsTools = true,
        supportsStreaming = true,
        visionModel = "gpt-4o-mini",
        presetModels = listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o"),
        rateLimitHint = "Depends on your configured endpoint"
    ),
    OLLAMA(
        displayName = "Ollama (Local/LAN)",
        defaultBaseUrl = "http://127.0.0.1:11434",
        defaultModel = "llama3.2",
        requiresApiKey = false,
        supportsVision = false,
        supportsTools = true,
        supportsStreaming = true,
        visionModel = "",
        presetModels = listOf("llama3.2", "qwen2.5:7b", "deepseek-r1:7b", "llava"),
        rateLimitHint = "Local/LAN server (no cloud quota)"
    )
}

private val NON_VISION_MODALITY_REGEX = Regex(
    """(^|[-_/:.])(embedding|embeddings|embed|tts|transcribe|whisper|speech|audio|realtime|moderation|rerank|text-only|gpt-oss|live|claude-[12](?:\.\d+)?)($|[-_/:.\d])"""
)

private val VISION_TOKEN_REGEX = Regex(
    """(^|[-_/:.])(vision|vl|vlm|llava|pixtral|mllama|qvq|4o|gpt-4\.(?:1|5)|gemini|gemma-4|claude|qwen3\.8-27b|qwen\d+(?:\.\d+)?vl)($|[-_/:.])"""
)

/**
 * Determines whether the given [provider] + [model] pair accepts multimodal image input.
 * Conservatively returns `false` for blank, offline, non-vision modalities, and unknown
 * text-only models so image payloads are never sent blindly to incompatible endpoints.
 */
fun modelSupportsVision(provider: ProviderType, model: String): Boolean {
    if (provider == ProviderType.LOCAL_OFFLINE) return false
    val normalized = model.trim().lowercase()
    if (normalized.isEmpty()) return false
    if (normalized == "ansu-local-router") return false

    // Reject explicit non-vision modalities (embeddings, TTS, transcription, live WS, text-only, gpt-oss).
    if (NON_VISION_MODALITY_REGEX.containsMatchIn(normalized)) {
        return false
    }

    // Check explicit vision-capable tokens with word boundaries before generic text-only prefixes.
    if (normalized == "openrouter/free" || VISION_TOKEN_REGEX.containsMatchIn(normalized)) {
        return true
    }

    return provider.visionModel.isNotBlank() && normalized == provider.visionModel.lowercase()
}

/**
 * Transparently upgrades retired 2025/2026 free-tier model IDs to active replacements.
 */
fun migrateRetiredModel(provider: ProviderType, model: String): String {
    val trimmed = model.trim()
    if (trimmed.isEmpty()) return provider.defaultModel
    return when (provider) {
        ProviderType.GEMINI -> when (trimmed.lowercase()) {
            "gemini-2.0-flash",
            "gemini-2.0-flash-exp",
            "gemini-1.5-flash" -> ProviderType.GEMINI.defaultModel
            else -> trimmed
        }
        ProviderType.GROQ -> when (trimmed.lowercase()) {
            "llama-3.3-70b-versatile",
            "llama-4-scout-17b-16e-instruct",
            "qwen3-32b" -> ProviderType.GROQ.defaultModel
            else -> trimmed
        }
        ProviderType.OPENROUTER -> when (trimmed.lowercase()) {
            "google/gemini-2.0-flash-exp:free",
            "google/gemini-2.0-flash-thinking-exp:free" -> ProviderType.OPENROUTER.defaultModel
            else -> trimmed
        }
        else -> trimmed
    }
}

@Serializable
data class ProviderHealth(
    val provider: ProviderType,
    val status: String = "UNKNOWN",
    val lastLatencyMs: Long? = null,
    val lastError: String? = null,
    val rateLimitedUntilMs: Long = 0L,
    val consecutiveFailures: Int = 0
)

@Serializable
data class RuntimeMetricsSnapshot(
    val appStartupMs: Long? = null,
    val lastVoiceLatencyMs: Long? = null,
    val lastLlmTtftMs: Long? = null,
    val lastLlmTotalMs: Long? = null,
    val lastCaptureMs: Long? = null,
    val framesCaptured: Long = 0L,
    val framesSkippedStatic: Long = 0L,
    val lastActionMs: Long? = null,
    val totalApiRequests: Long = 0L,
    val totalApiErrors: Long = 0L,
    val totalRateLimits: Long = 0L,
    val providerHealth: Map<ProviderType, ProviderHealth> = emptyMap()
)

@Serializable
data class StartupStepState(
    val step: Int,
    val title: String,
    val status: String,
    val detail: String,
    val recoverableAction: String? = null
)

@Serializable
data class TaskProgressItem(
    val step: Int,
    val tool: String,
    val status: String,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis()
)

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
enum class ExecutionSpeedMode(
    val displayName: String,
    val shortLabel: String,
    val description: String
) {
    AUTO("Auto Mode", "AUTO", "Automatically picks Turbo, Balanced, or Deep per instruction."),
    TURBO("Turbo Mode", "TURBO", "Instant local routing, compact context, fastest delays & lightweight reasoning."),
    BALANCED("Balanced Mode", "BAL", "Fast speed with solid accuracy for normal multi-step tasks."),
    DEEP("Deep Mode", "DEEP", "Full reasoning, all 68 tools, and extended history for complex tasks.")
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
    val manualTakeoverAutoPause: Boolean = true,
    val providerApiKeys: Map<ProviderType, String> = emptyMap(),
    val providerModels: Map<ProviderType, String> = emptyMap(),
    val providerBaseUrls: Map<ProviderType, String> = emptyMap(),
    val fallbackEnabled: Boolean = true,
    val fallbackOrder: List<ProviderType> = DEFAULT_FALLBACK_ORDER,
    val allowRemoteScreenUpload: Boolean = false,
    val listeningMode: ListeningMode = ListeningMode.PUSH_TO_TALK,
    val speedMode: ExecutionSpeedMode = ExecutionSpeedMode.AUTO,
    val lastTaskCheckpoint: String = "",
    val activeNetworkMode: String = "AUTO"
) {
    /**
     * Returns the API key strictly scoped to [target], never leaking another provider's key.
     */
    fun effectiveApiKey(target: ProviderType = provider): String {
        if (target == ProviderType.LOCAL_OFFLINE) return ""
        val perProvider = providerApiKeys[target]
        if (perProvider != null) return perProvider.trim()
        return if (target == provider) apiKey.trim() else ""
    }

    /**
     * Returns the active (and retired-model-migrated) model ID for [target].
     */
    fun effectiveModel(target: ProviderType = provider): String {
        val perProvider = providerModels[target]?.trim()
        if (!perProvider.isNullOrEmpty()) return migrateRetiredModel(target, perProvider)
        if (target == provider && model.isNotBlank()) return migrateRetiredModel(target, model)
        return target.defaultModel
    }

    /**
     * Returns the base URL strictly scoped to [target].
     */
    fun effectiveBaseUrl(target: ProviderType = provider): String {
        if (target == ProviderType.LOCAL_OFFLINE) return ""
        val perProvider = providerBaseUrls[target]?.trim()
        if (!perProvider.isNullOrEmpty()) return perProvider
        if (target == provider && baseUrl.isNotBlank()) return baseUrl.trim()
        return target.defaultBaseUrl
    }

    companion object {
        const val DEFAULT_SYSTEM_PERSONA =
            "You are Ansu, a fast, helpful, safety-aware Android AI assistant. " +
                "You can inspect the screen, operate apps, browse the web, build code projects, " +
                "remember user preferences, and answer clearly and concisely. Always verify risky actions before executing."

        val DEFAULT_FALLBACK_ORDER: List<ProviderType> = listOf(
            ProviderType.GEMINI,
            ProviderType.GROQ,
            ProviderType.OPENROUTER,
            ProviderType.OLLAMA,
            ProviderType.LOCAL_OFFLINE
        )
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
